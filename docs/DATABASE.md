# Database Guide

This document explains how the Ghost-Bus Detector database is organized, why it's designed this way, and how to work with it. The SQL itself lives in `src/main/resources/db/migration/` (V1–V7).

---

## 1. The big picture

The database has two halves:

| Half | Where it comes from | How often it changes | Tables |
|---|---|---|---|
| **Schedule** | OC Transpo's GTFS static zip | Replaced about once a week | `agency`, `routes`, `stops`, `services`, `calendar`, `calendar_dates`, `shape_definitions`, `shapes`, `trips`, `stop_times`, `feed_versions` |
| **Tracking** | OC Transpo's GTFS-Realtime feeds, plus our own conclusions | New rows every 30 seconds | `feed_polls`, `vehicle_observations`, `trip_update_observations`, `trip_statuses` |

The schedule says what **should** run. The tracking tables record what the live feed **said**, and `trip_statuses` records what the app **concluded** (tracked, ghost, cancelled, and so on).

### How data flows through the app

```mermaid
flowchart LR
    zip["GTFS zip<br/>(weekly)"] --> loader["Schedule loader"]
    loader --> fv[("feed_versions")]
    loader --> sched[("Schedule tables")]
    sched --> planner["Daily planner"]
    planner --> ts[("trip_statuses")]

    rt["GTFS-Realtime feeds<br/>(every 30 s)"] --> poller["Realtime poller"]
    poller --> polls[("feed_polls")]
    poller --> obs[("vehicle_observations<br/>trip_update_observations")]

    obs --> engine["State engine<br/>(every 30 s)"]
    polls --> engine
    engine --> ts

    ts --> api["REST API + map"]
    obs --> api
    polls --> api
```

1. The **schedule loader** downloads the zip, records the attempt in `feed_versions`, and replaces the schedule tables.
2. The **daily planner** works out which trips should run on a date and creates one `trip_statuses` row per trip, starting as `SCHEDULED`.
3. The **realtime poller** fetches both live feeds every 30 seconds, logs each attempt in `feed_polls`, and stores what it saw in the observation tables.
4. The **state engine** reads new observations and feed health, then updates each trip's status.
5. The **API and map** read from `trip_statuses`, the observations, and `feed_polls`.

---

## 2. Schedule tables

Each schedule table mirrors one GTFS file and keeps that file's name (`stop_times.txt` → `stop_times`). Two tables, `services` and `shape_definitions`, are our own additions (explained below).

```mermaid
erDiagram
    agency {
        TEXT agency_id PK
        TEXT agency_name
        TEXT agency_timezone
    }
    routes {
        TEXT route_id PK
        TEXT agency_id FK
        TEXT route_short_name
        INTEGER route_type
    }
    trips {
        TEXT trip_id PK
        TEXT route_id FK
        TEXT service_id FK
        TEXT shape_id FK
        TEXT trip_headsign
        TEXT block_id
    }
    stop_times {
        TEXT trip_id PK, FK
        INTEGER stop_sequence PK
        TEXT stop_id FK
        INTEGER arrival_time_seconds
        INTEGER departure_time_seconds
    }
    stops {
        TEXT stop_id PK
        TEXT stop_name
        DOUBLE stop_lat
        DOUBLE stop_lon
        TEXT parent_station FK
    }
    services {
        TEXT service_id PK
    }
    calendar {
        TEXT service_id PK, FK
        BOOLEAN monday_to_sunday "7 columns"
        DATE start_date
        DATE end_date
    }
    calendar_dates {
        TEXT service_id PK, FK
        DATE date PK
        INTEGER exception_type "1 = added, 2 = removed"
    }
    shape_definitions {
        TEXT shape_id PK
    }
    shapes {
        TEXT shape_id PK, FK
        INTEGER shape_pt_sequence PK
        DOUBLE shape_pt_lat
        DOUBLE shape_pt_lon
    }

    agency ||--o{ routes : operates
    routes ||--o{ trips : "has"
    services ||--o{ trips : "sets the days of"
    shape_definitions |o--o{ trips : "draws"
    trips ||--|{ stop_times : "stops at"
    stops ||--o{ stop_times : "is visited by"
    stops |o--o{ stops : "parent_station"
    services ||--o| calendar : "weekly pattern"
    services ||--o{ calendar_dates : "date exceptions"
    shape_definitions ||--|{ shapes : "made of"
```

**Reading the diagram:** `||` means "exactly one", `o|` means "zero or one", `o{` means "zero or more", `|{` means "one or more". Solid lines are real foreign keys.

### What each table is for

| Table | Purpose |
|---|---|
| `feed_versions` | Every import attempt, and which schedule is currently loaded (`ACTIVE`). |
| `agency` | The transit agencies in the feed. |
| `routes` | Bus and train routes, e.g. route 11. |
| `stops` | Stops and stations with their coordinates. |
| `services` | Every `service_id` from both calendar files (see below). |
| `calendar` | Which weekdays a service runs, between which dates. |
| `calendar_dates` | Single-date exceptions: service added (1) or removed (2), e.g. holidays. |
| `shape_definitions` | Every `shape_id` (see below). |
| `shapes` | Ordered GPS points that draw a route's path on a map. |
| `trips` | One scheduled run of a route, e.g. the 11 to Lincoln Fields at 22:48. |
| `stop_times` | Each stop a trip makes, in order, with scheduled times. The largest table (about 2.9 million rows). |

### Why `services` and `shape_definitions` exist

GTFS doesn't have a file that lists every `service_id`. A service can appear in `calendar.txt`, in `calendar_dates.txt`, or in both. To give `trips.service_id` a foreign key, it needs one table that holds every service. The loader builds `services` from the union of both calendar files.

`shape_definitions` exists for the same reason: `shapes.txt` has many rows per `shape_id`, so there's no single row for `trips.shape_id` to point at.

### How times are stored

GTFS times can go past midnight. `25:30:00` means 1:30 a.m. the next morning, but the trip still belongs to the previous day's service. Postgres's `TIME` type can't hold a value above 24:00, so `stop_times` stores **integer seconds** instead:

| GTFS time | Stored value |
|---|---|
| `08:00:00` | 28800 |
| `23:35:00` | 84900 |
| `25:30:00` | 91800 |

The seconds count from "noon minus 12 hours" on the service day. That equals midnight on every day except the two days a year when the clocks change for daylight saving time. Converting to a real timestamp therefore has to start from noon on the service day in `America/Toronto` time and subtract 12 hours.

### The `feed_versions` lifecycle

```mermaid
stateDiagram-v2
    [*] --> LOADING : import starts
    LOADING --> ACTIVE : import committed
    LOADING --> FAILED : import rolled back
    ACTIVE --> SUPERSEDED : a newer import becomes ACTIVE
```

- A unique partial index (`feed_versions_one_active`) guarantees that **at most one** row is `ACTIVE`.
- `zip_sha256` is a fingerprint of the downloaded zip. If it matches the active version's hash, the zip hasn't changed and the import can be skipped.
- The `LOADING` row must be inserted **in its own transaction, before** the import transaction starts. If it were inside the import transaction, a failed import would roll it back too, and the failure would leave no record.

### The import must be one transaction

The schedule load (deleting the old rows and inserting the new ones) runs as **one transaction**. Two reasons, both confirmed while building the loader:

- **No half-loaded schedule.** Without a transaction, each insert commits on its own. When the `stops` load failed partway, 2,028 of 5,842 stops were left in the table. Inside one transaction, a simulated failure after loading rolled back the deletes and all 6,021 inserts, and the previous schedule stayed in place.
- **Deferred foreign keys need it.** `stops.parent_station` is checked at commit. With autocommit, every row is its own commit, so a platform listed before its station fails (see 4.3).

It's also much faster: one connection and one commit instead of one per row (see the performance baseline in `NOTES.md`).

---

## 3. Tracking tables

```mermaid
erDiagram
    feed_versions {
        BIGINT id PK
        TEXT status
    }
    trips {
        TEXT trip_id PK
    }
    feed_polls {
        BIGINT id PK
        TEXT feed_type "VEHICLE_POSITIONS or TRIP_UPDATES"
        TIMESTAMPTZ polled_at
        BOOLEAN success
        TIMESTAMPTZ feed_timestamp
    }
    vehicle_observations {
        BIGINT id PK
        TIMESTAMPTZ received_at
        TEXT vehicle_id
        TEXT trip_id
        DATE start_date
        DOUBLE latitude
        DOUBLE longitude
        INTEGER current_stop_sequence
    }
    trip_update_observations {
        BIGINT id PK
        TIMESTAMPTZ received_at
        TEXT trip_id
        DATE start_date
        TEXT schedule_relationship
        TEXT vehicle_id
    }
    trip_statuses {
        DATE service_date PK
        TEXT trip_id PK
        BIGINT feed_version_id FK
        TEXT route_id "copied"
        TIMESTAMPTZ scheduled_start "copied"
        TIMESTAMPTZ scheduled_end "copied"
        DOUBLE last_stop_lat "copied"
        DOUBLE last_stop_lon "copied"
        TEXT status
        TIMESTAMPTZ first_seen_at
        TIMESTAMPTZ last_seen_at
    }

    feed_versions ||--o{ trip_statuses : "planned from"
    trips |o..o{ trip_statuses : "copied from (no FK)"
    trips |o..o{ vehicle_observations : "matched by trip_id (no FK)"
    trips |o..o{ trip_update_observations : "matched by trip_id (no FK)"
    feed_polls ||..o{ vehicle_observations : "received_at = polled_at"
    feed_polls ||..o{ trip_update_observations : "received_at = polled_at"
```

**Dotted lines are links by value only, with no foreign key.** The app joins on these columns, but the database doesn't enforce them. Section 4 explains why.

### What each table is for

| Table | Purpose |
|---|---|
| `feed_polls` | Every attempt to fetch a live feed, including failures. Used to tell whether the feed is healthy, stale, or down. Kept forever. |
| `vehicle_observations` | One row per vehicle per saved poll: where each bus was and which trip it said it was running. **Kept 7 days** (see 4.4). |
| `trip_update_observations` | One row per trip per saved poll from the trip-updates feed. Cancelled trips show up here (`schedule_relationship = 'CANCELED'`). **Kept 7 days** (see 4.4). |
| `trip_statuses` | The app's conclusion for every planned trip on every service day. One row per `(service_date, trip_id)`. Kept forever. |

### Three different timestamps

| Column | Meaning |
|---|---|
| `feed_polls.polled_at` / `received_at` | When **we** fetched the feed. Every row from one poll shares the same `received_at`. |
| `feed_polls.feed_timestamp` | When **OC Transpo** built the feed (from the feed header). |
| `vehicle_timestamp` / `update_timestamp` | When the **individual vehicle or trip** was last updated. |

A **stale feed** is one where `polled_at` keeps moving (the requests are succeeding) but `feed_timestamp` stops changing (the data inside isn't updating). While the feed is stale or down, the state engine must not mark trips as `GHOST` or `VANISHED`, because missing data doesn't mean missing buses.

### `start_date` is the service day

A trip running at 1:30 a.m. Monday may belong to **Sunday's** service. The feed's `start_date` says which service day a trip belongs to. That's how an observation gets matched to the right `trip_statuses` row, whose key is `(service_date, trip_id)`.

### Trip statuses

| Status | Meaning |
|---|---|
| `SCHEDULED` | On today's schedule; start time hasn't arrived yet. |
| `DUE` | Start time passed, still within the grace period. |
| `TRACKED` | Seen in the live feed. |
| `CANCELLED` | The feed explicitly marked it cancelled. This is announced, so it's **not** a ghost. |
| `MISSING` | Grace period passed and still not seen. It might still show up. |
| `GHOST` | Scheduled end time passed and the trip was never seen. |
| `VANISHED` | Was tracked, then disappeared well before the end of the route. |
| `COMPLETED` | Was tracked through to (or near) the end of the route. |

`current_stop_sequence` (from the latest observation) compared with `last_stop_sequence` (copied from the schedule) gives a simple way to tell `COMPLETED` from `VANISHED` without location math.

---

## 4. Design decisions

### 4.1 One schedule at a time, with no foreign keys from tracking into the schedule

**Decision:** the schedule tables hold only the current schedule, and each import replaces them completely. `trip_statuses` **copies** the few schedule facts it needs (route, headsign, scheduled start and end, last stop sequence, and since V7 the last stop's coordinates) instead of pointing at `trips`.

**Why:** OC Transpo publishes a new schedule about weekly, and `trip_id`s can change between versions. If `trip_statuses.trip_id` had a foreign key to `trips`:
- Postgres would refuse to delete the old trips during a re-import, because history rows point at them.
- The obvious workaround, `TRUNCATE trips CASCADE`, would silently delete all of the status history.

**Alternatives considered:**

| Option | Pros | Cons |
|---|---|---|
| Keep every schedule version side by side (`feed_version_id` in every schedule key) | Full history; any old row can be joined to its exact schedule | Every key and join becomes composite; storage grows weekly |
| Keep one schedule, no copying | Simplest | Old status rows lose their route and times once the schedule is replaced |
| **Keep one schedule, copy what `trip_statuses` needs (chosen)** | Simple schedule tables; history stays meaningful | A little duplicated data |

Copying also speeds up the state engine: it reads a trip's start and end times straight from `trip_statuses` every 30 seconds, instead of computing them from 2.9 million `stop_times` rows.

**The last stop's coordinates (V7, Dec 11):** `last_stop_lat` and `last_stop_lon` are copied by the planner from `stops`, through the trip's `stop_times` row with the highest `stop_sequence`. The stale-trip-ID fix needs them to check whether the bus named for a trip reached its last stop, and copying keeps that check working after a schedule re-import, with no schedule tables in its tests. Adding the two nullable columns without a default changed only the table's definition (no rows rewritten). Rows planned before V7 keep `NULL` (the planner's `ON CONFLICT … DO NOTHING` leaves existing rows alone), and so does a stop with no coordinates; the arrival check will skip both.

### 4.2 Strict constraints on the schedule, permissive on the live feed

| | Schedule tables | Raw feed tables |
|---|---|---|
| Foreign keys | Yes | None into the schedule |
| `CHECK` constraints | Strict | None on feed values |
| What happens on bad data | The whole import rolls back | The row is stored as-is |
| Why that's safe | Last week's schedule stays loaded, and we get a loud error | A poll is never lost; odd values can be studied later |

The live feed can mention trips the loaded schedule doesn't know about: a schedule published before we re-imported it, an added trip, or an ID format difference. With a foreign key, that one row would fail, and with a batch insert in a single transaction, the whole poll would be lost. Unknown `trip_id`s are also useful data to count.

`trip_statuses` is strict again (its `status` has a `CHECK`), because only our own code writes to it.

### 4.3 Other choices

| Choice | Reason |
|---|---|
| IDs are `TEXT` | GTFS defines IDs as strings, even when they look like numbers. |
| Real moments in time are `TIMESTAMPTZ` | Stores an exact instant and avoids time-zone bugs. Plain `TIMESTAMP` doesn't record which zone it's in. |
| `status` is `TEXT` with a `CHECK`, not a Postgres `ENUM` | Adding a value later is a simple migration; changing an `ENUM` is more awkward. |
| Clear the schedule with one `TRUNCATE` of all ten schedule tables, not `DELETE` | Measured with all tables full: `DELETE`s took 247 s, almost all in `DELETE FROM stops` (242.9 s), because each deleted stop triggers a foreign-key check that scans `stop_times` (no index on `stop_id`). One `TRUNCATE` took 0.019 s. All referencing tables must be in the same `TRUNCATE` statement, and it can be rolled back with the rest of the import. Adding an index on `stop_times.stop_id` would also fix the `DELETE`, but would slow every import of 2.9 million rows. |
| Load `stop_times` with PostgreSQL `COPY`; the other tables with `batchUpdate` or one row at a time | `stop_times` is 2.9 million rows, three quarters of the schedule. `COPY` took ~25–31 s against ~33–40 s for `batchUpdate` and 70.6 s for tuned JPA. It needs the PostgreSQL driver at compile time. The smaller tables load in a few seconds either way. Measurements in `NOTES.md`. |
| `stops.parent_station` is `DEFERRABLE INITIALLY DEFERRED` | It's checked at commit instead of row by row, so a stop listed before its parent station in `stops.txt` doesn't fail the import. **This only works if the whole load is one transaction.** Confirmed: with autocommit, every row is its own commit, and the 2,029th stop (parent `3000_stn`, listed later) fails. |
| No `DEFAULT` on route colours | A batch insert lists every column, so a default would never apply. The loader or the UI picks fallbacks. |
| `trip_statuses` key is `(service_date, trip_id)`, date first | Almost every query asks for "trips on date X", and a composite key can be searched by its first column alone. |

### 4.4 Retention: raw observations kept 7 days, deleted nightly in batches

**Decision:** every night at 3:30 a.m. (`ghostbus.retention`), rows of `vehicle_observations` and `trip_update_observations` received more than 7 days ago are deleted, 50,000 at a time. `trip_statuses` and `feed_polls` are kept forever.

**Why:**
- After 12 hours no code reads the raw rows (the runner catches up at most 12 hours after a restart; the map reads only the newest poll). The verdicts in `trip_statuses` are the real history.
- Measured growth (Dec 6): about 2.2M raw rows ≈ 280 MB on a weekday, about 1.3M ≈ 170 MB on a weekend. 7 days kept ≈ 1.7 GB at most; without retention about 8 GB a month.
- 7 days leaves time to re-check a finding by hand.

**How:** Postgres has no `DELETE … LIMIT`, so each batch is `DELETE … WHERE id IN (SELECT id … WHERE received_at < :cutoff LIMIT :n)`, served by the `received_at` indexes. Each batch commits on its own (no transaction around the loop), and a batch that comes back short ends the loop. One batch of 50,000 took 142 ms on the real data.

| Option | Pros | Cons |
|---|---|---|
| One `DELETE` of the whole day | Simplest | One long transaction; a failure loses all the work; big load spike |
| **Batched `DELETE` (chosen)** | No schema change; short transactions; progress in the log | Each batch re-reads part of the table; space is reused rather than freed |
| Daily partitions, `DROP` the oldest | Instant, frees disk at once | Partitioning existing tables is a bigger migration; every query and index must suit it |

Partitions stay the fallback if the nightly delete becomes slow. Details and measurements: `DEPLOYMENT.md`.

---

## 5. Indexes

**How to think about indexes:** an index is a sorted copy of some columns that lets Postgres jump to matching rows instead of reading the whole table. Each one costs disk space and slows down inserts, so every index should serve a real query.

**Composite index rule:** an index on `(a, b)` helps queries that filter on `a`, or on `a` and `b`, but **not** queries on `b` alone. Put equality filters first, then range or sort columns.

### Indexes we have

| Index | Query it serves |
|---|---|
| `trips (service_id)` | "Which trips run under the service_ids active on date X?" (the daily planner) |
| `feed_polls (feed_type, polled_at)` | "What were the last few polls of this feed, and has `feed_timestamp` moved?" (feed health). `feed_type` is an equality filter, so it comes first. |
| `vehicle_observations (received_at)` | Three uses, all filtering on time: the state engine ("what arrived since my last run?"), the live-vehicles API ("all rows from the latest poll"), and the retention cleanup ("delete rows older than 7 days"). |
| `trip_update_observations (received_at)` | The same three uses, for trip updates. Measured: finding one batch of 50,000 old ids took 16 ms. |
| `feed_versions_one_active` (unique, partial) | Not for speed. It enforces the "at most one ACTIVE schedule" rule. |

### Queries already covered by primary keys

| Query | Covered by |
|---|---|
| First departure and last arrival for each trip | `stop_times` PK `(trip_id, stop_sequence)` |
| Today's trips that aren't finished | `trip_statuses` PK `(service_date, trip_id)` |
| Find the status row for an observation (`start_date`, `trip_id`) | `trip_statuses` PK |
| API: trips by date, route, and status | `trip_statuses` PK narrows to one day (a few thousand rows); filtering those is cheap |

### Indexes deliberately **not** added

| Index | Why not |
|---|---|
| `calendar_dates (date)` | The table has about 50 rows. Postgres reads a table that small from top to bottom faster than it could use an index, so the index would never be used. |
| `stop_times (stop_id, departure_time_seconds)` | Serves "next departures at a stop", which this app never asks. On 2.9 million rows it would slow every import. Add it when a feature needs it. |
| `trip_statuses (service_date, status)` | The primary key already narrows to one day; a second index adds little. |
| `vehicle_observations (vehicle_id, ...)` | The live-vehicles API reads the latest poll by time, not by vehicle. |
| `vehicle_observations (trip_id, ...)` | The state engine processes new rows by time, not one trip at a time. |

---

## 6. Working with migrations (Flyway)

Flyway runs the numbered files in `db/migration/` in order and records each one, with a checksum (a fingerprint of the file), in the `flyway_schema_history` table.

| Situation | What to do |
|---|---|
| Changing a migration that has only run on your **local** database | Edit it, run `docker compose down -v` (deletes the local database volume), and restart the app. |
| Changing the schema after a migration has run on a database you can't wipe (the deployed app, a teammate's DB) | **Never edit the old file.** Add a new one, e.g. `V8__add_some_column.sql`. |
| App fails with "Migration checksum mismatch" | A file that already ran was edited. Locally: `docker compose down -v`. Elsewhere: revert the edit and add a new migration instead. |

`spring.jpa.hibernate.ddl-auto` is set to `validate`, so Hibernate only checks that entity classes match the tables. Flyway is the only thing that changes the schema.

### Load and delete order for the schedule

Foreign keys mean parents must exist before children. Insert in this order, and delete in reverse:

`agency` → `routes` → `stops` → `services` → `calendar`, `calendar_dates` → `shape_definitions` → `shapes` → `trips` → `stop_times`

`TRUNCATE` on a parent table is refused while any other table has a foreign key pointing at it, even if that table is empty, unless the referencing tables are listed in the **same** `TRUNCATE` statement. The loader therefore truncates all ten schedule tables in one statement. `DELETE` checks row by row, which turned out to be very slow once `stop_times` is full (see 4.3).

---

## 7. Open questions

These are still unverified and may need new migrations later:

- **Live `trip_id`s:** do they match `trips.txt` exactly? This is unconfirmed until we have API access.
- **Cancellations:** what does a cancelled trip look like in OC Transpo's trip-updates feed?
- **`start_date`:** does the feed always include it?
- **Foreign-key cost on `stop_times`:** not measured yet. `COPY` still checks `trip_id` and `stop_id` for every row; how much of the ~25–31 s that takes is to confirm.
- **Space after retention:** a `DELETE` doesn't shrink the files; autovacuum makes the space reusable. The observation tables should settle at about 8–10 days' worth of space (to confirm on the server).

**Resolved:** `agency_id` (every route has `agency_id = 1`, so the loader needs no fill-in) and `route_type` (only `0` and `3`, both in the `CHECK` list). Both were confirmed when all 178 routes loaded under the V1 constraints; details are in `NOTES.md`. **Retention** (Dec 6): raw observations are kept 7 days and deleted nightly in batches (4.4). **Import locking** (Dec 11): confirmed. While the laptop imported schedule `S1000532--` (4,175,634 stop times, 77.9 s), the planner's query for Dec 10 waited on the import's `TRUNCATE` lock and finished 30 ms after the import committed (61.3 s in all). The runner kept running during the import (21–40 ms per run) because it reads only `trip_statuses`, never the schedule tables (4.1). In practice a weekly import delays one planner run by about a minute, which is harmless.

---

## 8. Glossary

| Term | Meaning |
|---|---|
| **GTFS** | Standard zip of text files describing routes, stops, and timetables. |
| **GTFS-Realtime** | Standard live feed (Protocol Buffers format) with vehicle positions and trip updates. |
| **Service day** | The day a trip belongs to. It can run past midnight. |
| **Primary key (PK)** | Column(s) that uniquely identify a row. Postgres indexes them automatically. |
| **Foreign key (FK)** | A column that must match a row in another table. |
| **Partial index** | An index that only covers rows matching a `WHERE` condition. |
| **Transaction** | A group of changes that is saved all together (commit) or undone all together (rollback). |
| **Autocommit** | Each statement is its own transaction and is saved the moment it runs. `JdbcTemplate`'s behaviour outside a transaction. |
| **Stale feed** | The feed responds, but its contents stopped updating. |
| **Retention** | How long old rows are kept before being deleted. |
| **Autovacuum** | Postgres's background process that makes the space of deleted rows reusable. |