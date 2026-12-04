# Ottawa Ghost-Bus Detector

[![CI](https://github.com/hirotokombe/ghost-bus-detector/actions/workflows/ci.yml/badge.svg)](https://github.com/hirotokombe/ghost-bus-detector/actions/workflows/ci.yml)

A Java/Spring Boot service that compares OC Transpo's published schedule with its live GTFS-Realtime feed to find **ghost buses**: trips that are on the schedule (and often shown in trip-planner apps) but never actually run.

> **Not affiliated with OC Transpo or the City of Ottawa.** This is an independent personal project that uses OC Transpo's public open data.

**Status:** in development. The schedule loader (downloads and reloads OC Transpo's schedule by itself) and the daily planner are done and tested. Every 15 minutes the app works out yesterday's and today's planned trips (calendar plus exceptions, real clock times including daylight-saving days) and records each one as `SCHEDULED`: 8,213 trips on a weekday. When OC Transpo publishes a new schedule in the middle of a day, the trips that haven't run yet switch over to it, so changed trip IDs don't turn into fake ghosts. The trip status rules (which decide `TRACKED`, `GHOST`, `CANCELLED` and the rest) are written and tested against 18 worked examples. GitHub Actions runs every test on each push. API access to OC Transpo's live feeds arrived in December 2026: the first look confirmed that live trip IDs match the schedule and that cancellations are announced in the feed. The realtime poller saves both live feeds every 30 seconds; in a 1 h 42 min run, every one of 199 polls per feed succeeded and 99% of the 1,309 live trips matched the planned schedule. Next: the job that applies the rules every 30 seconds, then the REST API and the live map. See [Roadmap](#roadmap).

---

## What it will do

1. **Load the schedule.** Import OC Transpo's GTFS static zip (routes, stops, trips, stop times, calendars) into PostgreSQL, and work out which trips should run on a given day.
2. **Watch the live feed.** Poll the GTFS-Realtime vehicle-positions and trip-updates feeds every 30 seconds and record what was seen.
3. **Decide each trip's status.** Compare the two and give every trip a status:

   | Status | Meaning |
      |---|---|
   | `SCHEDULED` | On today's schedule; start time hasn't arrived yet |
   | `DUE` | Start time passed, still within the grace period |
   | `TRACKED` | Seen in the live feed |
   | `CANCELLED` | The feed announced the cancellation (not a ghost) |
   | `MISSING` | Grace period passed and still not seen |
   | `GHOST` | Scheduled end time passed and the trip was never seen |
   | `VANISHED` | Was tracked, then disappeared well before the end of the route |
   | `COMPLETED` | Was tracked to (or near) the end of the route |

   The exact rules, a state diagram and 18 worked examples are in [`docs/STATE_ENGINE.md`](docs/STATE_ENGINE.md).

4. **Show it.** A REST API and a live Leaflet map with today's ghost and missing trips, and simple stats such as ghost trips per route.

It also watches the health of the live feed itself: if the feed stops updating, missing data doesn't mean missing buses, so no trip is marked as a ghost during an outage.

## Architecture

```mermaid
flowchart LR
    zip["GTFS static zip<br/>(weekly)"] --> loader["Schedule loader"]
    rt["GTFS-Realtime feeds<br/>(every 30 s)"] --> poller["Realtime poller"]
    loader --> db[("PostgreSQL + PostGIS")]
    poller --> db
    engine["Trip state engine<br/>(every 30 s)"] <--> db
    db --> api["REST API"]
    api --> map["Leaflet map"]
```

The schedule loader and the calendar logic are kept in their own package (`gtfs`) with no ghost-bus logic in them, so they can be reused by other projects on the same data (a RAPTOR trip planner is planned next).

## Tech stack

| Area | Choice |
|---|---|
| Language / framework | Java 25, Spring Boot 4.2 |
| Database | PostgreSQL 17 + PostGIS, in Docker |
| Schema migrations | Flyway |
| Data access | `JdbcTemplate` with transactions, batch inserts and PostgreSQL `COPY` for bulk loading (compared against JPA `saveAll`) |
| CSV parsing | Apache Commons CSV, streamed row by row |
| Realtime feed | Protocol Buffers: Java classes generated from the official `gtfs-realtime.proto` on every build (`protobuf-maven-plugin`, `protoc` 4.36.2) |
| Tests | JUnit 5, Testcontainers |
| Build / run | Maven wrapper, Docker Compose |

---

## Running it locally

### Prerequisites

- **An OC Transpo API key** for the live feeds (from the [developer portal](https://www.octranspo.com/en/plan-your-trip/travel-tools/developers), product GTFS-RT), stored in the environment variable `OCTRANSPO_API_KEY`. Never put it in a file in the repository. On Windows: `setx OCTRANSPO_API_KEY "your-key"` in a normal PowerShell window, then restart your IDE. Not needed for the tests.
- **JDK 25**
- **Docker Desktop**, running (on Windows, with WSL 2)
- The **OC Transpo GTFS static zip**, from the [OC Transpo developers page](https://www.octranspo.com/en/plan-your-trip/travel-tools/developers) or the [Mobility Database (feed mdb-2154)](https://mobilitydatabase.org/feeds/gtfs/mdb-2154). The app downloads it by itself; a copy unzipped into `data/gtfs/GTFSExport/` (so that files like `data/gtfs/GTFSExport/stops.txt` exist) is only needed for the JPA benchmark.

No local PostgreSQL or global Maven install is needed: the database runs in Docker and the project includes the Maven wrapper.

### 1. Start the database

Every time you start working, from the project root:

```bash
docker compose up -d     # start PostgreSQL in the background
docker compose ps        # the "db" service should show "Up"
```

The database listens on `localhost:15432` (database `ghostbus`, user `ghostbus`). The password comes from the `DB_PASSWORD` environment variable and defaults to `localdevpassword` for local development.

### 2. Run the app

```bash
./mvnw spring-boot:run          # macOS / Linux
.\mvnw.cmd spring-boot:run      # Windows (PowerShell)
```

On startup, Flyway creates or updates the tables. Spring Boot's Docker Compose support also starts the database if it isn't already running. Check that it's up:

```
GET http://localhost:8080/actuator/health   →   {"status":"UP"}
```

### 3. The schedule loads by itself

Nothing to run by hand: while the app is running, it checks for a new OC Transpo schedule **10 seconds after startup and then every 6 hours** (settings under `ghostbus.gtfs` in `application.yaml`). Each check downloads the zip, compares its SHA-256 with the active schedule's, and imports it only if it changed (about a minute for ~5.4 million rows; an unchanged check takes about 5 s). It needs the database running (step 1) and an internet connection.

Watch the log for lines from `GtfsFeedDownloader`, `GtfsScheduleUpdater` and `GtfsScheduleImporter`. To see every import attempt:

```bash
docker compose exec db psql -U ghostbus -d ghostbus -c "SELECT id, status, publisher_version, feed_start_date, feed_end_date, import_finished_at, error_message FROM feed_versions ORDER BY id;"
```

To turn the automatic check off (for example while working offline), set `ghostbus.gtfs.update-enabled: false`.

### 4. Each day's trips are planned by themselves

About 30 seconds after startup, and then every 15 minutes, the app records yesterday's and today's planned trips in `trip_statuses` as `SCHEDULED` (log lines like `Planned 8213 trips on 3 services for 2026-12-01 in 275 ms`). Running again adds nothing new for trips already recorded. If a new schedule was imported during the day, the next run switches that day over to it from the moment it became active (log line `Schedule changed at ...: removed N unseen trips for <date>`); trips that already started, and trips the live feed has reported, keep their rows. Settings are under `ghostbus.planner` and `ghostbus.time-zone`. To see what was planned:

```bash
docker compose exec db psql -U ghostbus -d ghostbus -c "SELECT service_date, feed_version_id, COUNT(*) FROM trip_statuses GROUP BY service_date, feed_version_id ORDER BY service_date, feed_version_id;"
```

The thresholds the trip status rules use (grace period, how long a tracked bus can go quiet, how close to the last stop counts as finished) are under `ghostbus.engine`. They aren't applied to the database yet: that waits for the realtime poller.

### Optional: rerun the JPA benchmark

The JPA comparison for `stop_times` runs only with the `jpa-benchmark` profile. It loads all of `stop_times.txt` with JPA inside a transaction, prints the time and Hibernate's statement count, then rolls back, so the loaded schedule is unchanged.

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=jpa-benchmark          # macOS / Linux
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=jpa-benchmark"    # Windows
```

In IntelliJ, set **Active profiles** to `jpa-benchmark` in the run configuration, and clear it afterwards. The profile turns off the web server and Docker Compose support, so start the database first (step 1).

### 5. Run the tests

```bash
./mvnw test          # macOS / Linux
.\mvnw test          # Windows (PowerShell; .\mvnw.cmd test also works)
```

155 tests: unit tests for the CSV reader, the feed-health rules, the live-feed decoder (on a real snapshot of both OC Transpo feeds in `src/test/resources/gtfsrt/`), GTFS times, the calendar rules (which services run on a date, checked against a slice of the real OC Transpo calendar), the conversion of schedule times to real moments (including both daylight-saving change days) and the trip status rules (one test per worked example in `docs/STATE_ENGINE.md`, including feed outages and cancellations), and integration tests that import a tiny fake feed (`src/test/resources/gtfs/tiny/`), plan its trips into `trip_statuses` and switch a day over to a newer schedule, in a throwaway PostgreSQL + PostGIS container started by Testcontainers, so Docker must be running. The tests switch the automatic schedule download and the planner job off. GitHub Actions (`.github/workflows/ci.yml`) runs the same tests on every push and pull request; no test calls OC Transpo or needs the API key. JaCoCo measures coverage on every run (report in `target/site/jacoco/index.html`, and as the `coverage-report` artifact of each CI run): 83% of instructions and 79% of branches overall (Dec 4, 2026), 96–100% of branches in the trip status rules and the planner. The classes generated from `gtfs-realtime.proto` are excluded. If the terminal says `JAVA_HOME environment variable is not defined correctly`, point it at your JDK first (PowerShell: `$env:JAVA_HOME = "C:\path\to\jdk-25"`), or run the tests from IntelliJ.

### Useful commands

| Command | What it does |
|---|---|
| `docker compose up -d` | Start the database in the background |
| `docker compose ps` | Check whether the database is running |
| `docker compose logs db` | Show the database's log output |
| `docker compose exec db psql -U ghostbus -d ghostbus` | Open a SQL prompt inside the database (`\q` to quit) |
| `docker compose stop` | Stop the database; the data is kept |
| `docker compose down` | Stop and remove the container; the data is kept (it lives in a volume) |
| `docker compose down -v` | Stop and **delete all data**. Flyway rebuilds the tables on the next app start |

### Troubleshooting

| Error contains | Cause | Fix |
|---|---|---|
| `Connection to localhost:15432 refused` | The database isn't running | Start Docker Desktop, then `docker compose up -d` |
| `docker: command not found` or a Docker pipe error | Docker Desktop isn't running | Start Docker Desktop and wait until it says it's running |
| `password authentication failed` | `DB_PASSWORD` doesn't match the password the database volume was created with | Use the original password, or `docker compose down -v` to start fresh (deletes data) |
| `relation "..." does not exist` | Flyway hasn't created the tables yet | Run the app once (step 2) |
| `Migration checksum mismatch` | A migration file that already ran was edited | Locally: `docker compose down -v` and restart. Never edit a migration that has run anywhere else; add a new one |
| `NoSuchFileException` or `FileNotFoundException` for a `.txt` file | The GTFS files aren't in `data/gtfs/GTFSExport/`, or the run's working directory isn't the project root | Unzip the feed there; set the run configuration's working directory to the project root |
| `Error downloading https://...GTFSExport.zip` or `HTTP 4xx/5xx from ...` | No internet connection, or OC Transpo moved or blocked the file | Check the address in a browser; update `ghostbus.gtfs.schedule-url` if it moved |
| `JAVA_HOME environment variable is not defined correctly` | Running `mvnw` from a terminal that doesn't know where Java is | For this window: `$env:JAVA_HOME = "C:\path\to\jdk-25"`. Permanently: `setx JAVA_HOME "C:\path\to\jdk-25"` (new terminals only). Or run from IntelliJ's Maven panel |
| `The term 'mvnw' is not recognized` (PowerShell) | PowerShell doesn't run programs from the current folder by name | Type `.\mvnw` instead of `mvnw` |
| Many tests error with `ApplicationContext failure threshold (1) exceeded` | Spring couldn't start the app for the tests (often a missing or mis-indented setting in `application.yaml`); this line only repeats the first failure | Find the one test that says `Failed to load ApplicationContext` and read its last `Caused by:`. PowerShell: `Select-String -Path target\surefire-reports\<TestClass>.txt -Pattern "Caused by"` |
| `Could not bind properties to 'TripStatusLimits'` … `NullPointerException: gracePeriod` | A `ghostbus.engine` setting is missing, misspelled, or nested at the wrong level in `application.yaml` | `engine:` must sit directly under `ghostbus:` (same column as `gtfs:` and `planner:`), with `grace-period`, `quiet-time` and `near-end-stops` under it |
| `The column name ... was not found in this ResultSet` | A row mapper asked for a name that isn't a column of the query (often the Java field name instead of the SQL column name) | Use the column name from the `SELECT`, e.g. `import_finished_at`, not `activatedAt` |
| `Can't infer the SQL type to use for an instance of java.time.Instant` | An `Instant` was passed straight to `JdbcTemplate` | Pass `instant.atOffset(ZoneOffset.UTC)` instead |
| `Package statement is not allowed in compact source files` | Some fields or methods ended up outside the `class { ... }` block (a missing class line or an extra `}`), so Java 25 reads the file as a "compact source file" | Wrap everything in the class; don't remove the `package` line |
| `'PT6Ho' is not a valid ISO-8601 duration` (or similar) at startup | A typo in a duration setting in `application.yaml` | Durations look like `PT30S`, `PT15M`, `PT6H` |
| A `feed_versions` row is stuck on `LOADING` | The app was stopped during an import | Nothing to do: the next check marks it `FAILED` ("Interrupted") |

---

## Project layout

```
src/main/java/com/hirokombe/ghostbus/
  gtfs/                       Reusable GTFS code (no ghost-bus logic)
    GtfsCsvReader.java          Streams a GTFS CSV file row by row (handles a UTF-8 BOM)
    GtfsRow.java                Typed, validated access to one CSV row
    GtfsTime.java               "25:30:00" -> 91800 seconds (times past midnight)
    model/                      One Java record per GTFS file
    importer/                   Getting the schedule into the database
      GtfsScheduleJob.java        Checks for a new schedule at startup and every 6 hours (@Scheduled)
      GtfsScheduleUpdater.java    Downloads the zip, compares its SHA-256, imports only if it changed
      GtfsFeedDownloader.java     Downloads the zip to a temporary file, hashing it on the way
      DownloadedFeed.java         The downloaded zip and its hash; deletes the file when closed
      GtfsScheduleImporter.java   Replaces the whole schedule from a folder (or an open zip), in one transaction
      GtfsScheduleWriter.java     Writes parsed rows to PostgreSQL (batch inserts; COPY for stop_times)
      FeedVersionRepository.java  Records every import attempt in feed_versions; finds the active one
      ActiveFeedVersion.java      The active schedule's id and the moment it became active
    calendar/                   What runs on a date
      ServiceCalendar.java        Which service_ids run on a date (calendar + calendar_dates rules)
      ServiceDay.java             GTFS seconds -> real moments ("noon minus 12 hours", safe on clock-change days)
      ServiceCalendarRepository.java  Loads calendar and calendar_dates from the database into a ServiceCalendar
  planner/                    Ghost-bus side: each day's planned trips
    PlannedTrip.java            One planned trip: route, headsign, first departure, last arrival, last stop
    PlannedTripRepository.java  Lists the trips of a set of services in one query
    TripStatusRepository.java   Saves trips as SCHEDULED rows (safe to run twice); removes unseen rows of an older schedule
    DailyPlanner.java           planDay(date): services -> trips -> SCHEDULED rows; switches a day to a new schedule
    DailyPlannerJob.java        Plans yesterday and today 30 s after startup, then every 15 minutes
  engine/                     Ghost-bus side: the trip status rules (no database, no clock)
    TripStatus.java             The 8 statuses, spelled like the database CHECK
    TripFacts.java              What the rules know about one trip (schedule times, last sighting, cancelled)
    FeedHealth.java             Since when the live feed has been working ("healthy since"), worked out from feed sightings
    FeedSighting.java           One new feed: when OC Transpo built it, when we first downloaded it
    TripStatusLimits.java       Grace period, quiet time, near-end stops (from ghostbus.engine in application.yaml)
    TripStatusRules.java        decide(trip, feed, now): the new status
  realtime/                   Ghost-bus side: OC Transpo's live feeds
    GtfsRealtimeDecoder.java    Feed bytes -> our own records (missing or odd values become null)
    VehicleObservation.java     One bus from the vehicle-positions feed (like a vehicle_observations row)
    TripUpdateObservation.java  One trip from the trip-updates feed, incl. cancellations
    DecodedFeed.java            A decoded feed: the feed's own timestamp + its observations
    RealtimeFeedClient.java     Downloads one feed with the API key; returns the HTTP status and bytes
    RealtimePoller.java         One poll of one feed: download, decode, save (unless already saved), log in feed_polls
    RealtimePollJob.java        Runs both polls every 30 s (ghostbus.realtime.*)
    ObservationRepository.java  Saves vehicles and trip updates (one batch per poll)
    FeedPollRepository.java     The feed_polls logbook; newest feed timestamp and new-feed sightings per feed
    FeedHealthService.java      Since when both feeds have been healthy (newest feed at most 3 min old)
  benchmark/                  JPA loading benchmark, runs only with the jpa-benchmark profile
src/main/protobuf/
  gtfs-realtime.proto         Official GTFS-Realtime schema; Java classes are generated from it on every build
src/test/resources/gtfs/tiny/  A nine-file fake GTFS feed for the importer tests
src/test/resources/gtfsrt/     One real snapshot of both live feeds (Dec 4, 2026) for the decoder tests
src/main/resources/
  db/migration/               Flyway migrations (V1 schedule, V2 tracking, V3 indexes)
  application.yaml
docs/
  DATABASE.md                 Schema, design decisions and indexes, with diagrams
  NOTES.md                    Findings from the real OC Transpo data, and performance measurements
  STATE_ENGINE.md             Trip status rules (diagram, rules in order, 18 worked examples) and the mid-day schedule change rule
  MILESTONES.md               Project plan
compose.yaml                  PostgreSQL + PostGIS for local development
```

## Design highlights

Details and trade-offs are in [`docs/DATABASE.md`](docs/DATABASE.md).

- **One schedule at a time, replaced in a single transaction.** A failed import rolls back completely, so the previous schedule stays in place instead of leaving a half-loaded one. This was tested by forcing a failure after loading: the deletes and all inserts were undone.
- **Times past midnight stored as seconds.** GTFS times like `25:30:00` (1:30 a.m., but part of the previous day's service) don't fit PostgreSQL's `TIME` type, so they're stored as seconds from the start of the service day.
- **Strict constraints on the schedule, permissive on the live feed.** Bad schedule data fails the import loudly; unexpected live-feed data is stored as-is so no poll is lost.
- **Bulk-load method chosen by measurement.** `stop_times` (2.9 million rows) was loaded three ways: PostgreSQL `COPY` (~25–31 s), JDBC `batchUpdate` (~33–40 s) and tuned JPA (70.6 s). The loader uses `COPY`; the JPA benchmark is kept in its own package behind a Spring profile so the comparison can be rerun.
- **Every import is recorded.** A `feed_versions` row is saved as `LOADING` before the load starts (so even a crash leaves a record), switched to `ACTIVE` in the same transaction as the new schedule, or marked `FAILED` with the root cause. It also stores the publisher's version name and validity dates from `feed_info.txt` (e.g. `S1000528`, Nov 20 to Dec 20, 2026). A newer import turns the old `ACTIVE` row into `SUPERSEDED`, and a unique partial index allows only one `ACTIVE` row. Tested by importing from a missing folder: the failure was recorded, every table kept its rows, and the previous schedule stayed active.
- **Download once, reload only when the schedule changed.** The app downloads OC Transpo's zip, computes its SHA-256 in the same pass, and skips the import if it matches the active schedule's (a skipped check takes about 5 s instead of about a minute). The files are read straight out of the zip, without unzipping to disk.
- **The importer doesn't care where the files come from.** `GtfsScheduleImporter.importFrom(Path)` takes a folder, gets its database access from Spring, and lets failures propagate to the caller after rolling back, so the same code can run from a startup check, a weekly job or a test.
- **Calendar exceptions are not optional.** OC Transpo's weekly calendar alone would plan trips that never run: in the current schedule, some services are removed on every date in their range, and Line 1's replacement services exist only as added dates. `ServiceCalendar` applies both files, is plain Java (no database) so it's quick to unit-test, and its tests use dates taken from the real calendar.
- **Daylight saving time handled the way GTFS defines it.** Schedule times count from "noon minus 12 hours" on the service date, not from midnight. On the two clock-change days that start point is 1:00 a.m. or 11:00 p.m. the evening before; counting from midnight would put every trip after 2 a.m. an hour off. `ServiceDay` does the arithmetic on exact instants, and its tests cover both change days.
- **No foreign keys from tracking history into the schedule.** Trip IDs (and even service IDs) can change with each schedule version, so trip statuses copy the few schedule facts they need instead of pointing at rows that will be replaced.
- **A new schedule mid-day doesn't create fake ghosts.** OC Transpo republishes often and trip IDs change between versions. The moment the new schedule becomes active is the switch-over: trips that started before it keep their rows (they were judged while their IDs were live), old rows after it are replaced by the new schedule's trips unless the live feed already reported them, and new trips that "already happened" aren't added. The change runs in one transaction and is safe to repeat; 12 worked examples are in [`docs/STATE_ENGINE.md`](docs/STATE_ENGINE.md), each with a test.
- **Live-feed classes generated from the official schema.** A test on a real feed snapshot showed the published Java bindings were too old to recognise added (`NEW`) trips, and the protobuf runtime flagged their generated code as vulnerable. The project now compiles Google's current `gtfs-realtime.proto` on every build, pinned to the runtime's version. Only the decoder touches protobuf; the rest of the app sees plain records.
- **Trip status rules are one pure method.** `TripStatusRules.decide(trip, feed, now)` takes plain values (the current time included) and returns a status, with no database or clock, so each of the 18 worked examples in [`docs/STATE_ENGINE.md`](docs/STATE_ENGINE.md) is a one-line test.
- **Only accuse with a healthy feed.** `GHOST` and `VANISHED` are the only statuses that blame the agency, and each requires the live feed to have been working for the whole time we were waiting (since the scheduled start, or since the last sighting). During an outage a trip stays `MISSING` or `TRACKED`. An announced cancellation is `CANCELLED`, never `GHOST`, and a late sighting turns a `GHOST` back into `TRACKED`.

## Measured so far

From [`docs/NOTES.md`](docs/NOTES.md). Local development machine; only numbers actually measured.

| What | Rows | Time |
|---|---|---|
| Parse all of `stop_times.txt` into Java records (no database) | 2,901,867 | ~2.2 s |
| Insert routes one row at a time, a new connection and commit per row | 178 | ~1.7 s (~9.4 ms/row) |
| Insert agency, routes and stops one row at a time inside one transaction | 6,021 | ~3.5 s (~0.59 ms/row) |
| Insert shape points with `batchUpdate` (1,000 rows per batch) | 874,720 | ~14.4 s (~0.016 ms/row) |
| Same, with the PostgreSQL driver's `reWriteBatchedInserts=true` | 874,720 | ~9.4 s (~0.011 ms/row) |
| Insert trips the same way | 73,559 | ~1 s |
| Insert stop times the same way | 2,901,867 | ~33–40 s |
| Load stop times with PostgreSQL `COPY` instead | 2,901,867 | **~25–31 s** |
| Load stop times with plain JPA `saveAll` (measured on 100,000 rows, then estimated) | 2,901,867 | ~1 hour (estimate, likely high) |
| Same, with JPA tuned (no `SELECT` before each `INSERT`, Hibernate batching on) | 2,901,867 | **70.6 s** |
| **Load the whole schedule** (clear with `TRUNCATE`, then every table, one transaction; `COPY` for stop times) | 3,856,963 | **~38–45 s** |
| Same, run inside the Spring app through the importer bean | 3,856,963 | 44.5 s (one run) |
| Same, also recording the import in `feed_versions` | 3,856,963 | 51–52 s (three runs) |
| Download the newer schedule (~50 MB zip) and load it straight from the zip | 5,402,962 | 60.8 s (4.4 s download + 56.4 s load; one run) |
| Download again, same SHA-256, import skipped | – | 5.4 s (one run) |
| List one day's planned trips with start, end and last stop (a Sunday, from 4.4 million stop times) | 4,515 trips | 0.18 s (`EXPLAIN ANALYZE`, one run) |
| Plan a whole weekday into `trip_statuses` (calendar, trip query, batch insert), inside the app | 8,213 trips | 0.2–0.3 s warm, 0.8 s on the first run after startup |
| Poll both live feeds every 30 s for 1 h 42 min (download, decode, save) | 199 polls per feed | 199/199 succeeded each; 143–660 ms per feed; 45,604 vehicle rows |
| Clear the old schedule first with `DELETE` (all tables full) | 3,856,963 | 247 s (243 s of it in one table) |
| Clear it with one `TRUNCATE` instead | 3,856,963 | 0.02 s |

Wrapping the load in one transaction made row-by-row inserts about 16 times faster per row. Batching went much further: at the row-by-row rate, the 874,720 shape points would take roughly 8.6 minutes (an estimate), but `batchUpdate` loaded them in 14.4 s, and in 9.4 s once the driver rewrote each batch into multi-row `INSERT`s. With batching, the whole schedule (3.86 million rows) loaded in about 50 seconds. Clearing the old schedule turned out to matter as much as loading the new one: `DELETE FROM stops` took 243 s, because each deleted stop made PostgreSQL scan the 2.9 million `stop_times` rows for references. One `TRUNCATE` of all schedule tables takes 0.02 s, which brought a full reload from 249 s back to about 46 s. On the 2.9 million `stop_times` rows, PostgreSQL `COPY` took ~25–31 s against ~33–40 s for `batchUpdate`, usually about a fifth less; both still pay for parsing and for two foreign-key checks per row. Plain JPA `saveAll`, the default in most Spring apps, took about two minutes for just 100,000 of those rows, putting a full load at roughly an hour: about 100 times slower than `batchUpdate`. Hibernate's own statistics showed why: **200,000 SQL statements for 100,000 rows**. Because the IDs come from the feed, Spring Data can't tell new rows from existing ones, so it runs a `SELECT` before every `INSERT`, and each `INSERT` is sent on its own. Fixing both (telling Spring Data each row is new, and turning on Hibernate's batching) cut the statements from 200,000 to 100 and the sample from about two minutes to 5 s. Measured on the full table, tuned JPA took 70.6 s: about twice `batchUpdate` and 2.5 times `COPY`. For a bulk load like this, plain JDBC wins, and `COPY` is the fastest, so the loader uses `COPY` for `stop_times` and the whole schedule reloads in about 40–45 s, including when it runs inside the Spring app. (The JPA runs were started with a JVM flag IntelliJ adds for faster startup. The JDBC import run inside the app with the same flag stayed in its usual range, so the flag doesn't seem to slow the JDBC load; its effect on JPA is still to confirm.)

## Roadmap

- [x] Setup: Spring Boot, PostgreSQL + PostGIS in Docker, Flyway
- [x] Study the OC Transpo GTFS static data ([`docs/NOTES.md`](docs/NOTES.md))
- [x] Database schema and indexes ([`docs/DATABASE.md`](docs/DATABASE.md))
- [x] Static schedule loader: downloads OC Transpo's zip itself every 6 hours, reloads only when it changed, in one transaction, with every attempt recorded; automated tests
- [x] Today's planned service: calendar rules tested on the real calendar, real clock times (overnight trips, daylight-saving days), a `SCHEDULED` row per trip for yesterday and today, refreshed every 15 minutes; 62 automated tests
- [x] Trip status rules: state diagram and 18 worked examples ([`docs/STATE_ENGINE.md`](docs/STATE_ENGINE.md)), one pure method with a test per example (feed outages and cancellations included), thresholds in `application.yaml`; 87 automated tests
- [x] Mid-day schedule change: a day switches to a newly imported schedule from the moment it became active, without fake ghosts from changed trip IDs; 12 worked examples, 110 automated tests
- [x] CI: GitHub Actions runs all tests on every push (Testcontainers included; no API key needed), with a JaCoCo coverage report and a status badge
- [x] Realtime poller: both feeds polled every 30 seconds and saved, every attempt logged in `feed_polls`, unchanged feeds not stored twice, feed health ("healthy since") worked out from the poll log; ran 1 h 42 min with 199/199 successful polls per feed, 1,309 distinct live trips, 99.0% matched to the plan
- [ ] Trip state engine job: apply the rules to every unfinished trip every 30 seconds (needs the poller)
- [ ] REST API
- [ ] Live map
- [ ] Deployment

## Data and attribution

Schedule and realtime data: [OC Transpo open data](https://www.octranspo.com/en/plan-your-trip/travel-tools/developers), used under OC Transpo's developer terms. This project isn't affiliated with or endorsed by OC Transpo or the City of Ottawa.