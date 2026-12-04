# Ghost-Bus Detector — GTFS Data Notes

## Goal
Understand OC Transpo's published transit schedule (GTFS Static) before comparing scheduled trips with live transit data.

## What is GTFS?
**GTFS** stands for **General Transit Feed Specification**. GTFS Static describes what transit services **should** operate. GTFS-Realtime describes live updates such as vehicle positions, trip updates, and cancellations.

## Important GTFS Files

| File | Purpose |
| --- | --- |
| `agency.txt` | Information about the transit agency. |
| `routes.txt` | Transit routes (for example, Route 11). |
| `stops.txt` | Stops, station platforms, and stations, with their IDs and coordinates. |
| `trips.txt` | Individual scheduled journeys on a route. |
| `stop_times.txt` | Scheduled arrival/departure times and stop order for each trip. |
| `calendar.txt` | Regular operating days and date ranges for each service ID. |
| `calendar_dates.txt` | Exceptions that add or remove service on specific dates. |
| `shapes.txt` | Coordinate points outlining route paths. |
| `feed_info.txt` | Information about the published GTFS dataset. |

## How the IDs Connect

- **`route_id` — Which route?** A route describes the overall transit service.
- **`trip_id` — Which journey?** A trip is one scheduled run on that route, not necessarily one unique physical vehicle.
- **`service_id` — Which days?** A service ID links a trip to a calendar of operating dates.
- **`stop_id` — Which stop?** A stop ID links each row in `stop_times.txt` to a location in `stops.txt`.

**Relationships:** `routes.txt` → `trips.txt` → `stop_times.txt` → `stops.txt`. A trip also links to `calendar.txt` and `calendar_dates.txt` through `service_id`, and to `shapes.txt` through `shape_id`.

**`route_id` is not the number on the bus.** The number riders see is `route_short_name`. For most bus routes the two happen to match (route 11 has `route_id = 11`), but not for the O-Train: Line 1 has `route_id = 1-373` and `route_short_name = 1`. Code must join on `route_id` and display `route_short_name`.

## Real Trip Traced: Route 11

The following details came from the OC Transpo GTFS files we inspected:

| Detail | Value |
| --- | --- |
| `route_id` | `11` |
| `route_short_name` | `11` |
| `route_long_name` | Waller <> Bayshore |
| Trip ID | `10000010` |
| Service ID | `1` |
| `direction_id` | `1` |
| `block_id` | `11-07` |
| Destination (`trip_headsign`) | Lincoln Fields |
| First stop | WALLER / LAURIER E (`stop_id`: `10047`) |
| Scheduled departure | `22:48:00` (10:48 PM) |
| Last stop | LINCOLN FIELDS 4B (`stop_id`: `10160`) |
| Scheduled arrival | `23:35:00` (11:35 PM) |
| Last `stop_sequence` | `55` |
| Scheduled trip duration | 47 minutes |

### When Does This Trip Run?

`calendar.txt` shows that `service_id = 1` runs **on Sundays only**, during **November 20–December 19, 2026**. `calendar_dates.txt` contains **no exceptions** for service ID `1`.

That makes the scheduled Sundays within the date range **November 22, November 29, December 6, and December 13, 2026**.

### Calendar Exceptions

- `exception_type = 1`: **Add** service on that date, even if the normal calendar does not include it.
- `exception_type = 2`: **Remove** service on that date, even if the normal calendar includes it.

The application needs both calendar files; otherwise, it might wrongly expect a trip that was removed from the schedule and flag it as a ghost bus. A calendar exception alone doesn't tell us whether an individual bus actually appeared.

**Real example from this feed:**

```csv
service_id,date,exception_type
5,20261122,2
```

- `service_id = 5` normally includes Sundays.
- November 22, 2026 is a Sunday, but `exception_type = 2` removes that service on that specific date.
- Therefore, trips assigned to `service_id = 5` **should not be expected** on November 22, and they **should not be classified as ghosts** for failing to appear.
- In fact, service `5` is removed on **every** Sunday in its range, so it never runs in this schedule (see Calendar under Dataset Observations).

### Overnight Trips and GTFS Service Days

GTFS can represent departures after midnight with hour values **greater than 23**:

| GTFS time | Real-world clock time |
| --- | --- |
| `23:30:00` | 11:30 PM, same day |
| `24:15:00` | 12:15 AM, following day |
| `25:30:00` | 1:30 AM, following day |

**Important distinction:** A trip scheduled for **Sunday** at `25:30:00` takes place at **1:30 AM Monday**, but it still belongs to **Sunday's service day**. When deciding whether this trip should run, evaluate the **Sunday** calendar and its exceptions, not just the Monday calendar.

This matters because a schedule-processing system that only checks today's calendar could miss valid overnight trips or mark them incorrectly.

### Daylight Saving Time

The GTFS spec measures times from **"noon minus 12 hours"** on the service day, not from midnight. On normal days these are the same. On the two days a year when clocks change, they differ by one hour:

- To turn a GTFS time into a real timestamp, start at **noon on the service day in `America/Toronto` time**, subtract 12 hours, then add the GTFS seconds.
- Starting from midnight instead would put every trip on a clock-change day one hour off.

The database stores GTFS times as **seconds since the start of the service day** (`25:30:00` → `91800`), because PostgreSQL's `TIME` type can't hold values past `24:00:00`.

### Shapes: How Scheduled Paths Are Drawn

A trip's `shape_id` links it to a sequence of geographical points in `shapes.txt`.

For our Route 11 trip `10000010`:

- `shape_id`: `shp-11-54`
- First shape record: `shp-11-54,45.424434,-75.687027,1,0`
- The first coordinate matches the coordinates of the first stop, **WALLER / LAURIER E**.

| Field | Meaning |
| --- | --- |
| `shape_id` | Identifies a scheduled path |
| `shape_pt_lat`, `shape_pt_lon` | Latitude and longitude of a point |
| `shape_pt_sequence` | Order in which to connect points when drawing the path |
| `shape_dist_traveled` | Distance along the path, when provided |

**`stop_sequence` vs. `shape_pt_sequence`:** `stop_sequence` orders the **scheduled stops**, while `shape_pt_sequence` orders **map points between and around stops**. A trip could have 30 stops but 500 shape points because roads curve and turn. Shapes describe the **planned path**, not actual GPS tracking.

Knowing the last observed vehicle position relative to the destination might later help distinguish a trip that likely **completed** from one that **vanished early**. But location and timing alone are not proof that the vehicle reached its destination.

## Dataset Observations

### Row counts (this snapshot)

| File | Data rows (excluding header) |
| --- | --- |
| `agency.txt` | 1 |
| `routes.txt` | 178 |
| `stops.txt` | 5,842 |
| `trips.txt` | 73,559 |
| `calendar.txt` | 18 |
| `calendar_dates.txt` | 52 |
| `stop_times.txt` | 2,901,867 |
| `shapes.txt` | 874,720 |

These are the expected row counts for the database tables after an import. `stop_times.txt` is too large for one Excel worksheet.

**Confirmed in the database:** `agency` (1), `routes` (178) and `stops` (5,842) load with exactly these counts. `services` (no file of its own) has **22** rows: see Calendar. `calendar` (18) and `calendar_dates` (52) also match. `shape_definitions` (no file of its own) has **704** rows: see Shapes. `shapes` (874,720), `trips` (73,559) and `stop_times` (2,901,867) match. **Every table now loads with the expected count.**

### Newer snapshot: `S1000530` (downloaded Nov 28, 2026)

The app's first automatic download (step 13c) brought a newer schedule than the files above, so counts changed:

| Table | `S1000528` (files above) | `S1000530` (downloaded) |
| --- | --- | --- |
| `agency` | 1 | 1 |
| `routes` | 178 | 177 |
| `stops` | 5,842 | 5,841 |
| `services` | 22 | 27 |
| `calendar` | 18 | 23 |
| `calendar_dates` | 52 | 66 |
| `shape_definitions` | 704 | 697 |
| `shapes` | 874,720 | 869,429 |
| `trips` | 73,559 | 110,600 |
| `stop_times` | 2,901,867 | 4,416,101 |

- Valid 2026-11-27 to 2026-12-20 (the earlier one: 2026-11-20 to 2026-12-20).
- **About 50% more trips and stop times.** Cause confirmed (Dec 1): each numbered service is a full copy of one day's bus timetable under new trip IDs, one copy per week (see "Planned trips query" below).
- **Trip `10000010` no longer exists**, so trip IDs really do change between versions, as the schema assumed (tracking history copies schedule facts instead of pointing at `trips`).
- OC Transpo republishes often: the Mobility Database lists copies from Nov 13, Nov 19 and Nov 21, 2026, before this one.

### Calendar in `S1000530` (checked Nov 30, 2026)

Checked with SQL against the loaded schedule (`feed_versions` row 6, `S1000530`, still `ACTIVE` on Nov 30).

**Service IDs are reshuffled between versions.** In `S1000528`, service `1` was Sunday-only; in `S1000530`, it is Wednesday-only, and Sunday is `5` and `6`. Like trip IDs, service IDs must never be hard-coded in the app.

**`calendar.txt` (23 services):**

| Days | Services | Date range |
| --- | --- | --- |
| Monday only | `2`, `7`, `16` | Nov 27 – Dec 19 |
| Tuesday only | `8`, `11` | Nov 27 – Dec 19 |
| Wednesday only | `1`, `4` | Nov 27 – Dec 19 |
| Thursday only | `3`, `12`, `14` | Nov 27 – Dec 19 |
| Friday only | `10`, `15` | Nov 27 – Dec 19 |
| Saturday only | `9`, `13` | Nov 27 – Dec 19 |
| Sunday only | `5`, `6` | Nov 27 – Dec 19 |
| Mon–Fri | `SEPT26-TCFDFri-Weekday-02`, `SEPT26-TRILLTP-Weekday-01` | Nov 27 – Dec 18 |
| Mon–Fri | `SEPT26-TCFDMth-Weekday-01` | Nov 27 – Dec 17 |
| Saturday | `SEPT26-TCFDSat-Saturday-01`, `SEPT26-TRILSAT-Saturday-02` | Nov 28 – Dec 19 |
| Sunday | `SEPT26-TCFDSun-Sunday-01`, `SEPT26-TRILSUN-Sunday-02` | Nov 27 – Dec 13 |

**`calendar_dates.txt` (66 exceptions):**

- The same four services still exist **only** in `calendar_dates.txt`: `SEPT26-CFDSU-Sunday-03`, `SEPT26-CFDMTh-Weekday-03`, `SEPT26-CFDFri-Weekday-03`, `SEPT26-CFDSA-Saturday-03`.
- **Line 1 replacement schedule, now Sat Nov 28 – Sat Dec 5:** the regular `TCFD` services are REMOVED and the `CFD…-03` services ADDED (`CFDSA-03` Nov 28 and Dec 5, `CFDSU-03` Nov 29, `CFDMTh-03` four days Nov 30 – Dec 3, `CFDFri-03` Dec 4).
- **Numbered services for the same weekday take turns.** Sunday: `6` is REMOVED on Dec 6 and 13, so it runs only Nov 29; `5` is REMOVED on Nov 29 and runs Dec 6 and 13, where it also has redundant ADDED rows.
- **Service `7` (Monday) is likely never run:** it is REMOVED on three dates from Nov 30 to Dec 14, matching the three Mondays in its range (to confirm with the planner code). Other numbered services may be the same (to confirm).
- **Nothing runs on Sunday, Dec 20**, although `feed_end_date` is Dec 20: every Sunday range ends by Dec 19 and no exception mentions Dec 20. The planner must handle a date with no trips.

**Services worked out by hand with the planner rule (expected values for tests):**

| Service day | Services that run |
| --- | --- |
| Sun 2026-11-29 | `6`, `SEPT26-TRILSUN-Sunday-02`, `SEPT26-CFDSU-Sunday-03` |
| Mon 2026-11-30 | `2`, `SEPT26-TRILLTP-Weekday-01`, `SEPT26-CFDMTh-Weekday-03` |

- Nov 29 shows all three kinds: in `calendar` and not removed (`6`, `TRILSUN`), in `calendar` but REMOVED (`5`, `TCFDSun`), and ADDED with no `calendar` row (`CFDSU-03`).
- Nov 30 has a redundant ADDED row: `2` is Monday in `calendar` and is also ADDED on Nov 30. It must be counted once.
- **Confirmed in code (Nov 30):** `ServiceCalendar.activeServiceIds` returns exactly these two sets in `ServiceCalendarTest`, which uses a real slice of this feed (10 `calendar` rows, 13 `calendar_dates` rows). The same tests confirm Sun Dec 13 → `5`, `SEPT26-TCFDSun-Sunday-01`, `SEPT26-TRILSUN-Sunday-02` (the last day of a range counts; `6` is REMOVED), and no services on Thu Nov 26 (the day before every range starts) or Sun Dec 20.

**Twin trips.** The same route, headsign and times appear under different service and trip IDs, one per week variant: route 75 to Rideau 23:01 → 24:03 is trip `734010` (service `6`) and `36792160` (service `5`); route 61 to Rideau 23:17 → 24:42 is `11510010` (`6`) and `11229160` (`5`). Confirmed by counting trips per service (Dec 1): this explains the ~50% more trips.

**Example trips for service day Sunday 2026-11-29 (service `6`):**

| Trip | Route | Headsign | First departure | Last arrival | Real times (`America/Toronto`, EST) |
| --- | --- | --- | --- | --- | --- |
| `11510010` | 61 | Rideau | 23:17 | 24:42 | Sun Nov 29 11:17 p.m. → Mon Nov 30 12:42 a.m. (crosses midnight) |
| `18477010` | 14 | St-Laurent | 86400 (24:00:00) | 89100 (24:45:00) | Mon Nov 30 12:00 a.m. → 12:45 a.m. (starts exactly at 24:00) |
| `34669010` | 75 | Rideau | 86460 (24:01:00) | 90180 (25:03:00) | Mon Nov 30 12:01 a.m. → 1:03 a.m. (starts after midnight, ends past 25:00) |

- All three have `service_date = 2026-11-29`, although they run (or finish) on Monday.
- Trip `11229160` (service `5`, twin of `11510010`) must **not** be planned for Nov 29, because service `5` is REMOVED that day.
- `11510010`'s times were read in minutes from IntelliJ's interval display; the other two are raw seconds.

### File format

- Files are UTF-8. French accents (e.g. `DU PORTAGE / DE L' HÔTEL-DE-VILLE`) read correctly only when UTF-8 is specified explicitly.
- `agency.txt`, `routes.txt`, and `stops.txt` have **no byte-order mark (BOM)**. The reader still strips one if present, in case a future file has it.
- Lines end with Windows-style `\r\n`.
- Empty values appear as nothing between commas (`,,`) and are stored as `NULL`.

### Agency

- One agency: `agency_id = 1`, OC Transpo.
- `agency_timezone` is `Canada/Eastern`, an older alias for `America/Toronto`. Java accepts both.
- `agency_id` is filled in on every route, so no special handling is needed for a missing agency ID.

### Routes

| Kind | `route_type` | Example `route_id` | `route_short_name` |
| --- | --- | --- | --- |
| O-Train (light rail) | `0` | `1-373`, `2-354`, `4-354` | `1`, `2`, `4` |
| Bus | `3` | `11`, `105`, `E1`, `R1` | `11`, `105`, `E1`, `R1` |

- There are **three** rail lines (1, 2 and 4). Their `route_id`s have a suffix; bus `route_id`s don't.
- `route_short_name` is not always a number: `E1` (Shuttle-Express Downtown <> Blair) and `R1` (Tunney's Pasture <> Blair) are bus routes with letters. Store it as text.
- `route_sort_order` is empty for the three O-Train lines and filled in for every bus route.
- `route_desc`, `route_url`, and `network_id` are empty on every route.
- `continuous_pickup` and `continuous_drop_off` are `1` on every route.
- **Every `route_type` is `0` (3 routes) or `3` (175 routes)**, so all fit the V1 `CHECK` list. Confirmed by inserting all 178 routes.
- **Every route has `agency_id = 1`**, matching the single agency. Confirmed by the `NOT NULL` and foreign-key checks during the insert.

### Stops

GTFS marks the kind of location with `location_type` (0 = stop/platform, 1 = station, 2 = entrance/exit, …) and links a platform to its station with `parent_station`. OC Transpo uses only **two levels**:

| Kind | `location_type` | `parent_station` | Example `stop_id` | Example name |
| --- | --- | --- | --- | --- |
| Station | `1` | empty | `3009_stn` | RIDEAU |
| Bus platform at a station | `0` | `3009_stn` | `9833` | RIDEAU A |
| O-Train platform at a station | `0` | `3009_stn` | `CD990` | RIDEAU O-TRAIN WEST / OUEST |
| Drop-off-only stop at a station | `0` | `3012_stn` | `10377` | WESTBORO OFF ONLY |
| Ordinary street stop | `0` (or empty) | empty | `10047` | WALLER / LAURIER E |

- **61 stations** (`location_type = 1`), all with IDs ending in `_stn`. They include bus-only Transitway stations (Teron, Eagleson, Moodie, …), not just O-Train stations.
- **245 child stops** point to a station through `parent_station`. All of them are `location_type = 0`. No entrances, generic nodes or boarding areas (types 2–4) appear in the file.
- **`stop_code` is shared** by a station and all its platforms (e.g. `3009_stn`, `9833` and `CD990` all have `stop_code = 3009`). It's the number riders see; `stop_id` is the unique key.
- **O-Train platform IDs** are two letters plus digits (`CD990`, `NA998`, `RF995`). Their names contain `O-TRAIN`, often with a direction (`WEST / OUEST`, `NORTH / NORD`).
- `platform_code` holds the platform letter or number (`A`, `2A`, `1`) when there is one, and is empty for drop-off-only stops and some O-Train platforms.
- **Children appear before their parent station in the file** (e.g. `9833`–`CD995` are listed around `3009_stn`, some before it). This is why the `parent_station` foreign key is `DEFERRABLE INITIALLY DEFERRED`.
- **Confirmed by loading without a transaction:** the 2,029th stop in `stops.txt` has `parent_station = 3000_stn` before `3000_stn` itself appears. A row-by-row, auto-committed insert fails there on `stops_parent_station_fkey` and leaves 2,028 rows behind. Inside one transaction, all 5,842 stops load, because the deferred check runs at commit.
- `location_type` is sometimes written as `0` and sometimes left **empty** on ordinary stops. Both mean 0; the loader turns empty into 0, because the database column is `NOT NULL`.
- `tts_stop_name`, `stop_desc`, `zone_id`, `stop_url`, `stop_timezone`, `wheelchair_boarding` and `level_id` are empty on every station and platform checked.
- All stops have coordinates in the Ottawa area (around `45.x, -75.x`).

**Why it matters for ghost detection:** a trip's `stop_times` (and the live feed) refer to a specific **platform** `stop_id`, not the station. Comparing a bus's position with "the final stop" means using the platform's coordinates, and grouping by station means following `parent_station`.

### Trips

- **`block_id`** groups the trips that one vehicle runs one after another (e.g. `11-07` for trip `10000010`). If an earlier trip in a block runs very late, the next trip in that block may start late too. This could help explain some "missing" trips later.
- `direction_id` is filled in (`0` or `1`), so trips on a route can be split by direction.
- `trip_short_name` is empty on the trip checked.
- **Confirmed in the database:** trip `10000010` reads back as route `11`, service `1`, headsign Lincoln Fields, direction `1`, block `11-07`, shape `shp-11-54`, with `wheelchair_accessible = 1` and `bikes_allowed = 1`.
- **All 73,559 trips passed the foreign keys:** every trip's `route_id` and `service_id` exists, and every non-empty `shape_id` exists in `shape_definitions`.

### Calendar

This section describes the older schedule `S1000528`. For the active schedule, see "Calendar in `S1000530`" above.

- OC Transpo uses **both** `calendar.txt` and `calendar_dates.txt`.

**`calendar.txt` (18 services):**

| `service_id` | Days | Date range |
| --- | --- | --- |
| `1`, `5` | Sunday only | Nov 20 – Dec 19 |
| `7`, `11` | Monday only | Nov 20 – Dec 19 |
| `10` | Tuesday only | Nov 20 – Dec 19 |
| `4` | Wednesday only | Nov 20 – Dec 19 |
| `2`, `9` | Thursday only | Nov 20 – Dec 19 |
| `3` | Friday only | Nov 20 – Dec 19 |
| `6`, `8` | Saturday only | Nov 20 – Dec 19 |
| `SEPT26-TCFDSun-Sunday-01`, `SEPT26-TRILSUN-Sunday-02` | Sunday | Nov 22 – Dec 13 |
| `SEPT26-TCFDMth-Weekday-01` | Mon–Fri | Nov 23 – Dec 17 |
| `SEPT26-TRILLTP-Weekday-01` | Mon–Fri | Nov 23 – Dec 18 |
| `SEPT26-TCFDFri-Weekday-02` | Mon–Fri | Nov 27 – Dec 18 |
| `SEPT26-TCFDSat-Saturday-01`, `SEPT26-TRILSAT-Saturday-02` | Saturday | Nov 28 – Dec 19 |

- Each **numbered** service runs on exactly one day of the week. There is no single "weekday" bus service.
- **Confirmed: the named services belong only to the O-Train** (every trip using them has `route_type = 0`). Checked by joining `trips` to `routes` in the database:
  - `TCFD…` and `CFD…` services are used only by **Line 1** (Confederation), including the four `CFD…-03` replacement services.
  - `TRIL…` services are used only by **Lines 2 and 4** (Trillium and the airport line).
  - Not checked yet: whether any O-Train trip also uses a numbered service.

**`calendar_dates.txt` (52 exceptions) changes the picture a lot:**

- **Four `service_id`s exist only in `calendar_dates.txt`**, with no row in `calendar.txt`: `SEPT26-CFDFri-Weekday-03`, `SEPT26-CFDSA-Saturday-03`, `SEPT26-CFDSU-Sunday-03`, `SEPT26-CFDMTh-Weekday-03`. They run only on the dates where they are ADDED. This is why the schema has a separate `services` table built from both files.
- **Confirmed in the database: `services` has 22 rows.** That's the 18 IDs in `calendar.txt` plus the 4 that exist only in `calendar_dates.txt`. The 52 rows of `calendar_dates.txt` use 16 different `service_id`s (e.g. `SEPT26-TCFDFri-Weekday-02` appears 16 times). `SEPT26-TRILSUN-Sunday-02` and the numbered services `1`, `3`, `4`, `9`, `10` appear only in `calendar.txt`.
- **Confirmed in the database: both calendar files pass the V1 checks.** All 18 `calendar` rows have `start_date <= end_date`; all 52 `calendar_dates` rows have `exception_type` 1 or 2, and no `(service_id, date)` pair repeats. Read back from the database: service `1` is Sunday-only from 2026-11-20 to 2026-12-19, and service `5` has exactly four removals (Nov 22, Nov 29, Dec 6, Dec 13). The only services with no `calendar` row are the four `CFD…-03` services.
- **Some services never run at all once exceptions are applied:**
  - `5` (Sunday) is REMOVED on every Sunday in its range (Nov 22, 29, Dec 6, 13).
  - `2` (Thursday) is REMOVED on every Thursday in its range (Nov 26, Dec 3, 10, 17).
  - Reading `calendar.txt` alone would expect all their trips and flag every one as a ghost.
- **Some services run on one day only:** `8` (Saturday) runs only Nov 21 (where it replaces `6`); `11` (Monday) runs only Nov 23 (where it replaces `7`).
- **Confirmed: names hide day patterns that `calendar.txt` doesn't show.** `SEPT26-TCFDMth-Weekday-01` says Mon–Fri, but every Friday is REMOVED, so it's really Mon–Thu. `SEPT26-TCFDFri-Weekday-02` says Mon–Fri, but Mon–Thu are REMOVED, so it's really Friday only.
- **Replacement schedules:** for Nov 30 – Dec 5, the regular `TCFD` services are REMOVED and the `CFD...-03` services are ADDED instead (reason unknown, possibly planned work on Line 1).
- **Some ADDED rows are redundant:** e.g. `8` is ADDED on Nov 21, a Saturday it already runs on. Harmless, but the planner must not count such a trip twice.

**Rule for the daily planner:** a service runs on date D if (it's in `calendar.txt`, D is in its date range, its weekday flag is true, **and** D isn't REMOVED) **or** D is ADDED for it in `calendar_dates.txt`.

### Stop times

- One `trip_id` appears in multiple `stop_times.txt` rows—one for each scheduled stop on its journey.
- Trip `10000010` has 55 rows, `stop_sequence` 1–55, departing `10047` at 82080 s (22:48:00) and arriving at `10160` at 84900 s (23:35:00), matching the trace.
- Every one of its 55 stops has a scheduled time, and `arrival_time` equals `departure_time` at each stop. (Other trips may still leave times empty at non-timepoint stops.)
- **Times are filled in at non-timepoint stops too.** The first stop of trip `10000010` has `timepoint = 1` and the next stops `timepoint = 0`, yet all have times. Only timepoints are times the bus is held to; the rest are OC Transpo's estimates.
- **`shape_dist_traveled` is filled in** and looks like metres along the shape (`0.0`, `516.49`, `1153.94` for the first three stops). It could help later to measure how far along its route a vehicle was when it disappeared.
- The first stop has `drop_off_type = 1` (no drop-off), as expected at the start of a trip.
- **Confirmed in the database:** trip `10000010` has 55 `stop_times` rows. The first (sequence 1, stop `10047`, 82080 s) and last (sequence 55, stop `10160`, 84900 s = 23:35:00) match the trace. The last stop has `pickup_type = 1` (no pickup at the end of the trip, mirroring `drop_off_type = 1` at the start), and `shape_dist_traveled = 15237.1`, so the trip is about 15.2 km if the unit is metres (to confirm).
- `stop_times` uses **platform-level `stop_id`s**: the trip stops at `9449` (MACKENZIE KING A), `9868` (PARLIAMENT B), `9945` (TUNNEY'S PASTURE D) and ends at `10160` (LINCOLN FIELDS 4B), all children of `_stn` stations.

### Shapes

- 874,720 points in total.
- **704 distinct `shape_id`s**, so about 1,240 points per shape on average. Confirmed by loading `shape_definitions`; `shp-11-54` is among them.
- **Two `shape_id` styles:** plain numbers (`10716`, `10736`, `10783` in `shapes_sample.csv`) and `shp-<route>-<n>` (`shp-11-54`). Store as text.
- **`shape_dist_traveled` is empty on some shapes and filled on others.** Confirmed: the first data row of `shapes.txt` (line 2) has no value, and all 1,000 rows of `shapes_sample.csv` (shapes `10716`, `10736`, `10783`) are empty, while `shp-11-54` has values. The column must stay optional (`Double` in Java, nullable in the database).
- The first point of `shp-11-54` (`45.424434, -75.687027`) is exactly the location of the trip's first stop, `10047`.
- **`shape_dist_traveled` looks shifted by one point.** Points 1→2 and 2→3 are each about 20 m apart, but the values are `0.0`, `0.01`, `20.1` instead of roughly `0`, `20`, `40`. Don't rely on it for precise distances without checking more shapes; computing distance from the coordinates is safer.

### Performance baseline

| Step | Rows | Time | Notes |
| --- | --- | --- | --- |
| Read `stop_times.txt`, check `trip_id` only (no database) | 2,901,867 | ~1.1 s | Streaming CSV reader; other columns parsed for one trip only |
| Read and parse every row into `GtfsStopTime` (no database) | 2,901,867 | ~2.2 s | All 10 columns parsed per row (two times, ints, a double) |
| Read and parse every row into `GtfsShape` (no database) | 874,720 | ~0.5 s | 5 columns per row |
| Insert `routes.txt` one row per `JdbcTemplate.update`, no transaction | 178 | ~1.7 s | ~9.4 ms/row. `DriverManagerDataSource` (no pool): a new connection and a commit for every row |
| Insert `agency` + `routes` + `stops` one row at a time inside **one transaction** | 6,021 | ~3.5–3.6 s | ~0.59 ms/row, about 16× faster per row. One connection and one commit (`TransactionTemplate`). Three runs: 3,550 / 3,474 / 3,643 ms |
| Insert `shapes` with `JdbcTemplate.batchUpdate`, 1,000 rows per batch, one transaction | 874,720 | ~14.4 s | ~0.016 ms/row. Includes re-reading and parsing `shapes.txt`. One run: 14,430 ms |
| Same, with `reWriteBatchedInserts=true` on the JDBC URL | 874,720 | ~9.4 s | ~0.011 ms/row, about 35% less time than without it. One run: 9,375 ms. Later runs: 7.1–7.8 s |
| Insert `trips` with `batchUpdate` + `reWriteBatchedInserts=true`, 1,000 per batch | 73,559 | ~0.95 s | ~0.013 ms/row. One run: 951 ms. Whole load without `stop_times`: ~13.3 s |
| Insert `stop_times` with `batchUpdate` + `reWriteBatchedInserts=true`, 1,000 per batch | 2,901,867 | ~34–40 s | ~0.012–0.014 ms/row, including parsing (~2.2 s of it). Two runs: 33,559 / 39,991 ms |
| **Whole schedule**, every table, one transaction, starting with `stop_times` empty | 3,856,963 | ~50 s | One run: 49,717 ms |
| Whole schedule, all tables full at the start, cleared with one `TRUNCATE` | 3,856,963 | ~46 s | Two runs: 46,774 / 45,749 ms. `TRUNCATE` 26 / 19 ms; `stop_times` 33.4 / 32.9 s |
| Load `stop_times` with PostgreSQL `COPY` (`CopyManager.copyIn`, CSV built with `CSVPrinter`), 10,000 rows per `COPY` | 2,901,867 | ~25–31 s | Three runs: 27,972 / 25,416 / 30,545 ms, including parsing. Usually about a fifth less time than `batchUpdate` (~33–40 s) |
| Whole schedule with `COPY` for `stop_times` (everything else `batchUpdate`) | 3,856,963 | ~38–45 s | Three runs: 43,428 / 38,488 / 44,552 ms. `TRUNCATE` 29 ms, `shapes` 7.7 s, `trips` 1.3 s, `stop_times` 30.5 s in the third run |
| Same load through the `GtfsScheduleImporter` bean inside the Spring app (`import-check` profile: Spring Boot's HikariCP pool and transaction manager, IntelliJ's `-XX:TieredStopAtLevel=1`) | 3,856,963 | ~44.5 s | One run: 44,503 ms, timed around the whole `importFrom` call. `TRUNCATE` 6 ms, `shapes` 7.7 s, `trips` 1.1 s, `stop_times` 30.8 s. Same range as the plain `main` |
| Same, with the `feed_versions` logbook (one `LOADING` insert before, two `UPDATE`s at the end) | 3,856,963 | ~51–52 s | Three runs (importer's own log): 51,139 / 52,463 / 51,829 ms. `shapes` 9.1–11.5 s, `stop_times` 33.5–36.6 s. The logbook adds three tiny statements, so the gap from 44.5 s is in the loading itself, most likely machine load |
| Same, also reading `feed_info.txt` | 3,856,963 | ~42.6 s | One run: 42,561 ms. `shapes` 7.9 s, `trips` 1.1 s, `stop_times` 28.6 s. Back in the 13a range, which supports the 51–52 s runs being machine load, not the logbook |
| Download the zip (~50 MB) and compute its SHA-256 while streaming | (zip) | ~4.4–5.4 s | Two runs: 4,364 / 5,364 ms, home internet connection |
| Whole import of the **newer** schedule `S1000530`, read straight from the downloaded zip | 5,402,962 | ~56.4 s | One run: 56,368 ms (60.8 s with the download). `stop_times` 4,416,101 rows in 43.5 s (~0.0098 ms/row, about the same per row as before) |
| Same zip again: hash matches the `ACTIVE` row, import skipped | – | ~5.4 s | One run: 5,373 ms in total, almost all of it the download |
| Load the first 100,000 `stop_times` rows with plain JPA `saveAll` (entity with an assigned composite ID, 1,000 per `saveAll`, `flush` + `clear` after each) | 100,000 | 117–131 s | ~1.2–1.3 ms/row. Two runs: 130,536 / 116,999 ms, inside the Spring app, rolled back afterwards. **Estimate for all 2,901,867 rows: ~57–63 min**, roughly 100–115× `batchUpdate`. Hibernate statistics: **200,000 statements for 100,000 inserts** |
| Same 100,000 rows with JPA tuned: entity implements `Persistable` with `isNew() = true`, `hibernate.jdbc.batch_size: 1000`, `hibernate.order_inserts: true`, `reWriteBatchedInserts=true` | 100,000 | **5.2 s** | ~0.05 ms/row, about 23× faster than plain JPA. One run: 5,160 ms. Hibernate statistics: **100 statements** for 100,000 inserts (one per batch of 1,000). **Estimate for all rows: ~150 s (~2.5 min)**, still about 4–5× `batchUpdate`. The timing includes skimming the rest of the file after the sample (~1 s), so the estimate is slightly high |
| **All** `stop_times` rows with tuned JPA (same settings, last partial batch flushed) | 2,901,867 | **70.6 s** | ~0.024 ms/row. One run: 70,583 ms. Hibernate statistics: **2,902 statements** (2,901 full batches + 1 for the last 867 rows), 2,901,867 inserts. About 2× `batchUpdate`, 2.5–2.8× `COPY`. The 100,000-row sample had predicted ~150 s, twice the real time |
| Whole schedule again, with all tables already full, cleared with `DELETE`s | | ~249 s | One run: 248,657 ms. The timed inserts took about the same as before, so the extra ~200 s was spent **outside** them, most likely in the `DELETE`s that clear the old data (see below) |

The second row is the real floor for any import: whatever the database step adds comes on top of about 2.2 s. Parsing every column roughly doubled the time compared with reading alone.

Moving from one connection and commit per row to one transaction made row-by-row inserts about 16× faster. These runs can't tell whether the saving comes mostly from fewer connections or fewer commits (**to confirm**). Even at ~0.59 ms/row, `stop_times` would take roughly 28 minutes (an estimate, not measured), so the large tables need `batchUpdate` or `COPY`.

Batching confirmed this on `shapes`: one row at a time at ~0.59 ms/row would take roughly 8.6 minutes (estimate), while `batchUpdate` took 14.4 s, and 9.4 s with `reWriteBatchedInserts=true`. That's about 35× and 55× less time per row. The per-row comparison is rough, because the row-by-row figure was measured on different tables. Each batch timing is a single run.

**Clearing a full schedule with `DELETE` is slow; `TRUNCATE` fixes it (confirmed).** Measured with all tables full, each statement timed inside a transaction that was then rolled back:

| Clearing method | Time |
| --- | --- |
| One `DELETE` per table, children first | **247.2 s** in total, of which `DELETE FROM stops` alone took **242.9 s**. Every other table took under 2 s (`stop_times` 1.4 s, `trips` 1.8 s, `shapes` 0.3 s) |
| One `TRUNCATE` listing all ten schedule tables | **0.019 s** |

This matches the explanation: deleting a stop makes PostgreSQL check that no `stop_times` row still points to it, and with no index on `stop_times.stop_id` each of the 5,842 checks reads the whole table, including the 2.9 million rows deleted earlier in the same transaction. `TRUNCATE` empties the tables at once with no row-by-row checks, and in PostgreSQL it can still be rolled back. Both experiments were rolled back and the data was still loaded afterwards.

**`COPY` vs `batchUpdate` on `stop_times` (confirmed):** `COPY` took ~25–31 s (three runs), `batchUpdate` ~33–40 s (four runs), so `COPY` usually saved about a fifth of the time. Runs of the same method vary by a few seconds, so the exact gap is rough. The gap is smaller than the shapes batching gain because both timings share the same fixed costs: reading and parsing the file (~2.2 s), and PostgreSQL checking two foreign keys (`trip_id`, `stop_id`) for every row, which `COPY` also does (likely the bigger share; to confirm). The `COPY` run's data was checked: trip `10000010`'s first and last rows match the `batchUpdate` run exactly, and no headsign was stored as an empty string (all blanks are `NULL`). A third run, after the `batchUpdate` method was deleted, gave the same read-back and all ten counts.

**Chosen for the loader: `COPY` for `stop_times`.** It was the fastest method in every run, and the code is short (build CSV with `CSVPrinter`, send it with `CopyManager.copyIn`). The costs: it only works on PostgreSQL (the driver's `org.postgresql` classes are needed at compile time, so the driver is no longer `runtime`-scoped in `pom.xml`), and each 10,000-row chunk is built as text in memory first (a few MB). The other tables keep `batchUpdate` or one row at a time, because they're small enough that the difference doesn't matter. The `batchUpdate` method for `stop_times` was deleted. The JPA benchmark code was kept, moved to its own `benchmark` package and only runs with the `jpa-benchmark` profile, so the comparison can be rerun.

**Plain JPA `saveAll` on `stop_times` (measured on a sample):** 100,000 rows took 117–131 s (two runs), about 1.2–1.3 ms per row, so the full table would take roughly an hour (estimate), about 100 times slower than `batchUpdate`. **Cause confirmed** with Hibernate's statistics, read in code (the "Session Metrics" log lines did not appear with Hibernate 7.4 and Spring Boot's default logging): **200,000 statements for 100,000 inserts**, exactly two per row. The entity's ID `(trip_id, stop_sequence)` comes from the feed, so Spring Data treats every entity as possibly existing and calls `merge`, which runs a `SELECT` before each `INSERT`; and with no `hibernate.jdbc.batch_size` set, every `INSERT` is sent on its own.

**Tuned JPA (confirmed on the same 100,000-row sample):** two changes removed both causes. Making the entity implement Spring Data's `Persistable` with `isNew()` returning `true` makes `saveAll` call `persist`, so no `SELECT` is run (safe here because the table is always truncated first; saving a row that already exists would now fail with a duplicate key instead of updating). Setting `hibernate.jdbc.batch_size: 1000` (with `order_inserts`) makes Hibernate group the `INSERT`s. Result: **100 statements instead of 200,000**, and 5.2 s instead of 117–131 s. Measured on the full table, tuned JPA took **70.6 s**: about twice `batchUpdate` (~33 s) and 2.5–2.8 times `COPY` (~25–28 s). The extra time likely comes from creating and tracking an entity object per row (to confirm).

**Lessons from the JPA runs:**
- **An estimate from a sample can be far off.** The 100,000-row sample predicted ~150 s for tuned JPA; the real full run took 70.6 s. The sample's time included skimming the rest of the file and the JVM warming up, which don't grow with the row count. The plain-JPA "~1 hour" figure is also only an estimate from a sample and is probably too high as well.
- **The JPA runs used a different JVM setting (to confirm whether it matters).** IntelliJ starts Spring Boot run configurations with `-XX:TieredStopAtLevel=1` (its "launch optimization"), which turns off the JVM's optimizing compiler to make startup faster. The `batchUpdate` and `COPY` runs used a plain `main` without that flag. A fairer comparison would rerun the JPA benchmark with launch optimization switched off in the run configuration. **Partly checked:** the whole JDBC/`COPY` import run through the Spring app with this flag took 44.5 s, inside the plain `main`'s 38–45 s range, so the flag made no visible difference to the JDBC load (one run). Its effect on the JPA timing is still not measured.

**Confirmed:** the three stored points of `shp-11-54` read back exactly as in the file (`0.0`, `0.01`, `20.1` for `shape_dist_traveled`), and rows with an empty distance load successfully (passed as `null`, so stored as `NULL`).

**Loader moved into the Spring app (confirmed, one run).** The load now lives in the `GtfsScheduleImporter` bean (`importFrom(Path directory)`), which gets its `JdbcTemplate` and transaction manager from Spring instead of building its own. Run once through a temporary runner under the `import-check` profile: `Committed`, all ten counts match, and trip `10000010`'s first and last `stop_times` rows read back exactly as before (sequence 1, stop `10047`, 82080 s, `drop_off_type = 1`, distance `0.0`; sequence 55, stop `10160`, 84900 s, `pickup_type = 1`, distance `15237.1`). Flyway's startup log shows the datasource URL with `reWriteBatchedInserts=true`, and `shapes` took 7.7 s, the same as earlier runs with that flag.

**Import logbook (`feed_versions`) confirmed (four runs, Nov 28).** Every call to `GtfsScheduleImporter.importFrom(directory, sourceUrl, zipSha256)` now writes one `feed_versions` row: `LOADING` is inserted and committed first (outside the load transaction), the load and the switch to `ACTIVE` commit together in one transaction, and a failure marks the row `FAILED` with the most specific cause and rethrows. Results:

- Three good loads (ids 1–3): each new row became `ACTIVE` and the previous `ACTIVE` row became `SUPERSEDED`, so there was always exactly one `ACTIVE` row. `import_finished_at` was about 51 s after `import_started_at`, as expected with `clock_timestamp()` (with `now()` it would have equalled the transaction's start).
- A load from a missing folder (id 4): `TRUNCATE` ran (logged 10 ms), then `agency.txt` failed to open. The runner printed `Rolled back: Error opening agency.txt`; all ten tables still had their full counts and trip `10000010` read back unchanged, so the `TRUNCATE` was rolled back too. **This is the first rollback test through the importer itself.** Row 4 was `FAILED` with `error_message = java.nio.file.NoSuchFileException: data\gtfs\does-not-exist\agency.txt` (the last `Caused by`, not the outer wrapper), and row 3 stayed `ACTIVE`.
- `source_url` and `zip_sha256` hold placeholders for now (the folder's `file:` URI and `local-folder`); real values come with the download step.

**Feed version info saved (confirmed, one run, Nov 28).** `importFrom` now reads `feed_info.txt` right after inserting the `LOADING` row and saves its `feed_version`, `feed_start_date` and `feed_end_date` into `feed_versions.publisher_version`, `feed_start_date` and `feed_end_date` (in autocommit, so a failed load still shows which version failed). Row 5 read back as `ACTIVE`, `S1000528`, 2026-11-20 to 2026-12-20; rows 1–4 (imported before the change) have `NULL` there. `feed_info.txt` is optional in GTFS, so a missing file leaves the three columns `NULL` instead of failing; a file with other than exactly one data row fails the import (the missing-file path is not tested yet; to cover in the tests).

**Automatic download, skip if unchanged (confirmed, two runs, Nov 28).** `GtfsScheduleUpdater.updateIfChanged()` downloads `ghostbus.gtfs.schedule-url` (`https://oct-gtfs-emasagcnfmcgeham.z01.azurefd.net/public-access/GTFSExport.zip`) with Java's `HttpClient` to a temporary file, computing SHA-256 on the way (`DigestInputStream`), compares it with the `ACTIVE` row's `zip_sha256`, and imports only if they differ. The importer reads the files straight from the zip (`FileSystems.newFileSystem(zipFile)`, root `/` passed as the "folder"), so nothing is unzipped to disk and the importer didn't change. The temporary zip is deleted when `DownloadedFeed` is closed.

- Run 1: download 4,364 ms, SHA-256 `d22f8c7e…711190`. Row 5 still held the placeholder hash, so it imported: row 6 `ACTIVE`, `S1000530`, real `source_url` and hash; row 5 → `SUPERSEDED`. Import 56,368 ms (`shapes` 6.7 s, `trips` 1.6 s, `stop_times` 43.5 s for 4,416,101 rows); 60.8 s including the download.
- Run 2: download 5,364 ms, same hash → `Schedule unchanged ..., import skipped`; no new row, tables untouched, 5.4 s in total.
- A failed download is not recorded in `feed_versions` (no row is created before the import starts); it is only logged. To decide later whether that's enough.
- Each check still downloads the full ~50 MB zip just to compare hashes.

**Runs on a timer (confirmed, Nov 28).** `GtfsScheduleJob.checkForNewSchedule()` is `@Scheduled` with `initialDelayString = ${ghostbus.gtfs.update-initial-delay}` (`PT10S`) and `fixedDelayString = ${ghostbus.gtfs.update-interval}` (`PT6H`; chosen over weekly because OC Transpo republished at least four times in November). Fixed delay means runs never overlap, so any `LOADING` row found at the start of a run was left by an app that stopped mid-import; it is marked `FAILED` ("Interrupted: the app stopped during the import"). Checks run on Spring's `scheduling-1` thread, not `main`. The job exists only when `ghostbus.gtfs.update-enabled=true` (`false` in the benchmark profile and in tests).

- Run A: a fake `LOADING` row inserted with `psql` → 10 s after startup, `WARN Marked 1 interrupted import(s) as FAILED`, then download (9.8 s), unchanged → skipped.
- Run B: schedule URL `https://example.invalid/...` and a 1-minute interval → `ERROR Schedule update failed` at 20:38:11 and 20:39:11 (root cause `UnresolvedAddressException`); the app kept running.
- Assumes a single app instance. Two instances would each run the job (to revisit at deployment).

**Automated tests (confirmed, Nov 28): 32 pass in ~16 s with `mvnw test`.** `GtfsTimeTest` (19 runs), `GtfsCsvReaderTest` (8: header names, BOM, UTF-8 accents, quoted commas, blank/missing → `null`, "required" error text with file/line/column, typed values, boolean rejection), `GtfsScheduleImporterTest` (4, Testcontainers + a 9-file fake feed in `src/test/resources/gtfs/tiny/`: all ten counts and `ACTIVE`/`TEST-1`; `25:30:00` → 91800; second import supersedes the first; a broken copy fails on `trips_route_id_fkey` and the previous schedule stays), `contextLoads` (1). The test database now uses `postgis/postgis:17-3.7` (PostgreSQL 17.12), the same image as `compose.yaml`; with `postgres:latest` it had been PostgreSQL 19.0, newer than Flyway has verified. The temporary `main` methods and `ScheduleImportCheck` were deleted. Running Maven from the terminal needs `JAVA_HOME` set (IntelliJ's JDK: `C:\Users\Hiroto\.jdks\temurin-25.0.5.1`). Possible later improvement (not needed now): ask the server whether the file changed (HTTP `ETag` / `If-None-Match`) before downloading.

**Packages reorganised (confirmed, Nov 30).** The `gtfs` package is now split by job: `gtfs` keeps the file reading (`GtfsCsvReader`, `GtfsRow`, `GtfsTime`), `gtfs.model` the records, `gtfs.importer` everything that gets the schedule into the database (`GtfsFeedDownloader`, `DownloadedFeed`, `GtfsScheduleUpdater`, `GtfsScheduleImporter`, `GtfsScheduleWriter`, `FeedVersionRepository`, `GtfsScheduleJob`), and `gtfs.calendar` the calendar logic. Moved with IntelliJ's Move refactoring; `GtfsScheduleImporterTest` moved to `gtfs.importer` too. All tests still pass, and the importer's log lines now come from `c.h.g.g.importer.GtfsScheduleImporter`.

**Which services run on a date (confirmed, Nov 30): 37 tests pass in ~17 s with `.\mvnw test`.** `ServiceCalendar` (package `gtfs.calendar`, plain Java, no Spring) takes the `calendar` and `calendar_dates` rows once. It keeps a copy of the calendar rows and groups the exceptions by date (`Collectors.groupingBy`), so `activeServiceIds(date)` loops over the 23 weekly rows and then only that date's exceptions (`getOrDefault(date, List.of())`). The weekly check lives on the record: `GtfsCalendar.coversDate(date)` (date in `[startDate, endDate]` and its weekday ticked; ignores exceptions). The weekday is read with a switch over `DayOfWeek` with no `default`, so the compiler checks all seven days are covered. Exceptions are applied after the weekly matches (`ADDED = 1` adds, `REMOVED = 2` removes, anything else throws); a `Set` makes a redundant ADDED row harmless. `ServiceCalendarTest` has 5 tests on the real slice of `S1000530` described above. Bugs the tests or review caught on the way: the date range was checked with `&&` (a date can't be before the start *and* after the end, so the range was ignored), and the two exception types were swapped at first.

**GTFS seconds → real moments (confirmed, Dec 1): 48 tests pass in ~16 s with `.\mvnw test`.** Record `ServiceDay(LocalDate date, ZoneId zone)` in `gtfs.calendar`. `start()` = noon on `date` in `zone` (`date.atTime(LocalTime.NOON).atZone(zone).toInstant()`) minus exactly 12 hours (`Duration.ofHours(12)`, applied to the `Instant`, so it counts real hours, not clock hours). `at(seconds)` = `start()` plus the seconds; negative seconds throw `IllegalArgumentException`. Results are `Instant`s, matching the `TIMESTAMPTZ` columns in `trip_statuses`. The zone is passed in (the feed says `Canada/Eastern` = `America/Toronto`), not hard-coded. `ServiceDayTest`: one parameterized test with 10 lines plus `rejectsNegativeSeconds` (11 runs):

| Service date | GTFS seconds | Real moment | What it checks |
| --- | --- | --- | --- |
| 2026-11-29 | 0 / 28800 | 00:00 / 08:00 EST | Normal day: start point is midnight |
| 2026-11-29 | 83820 / 86400 / 88800 / 90180 | Nov 29 23:17, Nov 30 00:00 / 00:40 / 01:03 EST | Real trips `11510010`, `18477010`, the 24:40:00 example, `34669010` |
| 2026-11-01 (fall back) | 0 / 28800 | 01:00 EDT / 08:00 EST | Start point is 1:00 a.m.; counting from midnight would give 07:00 |
| 2027-03-14 (spring forward) | 0 / 28800 | Mar 13 23:00 EST / 08:00 EDT | Start point is 11:00 p.m. the day before; counting from midnight would give 09:00 |

Expected values were cross-checked with Python's `zoneinfo` before writing the tests. Expected moments are written with an explicit UTC offset (`-05:00` / `-04:00`) because on the fall-back day 1:00 a.m. happens twice.

**Planned trips query (confirmed in the database console, Dec 1).** One query turns a set of service IDs into one row per trip with everything `trip_statuses` copies:

```sql
SELECT t.trip_id, t.route_id, r.route_short_name, t.trip_headsign, t.direction_id,
       MIN(st.departure_time_seconds) AS first_departure,
       MAX(st.arrival_time_seconds)   AS last_arrival,
       MAX(st.stop_sequence)          AS last_stop_sequence
FROM trips t
       JOIN routes r      ON r.route_id = t.route_id
       JOIN stop_times st ON st.trip_id = t.trip_id
WHERE t.service_id IN (...)
GROUP BY t.trip_id, t.route_id, r.route_short_name, t.trip_headsign, t.direction_id;
```

- **Trips per service (`S1000530`):** every numbered weekday service has the same size (`1`, `2`, `3`, `4`, `8`, `10`, `11`, `14`, `15`, `16`: 7,436 trips each; `7`, `12`: 7,444), Saturday `9`, `13`: 4,715 each, Sunday `5`, `6`: 4,063 each. The named O-Train services have 209–493 each. Totals: 106,804 numbered + 3,796 named = 110,600, the `trips` count. So each numbered service is a full copy of a day's bus timetable, one per week, and only the calendar rules keep the planner from expecting the same bus several times.
- **Sun Nov 29 (services `6`, `SEPT26-TRILSUN-Sunday-02`, `SEPT26-CFDSU-Sunday-03`): 4,515 trips**, exactly 4,063 + 243 + 209, so every trip has `stop_times` rows. The first bus of that service day is route 75 at 11400 s (3:10 a.m.).
- **Example trips read back exactly:** `11510010` 83820 → 88920, last stop 75; `18477010` 86400 → 89100, last stop 54; `34669010` 86460 → 90180, last stop 36.
- **`MIN`/`MAX` are safe for this feed:** across all 110,600 trips, the first stop's departure is always the earliest departure and the last stop's arrival always the latest arrival (0 and 0 exceptions). So the simple `GROUP BY` gives the real start and end times.
- **O-Train times aren't whole minutes** (e.g. Line 2 trip `107018428` starts at 27155 s = 7:32:35 a.m.); bus times are. `ServiceDay.at()` adds seconds, so this needs nothing special.
- **Timing (`EXPLAIN ANALYZE`, one run each):** counting the 4,515 trips took **70 ms**: PostgreSQL found the trips with `idx_trips_service_id`, then looked up each trip's stops through the `stop_times` primary key (about 38 rows per trip, index only). The full eight-column query took **176 ms** with a different plan: it read all 4.4 million `stop_times` rows in parallel (3 workers) and hash-joined them with the 4,515 trips. Because it needs the time columns, which aren't in the index, PostgreSQL judged one sequential pass cheaper than 4,515 index lookups plus table reads. Its sort spilled ~3 MB per worker to disk (`external merge`, default `work_mem`), and JIT compilation took 31 ms of the total. At ~0.2 s for a job that runs a couple of times a day, no new index or tuning is needed.
- **In Java (confirmed, Dec 1): 52 tests pass in ~12 s.** New package `planner` (outside `gtfs`, because the columns are chosen for `trip_statuses`). Record `PlannedTrip(tripId, routeId, routeShortName, tripHeadsign, Integer directionId, int firstDepartureSeconds, int lastArrivalSeconds, int lastStopSequence)`. `PlannedTripRepository.findByServiceIds(Set<String>)` runs the query above with `IN (:serviceIds)` through Spring's `NamedParameterJdbcTemplate` (it expands the set into one `?` per ID), maps each row with a `RowMapper` (`rs.getObject("direction_id", Integer.class)` keeps an empty direction `null`; `rs.getInt` would give 0), and returns `List.of()` without querying for an empty set (`IN ()` is invalid SQL). Ordered by first departure, then trip ID. `PlannedTripRepositoryTest` (4, Testcontainers, tiny feed): `WK` → `T1` 28800 → 29400, last stop 3; `HOL` → `T2` 89400 → 91800 (25:30:00 kept as seconds); both → `T1` then `T2`; no services → empty list.

**Daily planner (confirmed, Dec 1): 62 tests pass in ~11 s.** The pieces, all tested on their own, are chained by `planner.DailyPlanner.planDay(LocalDate)` (`@Service`):

1. `FeedVersionRepository.findActiveId()`: the `ACTIVE` schedule's ID. No active schedule → log a warning, plan nothing, return 0. (Replaced on Dec 3 by `findActive()`, which also returns the switch-over moment; see "Mid-day schedule change" below.)
2. `ServiceCalendarRepository.load()` (package `gtfs.calendar`): reads `calendar` and `calendar_dates` back into a `ServiceCalendar`; `activeServiceIds(date)` gives the services running that day.
3. `PlannedTripRepository.findByServiceIds(services)`: their trips with first departure, last arrival and last stop.
4. `TripStatusRepository.insertScheduled(new ServiceDay(date, zone), activeId, trips)`: one `SCHEDULED` row per trip in one `batchUpdate`, with real start and end times. `ON CONFLICT (service_date, trip_id) DO NOTHING` makes it safe to run again: no copies, and a status the app has already changed (e.g. `TRACKED`) is never reset. Times are sent as `OffsetDateTime` at UTC; sending `Instant.toString()` (text) into a `TIMESTAMPTZ` column is rejected by the driver.
5. Returns the number of trips planned and logs `Planned N trips on M services for <date>`.

- The time zone is a setting, `ghostbus.time-zone: America/Toronto` (OC Transpo has one agency in one zone; `agency.txt` says `Canada/Eastern`, the same zone). With several agencies it would come from `agency.agency_timezone` instead.
- Tests on the tiny feed: `ServiceCalendarRepositoryTest` (3: Tue Dec 1 → `WK`; Fri Dec 25 removed → none; Sat Dec 26 → `HOL` only from `calendar_dates`), `TripStatusRepositoryTest` (3: rows saved with `T2` starting Wed Dec 2 00:50 EST; a second run adds no copies; a `TRACKED` status survives a second run), `DailyPlannerTest` (4: Dec 1 → `T1`; Dec 25 → nothing; Dec 26 → `T2`; no active schedule → 0).
- A missing or mis-indented `ghostbus.time-zone` stops the whole Spring app from starting, so every database test errors with "ApplicationContext failure threshold exceeded"; the real cause is the last `Caused by` of the first failure.
- **Runs by itself (confirmed on the real schedule, Dec 1).** `planner.DailyPlannerJob` (`@Component`, `@ConditionalOnProperty(ghostbus.planner.enabled=true)`, `@Scheduled` with `initialDelayString = ${ghostbus.planner.initial-delay}` = `PT30S` and `fixedDelayString = ${ghostbus.planner.interval}` = `PT15M`) plans **yesterday and today** (`LocalDate.now(zone)`, so Ottawa's date), catching and logging any `RuntimeException`. Yesterday is included because its trips past 24:00:00 are still running after midnight. Running every 15 minutes instead of once at midnight covers app restarts, the start of a new day and a schedule that has just finished loading with one rule, and costs under a second per run because `ON CONFLICT DO NOTHING` makes repeats harmless. Tests and the JPA benchmark set `ghostbus.planner.enabled=false`.
- **Results on `S1000530`, run on Tue Dec 1:** Mon Nov 30 and Tue Dec 1 each got **8,213 trips** on 3 services, exactly as predicted from the calendar (one bus copy 7,436 + Lines 2/4 `TRILLTP` 368 + Line 1 replacement `CFDMTh-03` 409). First service-day start 08:02 UTC = 3:02 a.m. EST; last arrival 08:59 UTC the next day = 3:59 a.m. the following morning (trips past 24:00 stay on their own service day). `planDay` timings: first start 795 ms (Nov 30, cold) and 275 ms (Dec 1); after a restart, with the rows already there, 292 ms and 217 ms. The restart left both counts at 8,213: no copies.
- The planner ran 30 s after startup, after the schedule job's check: both `@Scheduled` jobs share Spring's single default scheduler thread (`scheduling-1`), so a planning run waits for a running import to finish.
- A typo found only by starting the real app: `update-interval: PT6Ho` → `'PT6Ho' is not a valid ISO-8601 duration`, and the app refused to start. The tests didn't catch it because they switch the schedule job off, so that setting is never read there.
- **Handled since Dec 3:** a new schedule with different trip IDs imported during a day. See "Mid-day schedule change" below.

**Milestone 4 complete (Dec 1, 62 tests).** Its "done when" asked for unit tests on a normal weekday (`ServiceCalendarTest`, `DailyPlannerTest`), a holiday exception (Nov 29 removed services, Dec 25 in the tiny feed), a trip after midnight (`ServiceDayTest`, `PlannedTripRepositoryTest`) and a daylight-saving change date (`ServiceDayTest`, both directions): all covered.

**Trip status rules (confirmed, Dec 2): 87 tests pass in ~10 s.** The rules, diagram and 18 worked examples are in `docs/STATE_ENGINE.md`. New package `engine` (ghost-bus side, outside `gtfs`):

- `TripStatus` enum: the 8 statuses, spelled exactly like the `trip_statuses.status` `CHECK` in V2 (`CANCELLED` with two Ls; the feed's value is `CANCELED`).
- `TripFacts` record: what the rules know about one trip (current status, scheduled start/end, last stop sequence, last sighting time and stop, cancelled flag). Its compact constructor rejects missing start/end/status and an end before the start. `seen()` = last sighting is not `null`.
- `FeedHealth(Instant healthySince)`: `null` means the feed is broken now. `isHealthySince(moment)` = `healthySince != null && !healthySince.isAfter(moment)` ("working since this moment or earlier"); the exact tie counts as healthy.
- `TripStatusLimits`: grace period 10 min, quiet time 15 min, near-end stops 2, read from `ghostbus.engine.*` in `application.yaml` (`@ConfigurationProperties`, `@ConfigurationPropertiesScan` on the application class). A missing duration fails at startup.
- `TripStatusRules.decide(trip, feed, now)` (`@Component`, but no database and no clock: `now` is passed in): final states (`CANCELLED`, `COMPLETED`) never change → feed says `CANCELED` → `CANCELLED` → never seen: `SCHEDULED` / `DUE` / `MISSING`, and `GHOST` only if the feed was healthy since the scheduled start → seen: `TRACKED` until 15 min of silence, then `COMPLETED` if the last stop seen was within 2 of the end (or unknown), `VANISHED` only if the feed was healthy since the last sighting, otherwise still `TRACKED`.
- The status is worked out fresh on every run, so a trip can go `SCHEDULED` → `GHOST` in one step if the app was off.
- Tests: `TripStatusRulesTest` (18, one per worked example, each marked `// example N`), `FeedHealthTest` (4), `TripFactsTest` (1), `TripStatusLimitsTest` (1), `TripStatusConfigTest` (1, Spring: the values really come from `application.yaml`).
- A nested `ghostbus:` inside `ghostbus:` in the YAML made the key `ghostbus.ghostbus.engine.grace-period`; the app refused to start with `NullPointerException: gracePeriod` from the record's null check, found as the last `Caused by` in `target\surefire-reports\…TripStatusConfigTest.txt`.
- **Not built yet:** the job that runs `decide` every 30 s. It needs the realtime observations and `feed_polls` (Milestone 5).

**Mid-day schedule change (confirmed, Dec 3): 110 tests pass in ~12 s.** The rule, the reason for each part and 12 worked examples (R1–R12) are in `docs/STATE_ENGINE.md` → "Mid-day schedule change". Why it's needed: OC Transpo republishes often and trip IDs change (`10000010` is gone from `S1000530`), while the planner's `ON CONFLICT DO NOTHING` never removes a row, so old IDs the feed no longer uses would become fake `GHOST`s.

- **Switch-over moment** = the active version's `feed_versions.import_finished_at`, already set by `markActive` with `clock_timestamp()`, so no migration was needed. Read with `FeedVersionRepository.findActive()` → `Optional<ActiveFeedVersion>` (record `ActiveFeedVersion(long id, Instant activatedAt)` in `gtfs.importer`); `findActiveId()` was deleted. The PostgreSQL driver can't hand back an `Instant`, so the mapper reads `rs.getObject("import_finished_at", OffsetDateTime.class).toInstant()`.
- `TripStatusRepository.hasRowsFromOtherVersions(date, activeId)`: `SELECT EXISTS (… WHERE service_date = ? AND feed_version_id <> ?)`.
- `TripStatusRepository.removeUnseenFromOtherVersions(date, activeId, switchOver)`: deletes that date's rows from another version that start at or after the switch-over and have no feed evidence (`SCHEDULED`, `DUE`, `MISSING`, `GHOST`); returns the count. The `Instant` is sent as `OffsetDateTime` at UTC, like `insertScheduled`.
- `DailyPlanner.planDay` (now `@Transactional`): no rows from another version → plan every trip as before. Otherwise, if the new schedule has no trips that day → keep the old plan (return 0); else keep only new trips that don't start before the switch-over, remove the old guesses, insert. The remove and insert commit together. `@Transactional` works here because the job and the tests call `planDay` from another bean, through Spring's proxy.
- Kept on purpose: old rows that started before the switch-over (judged while their IDs were live) and rows with feed evidence (`TRACKED`, `VANISHED`, `COMPLETED`, `CANCELLED`). A trip ID in both schedules that was never seen is replaced, so it gets the new times.
- Safe to repeat: the next run finds nothing to remove, and its inserts hit existing rows.
- Tests: `FeedVersionRepositoryTest` (3: none active → empty; one import → its id and `import_finished_at`; two imports → the newer), `TripStatusRepositoryTest` (+14 runs: examples R1–R6, two parameterized tests over 4 statuses each, plus "only this date" and the `EXISTS` check), `DailyPlannerTest` (+6: examples R7–R12; the switch-over time is set directly in `feed_versions`, so the tests don't depend on when they run).
- Mistakes on the way: `rs.getObject("activatedAt", …)` used the record's field name instead of the column name → `PSQLException: The column name activatedAt was not found in this ResultSet` (Spring's outer message said "bad SQL grammar", but the SQL was fine); a first version of the two repository methods threw away the results of `queryForObject`/`update` and returned constants, and passed a plain `Instant`, which the driver can't send.
- **To confirm with the API key:** does the live feed switch to the new trip IDs as soon as OC Transpo publishes? The rule assumes yes.

## Interview Q&A: the schedule loader

Short answers to questions an interviewer might ask about the loader. All numbers are from the measurements above.

**Why didn't you use JPA to load `stop_times`?**
Plain `saveAll` took about two minutes for just 100,000 of the 2.9 million rows. Hibernate's statistics showed 200,000 statements for 100,000 inserts. Because the IDs come from the feed, Spring Data couldn't tell new rows from existing ones, so it ran a `SELECT` before every `INSERT`, and each `INSERT` was sent on its own. Implementing `Persistable` with `isNew()` returning `true` and turning on Hibernate batching cut that to one statement per 1,000 rows, and the full table loaded in 70.6 s. That was still about twice `batchUpdate` and 2.5 times `COPY`, so JPA isn't worth it for bulk loads. It's fine for normal reads and small writes.

**Why is `COPY` faster than batch inserts, and why only by about a fifth?**
`COPY` streams rows as plain CSV into one bulk-load command, so PostgreSQL skips processing individual `INSERT` statements. It took ~25–28 s against ~33 s. The gap is small because both methods share the same fixed costs: reading and parsing the file (~2.2 s) and two foreign-key checks on every row (trip and stop), which `COPY` also does.

**Why does the whole import run in one transaction?**
Two reasons, both seen in practice. Without a transaction, a failure partway through the `stops` load left 2,028 of 5,842 stops in the table: a half-loaded schedule. And `stops.parent_station` is a deferred foreign key, checked only at commit, which only helps if everything commits together, because some platforms are listed before their station. A forced failure after loading rolled back every delete and insert, so the previous schedule stayed in place.

**Why `TRUNCATE` instead of `DELETE` to clear the old schedule?**
With all tables full, the `DELETE`s took 247 s, and 243 s of that was `DELETE FROM stops` alone. Each deleted stop made PostgreSQL scan the 2.9 million `stop_times` rows for references, because there's no index on `stop_times.stop_id`. One `TRUNCATE` of all ten tables took 0.02 s. In PostgreSQL it can still be rolled back. The catch: all tables that reference each other must be in the same statement, and it locks the tables until the import commits.

**Why not just add an index on `stop_times.stop_id`?**
It would fix the slow `DELETE`, but every import would then have to maintain an index on 2.9 million rows, and no query in the app needs it yet. `TRUNCATE` fixes the problem without that cost.

**Why batch inserts, and what does `reWriteBatchedInserts` do?**
One `INSERT` per row means one round trip to the database per row. At ~0.59 ms per row, the 874,720 shape points would have taken about 8.6 minutes (estimate). `batchUpdate` with 1,000 rows per batch took 14.4 s. With `reWriteBatchedInserts=true`, the PostgreSQL driver rewrites each batch into multi-row `INSERT`s, which brought it down to 9.4 s.

**Why read `shapes.txt` twice?**
`shapes` has a non-deferred foreign key to `shape_definitions`, so all 704 shape IDs must exist before any point is inserted. Keeping 874,720 points in memory just to wait would be wasteful. The first pass keeps only the IDs in a set; the second pass streams the points in batches. Reading the file takes about half a second, so the second pass is cheap.

**Why use `COPY` if it's only about a fifth faster?**
It was the fastest in every run (~25–31 s against ~33–40 s), and the code is about 30 lines. The trade-offs are small for this project: it ties the loader to PostgreSQL, which the app already depends on, and each 10,000-row chunk is built as CSV text in memory first. The small tables stay on plain inserts, where `COPY` wouldn't make a visible difference.

**Why keep the JPA code if it isn't used?**
It's the evidence behind the decision. It lives in its own `benchmark` package and runs only with the `jpa-benchmark` Spring profile, so the normal app never runs it, but the comparison can be repeated (for example, with IntelliJ's launch optimization turned off).

**What would you do differently?**
Measure the full table instead of extrapolating from a sample: the 100,000-row sample predicted ~150 s for tuned JPA, but the real run took 70.6 s. And run every method with the same JVM settings: the JPA runs used IntelliJ's launch optimization (`-XX:TieredStopAtLevel=1`) and the JDBC runs didn't.

**How did you move the loader from a `main` method into the Spring app without changing its behaviour?**
The body of the `main`'s transaction moved into one method, `GtfsScheduleImporter.importFrom(Path directory)`. Instead of building its own connection and transaction objects, the class asks for `JdbcTemplate` and the transaction manager in its constructor and Spring passes in the ones it already configured. The folder became a parameter, so the same code will later read a downloaded feed. No SQL changed. To check, I ran it once inside the app: same ten counts, the same sample trip read back, and 44.5 s, in the same range as the `main` (38–45 s).

**Why does the importer use `TransactionTemplate` instead of `@Transactional`?**
`@Transactional` works through a proxy that Spring wraps around the bean, and a call from one method to another inside the same class skips that proxy, so its transaction settings are silently ignored. The import flow needs two separate transactions in the same class (one to record that an import started, one for the load itself), so `TransactionTemplate` makes each transaction's start and end explicit in the code.

**Why doesn't the importer catch its own exceptions?**
If it caught and printed them, the caller would think the import succeeded. Letting the exception go up means the transaction rolls back and the caller decides what to do: today the check runner prints "Rolled back", and later the import flow will mark that feed version as failed.

**How does the app know which schedule is loaded, and what happens when an update fails?**
Every import writes a row in `feed_versions`: `LOADING` when it starts, then `ACTIVE` or `FAILED`; a newer `ACTIVE` import turns the old one into `SUPERSEDED`. A unique partial index allows only one `ACTIVE` row. I tested a failure by importing from a folder that doesn't exist: the tables had already been truncated, but everything rolled back, the old schedule stayed `ACTIVE` with all its rows, and the failed row stored the real cause (`NoSuchFileException ... agency.txt`).

**Why is the `LOADING` row saved outside the load transaction, but `ACTIVE` inside it?**
If `LOADING` were inside, a failed load would roll it back too and leave no record that anything was tried. `ACTIVE` goes inside so that the new schedule and the "this one is active" mark are saved together: there's never a moment where the tables hold one schedule and `feed_versions` points at another.

**Why `clock_timestamp()` and not `now()` for the finish time?**
In PostgreSQL, `now()` is the time the current transaction started. The `ACTIVE` update runs at the end of a ~50-second transaction, so `now()` would record the start time as the finish time. `clock_timestamp()` is the actual time of the statement.

**How does the app avoid reloading a schedule that hasn't changed?**
It computes a SHA-256 fingerprint of the downloaded zip while saving it, and compares it with the fingerprint stored on the `ACTIVE` `feed_versions` row. Same fingerprint means the same bytes, so the ~1-minute reload is skipped: a second run took 5.4 s, almost all of it the download. The hash is computed in the same pass as the download (`DigestInputStream`), so the 50 MB file is read once.

**Why read the GTFS files straight out of the zip?**
Java can open a zip as a file system (`FileSystems.newFileSystem`), so the importer, which takes a folder `Path`, works unchanged on the zip's root. Nothing is unzipped to disk (the unzipped feed is about 180 MB), and there's no extracted folder to clean up.

**How does the schedule stay up to date, and what if a check fails?**
A Spring `@Scheduled` job checks 10 seconds after startup and then every 6 hours, with a fixed delay so checks never overlap. A failed check (no internet, a bad URL) is caught and logged, and the next check tries again; I tested this with a fake address and the app kept running. If the app is stopped in the middle of an import, the next check marks that `LOADING` row as `FAILED`.

**How did you test the loader?**
Unit tests for the CSV reader and time parsing run in milliseconds with in-memory text. The importer is tested against a real PostgreSQL (the same PostGIS image as production) started by Testcontainers, with a nine-file fake feed I wrote so every expected value is known: a platform listed before its station, a service that exists only in `calendar_dates.txt`, a time past midnight. One test imports a broken copy and checks that the previous schedule survives and the failure is recorded.

## Interview Q&A: the daily planner

**How does the app decide which trips should run on a given day?**
First it works out which `service_id`s run that day, then takes the trips with those services. A service runs if its weekly pattern in `calendar.txt` covers the date and the date isn't removed in `calendar_dates.txt`, or if the date is added for it. OC Transpo relies heavily on the exceptions: in the current schedule, Sunday service `5` is removed on Nov 29 and service `6` runs instead, and Line 1's replacement services exist only as added dates. Reading `calendar.txt` alone would expect trips that were never planned and report them as ghosts.

**Why is the calendar rule plain Java instead of a SQL query?**
It's a small, pure function of about 90 rows, so plain Java makes it fast to unit-test with exact inputs (five tests run in a few milliseconds, no database) and reusable by a trip planner that works on the same data. The heavy part, finding each trip's times among 4.4 million `stop_times` rows, stays in SQL.

**How did you choose the test cases?**
From the real feed: I queried the active schedule and picked dates that each hit one rule, such as a Sunday with a removed service and an added-only one, a Monday with a redundant added row, the last day of a range, the day before every range starts, and a date the feed claims to cover but where nothing runs. A wrong `&&` in the date-range check made the "day before" test fail with the services that shouldn't have run, which pointed straight at the bug.

**How do you turn a GTFS time like `25:30:00` into a real timestamp, and what about daylight saving time?**
GTFS times count from "noon minus 12 hours" on the service date, in the agency's time zone. So I take noon on that date in `America/Toronto`, convert it to an exact `Instant`, subtract 12 real hours, and add the seconds. On normal days that start point is midnight. On the fall-back day it's 1:00 a.m. and on the spring-forward day it's 11:00 p.m. the evening before; counting from midnight instead would put every trip after 2 a.m. an hour off (8:00 would come out as 7:00 or 9:00). The tests cover both clock-change days with explicit UTC offsets.

**How fast is building a day's trip list, and did you add an index for it?**
One query joins `trips`, `routes` and `stop_times` and groups by trip to get each trip's first departure, last arrival and last stop. For a Sunday (4,515 trips) it takes about 0.18 s on 4.4 million `stop_times` rows. `EXPLAIN ANALYZE` showed PostgreSQL using the `trips (service_id)` index planned in the schema, then either looking up each trip's stops by the primary key or, when it needs the time columns, one parallel pass over `stop_times`. It runs a couple of times a day, so I measured it and left it alone instead of adding an index every import would have to maintain.

**What happens if the planner runs twice for the same day?**
Nothing changes. `trip_statuses` has the key `(service_date, trip_id)`, and the insert uses `ON CONFLICT DO NOTHING`, so a trip already planned is skipped. I chose "do nothing" over "update" on purpose: by the second run the state engine may already have marked a trip `TRACKED` or `GHOST`, and an update would reset it to `SCHEDULED`. A test sets a row to `TRACKED`, runs the insert again, and checks it's still `TRACKED`.

**How is the planner structured, and why not one big SQL statement?**
It chains four small pieces: find the active schedule, load the calendar and pick that day's services, list their trips with one query, and save them with one batch insert. Each piece has its own tests, and the calendar rules and daylight-saving maths stay in plain Java that a trip planner can reuse. One `INSERT … SELECT` could do it all inside PostgreSQL and be faster, but it would duplicate those rules in SQL; for a job that runs a couple of times a day, the clearer version wins.

**Why does the planner run every 15 minutes instead of once at midnight?**
Because one simple rule then covers every case: the app just started, a new day began, or the first schedule finished loading a minute ago. Each run plans yesterday and today; yesterday because its trips past 24:00:00 are still on the road after midnight. Repeats are harmless (`ON CONFLICT DO NOTHING`) and cheap: on the real schedule a weekday of 8,213 trips plans in 0.2–0.3 s once warm. A cron job at midnight would need extra code for restarts and for an empty database.

**What happens to today's trips when a new schedule is published in the middle of the day?**
Trip IDs change between versions (a trip I traced disappeared from the next schedule), and the planner never touches rows it already saved, so the old IDs would stay and later look like ghosts. The moment the new schedule became active is the switch-over: trips that started before it keep their old rows, because they were judged while those IDs were live; old rows starting after it are removed if the feed never reported them, and the new schedule's trips from that moment on are added. A sighting is never deleted. The remove and insert run in one transaction, and repeating the run every 15 minutes changes nothing.

**Why not delete all of today's rows and plan the day again?**
That would throw away statuses already worked out from the feed (tracked, completed, cancelled), and it would add new trips that started before the new schedule existed. The feed couldn't have shown those IDs yet, so they'd turn into fake ghosts.

## Interview Q&A: the realtime feeds

**How did you learn what OC Transpo's live feed really contains?**
Before writing the poller, I downloaded each feed once with `curl` and decoded the snapshot. That answered questions the spec can't: every vehicle has a trip ID and service date, live trip IDs match the schedule (checked against the database: same route and start time to the second), cancellations come as `CANCELED` trip updates, and `current_stop_sequence` is never sent, which means my `COMPLETED`/`VANISHED` rule needs another source. The snapshot is saved as test data, so the tests decode a real response without the API key.

**Why generate the protobuf classes yourself instead of using the published library?**
A test on the real snapshot showed the published Java bindings (from around 2022) didn't know the `NEW` value OC Transpo uses for added trips; those trips came out as unknown. The protobuf runtime also warned that the old generated code has a known denial-of-service bug. I put the official `gtfs-realtime.proto` in the project and let a Maven plugin run `protoc` on every build, pinned to the same version as the runtime. The class names didn't change, so nothing else in the code had to.

**Why does the decoder return your own records instead of the protobuf objects?**
So only one class depends on protobuf. It converts to the types the database uses (a `LocalDate`, start time in seconds like the schedule, `Instant`s) and turns "not sent" into `null`, because protobuf otherwise returns `""` or `0` for missing fields. That paid off immediately: swapping the library for generated classes touched only the build file.

**How does the app know the live feed is down, and why does it matter?**
A trip is only called a ghost if the feed was working the whole time we waited for it, so the app needs "healthy since when?". From the poll log it takes each new feed and when it first arrived; a feed keeps things healthy until it's 3 minutes old, and a new one arriving in time continues the stretch. If nothing new arrives in time, or a feed is already old when it arrives, the stretch breaks, and the next one starts when the feed comes back. Both feeds must be healthy, because without the trip-updates feed cancellations are invisible. The 3 minutes come from measured gaps (29–87 s between rebuilds, up to ~51 s delay), and the logic is a pure function tested on those real timings.

**How do you avoid storing the same data twice?**
OC Transpo rebuilds the vehicle-positions feed about once a minute, but the poller asks every 30 seconds, so every second download is the same feed. Each poll is still recorded in `feed_polls`, but the vehicles are only saved when the feed's own timestamp is newer than the last saved one. In the first real run, 13 polls produced exactly 7 saved groups of vehicles. The rows and their poll record are written in one transaction, so the logbook never claims a poll succeeded when its rows weren't saved.

**What happens if the feed sends something odd?**
A malformed start date or time becomes `null` and the rest of the row is kept, so one odd value never loses a whole poll. That matches the database design: strict on the schedule, permissive on the live feed. Bytes that aren't a feed at all throw a clear exception, which the poller will catch and record as a failed poll.

## Interview Q&A: the trip status rules

**Why is the status logic separate from the database code?**
The rules are one method, `decide(trip, feed, now)`, that takes plain values and returns a status: no database, no network, and no system clock (the current time is a parameter). That makes every rule a one-line unit test that runs in milliseconds: 18 tests, one per worked example in the design doc. The code that reads observations and saves statuses can change (or be replaced) without touching the rules, and a bug report like "why is trip X a ghost?" can be replayed by feeding the same values back in.

**How do you avoid calling a trip a ghost when the live feed is down?**
Only two statuses blame OC Transpo: `GHOST` (never seen) and `VANISHED` (disappeared mid-route). Each needs the feed to have been healthy for the whole time we were waiting: since the scheduled start for `GHOST`, since the last sighting for `VANISHED`. The feed health is a single value, "healthy since when", so the check is one comparison. If the feed broke at any point in that window, the trip stays `MISSING` or `TRACKED`, which honestly means "we can't tell". Tests cover a feed that came back after the start, a feed that's down now, and an outage after the last sighting.

**Why are `CANCELLED` and `COMPLETED` final, but `GHOST` isn't?**
`GHOST` and `VANISHED` are conclusions from *not* seeing a bus, and a real sighting is better evidence, so a ghost that turns up late becomes `TRACKED` again. `CANCELLED` is an announcement, and cancelled trips drop out of the feed afterwards, so the status must not be recomputed from missing data. `COMPLETED` is final because a finished bus may sit at its last stop still reporting the trip. The order of checks enforces this: final states first, then cancellation, then the time-based rules. A test checks that a completed trip later marked cancelled stays `COMPLETED`.

**Why is a cancelled trip not a ghost?**
A ghost bus is one riders were never told about. If the trip-updates feed marks a trip `CANCELED`, the agency announced it, so it's counted separately as `CANCELLED`. The most common case is a trip cancelled before it leaves: without that rule, it would become `GHOST` at its scheduled end. That's example 18 in the tests.

**How do you tell a bus that finished its route from one that vanished?**
After 15 minutes without a sighting, the bus has stopped reporting. If the last stop it reported was within 2 stops of the trip's final stop, it's `COMPLETED` (buses often stop reporting just before the terminal). If it was further back and the feed was healthy the whole time, it's `VANISHED`. If the stop number is unknown, it's `COMPLETED`: we saw it running and can't prove otherwise. Whether OC Transpo's feed reports the stop number at all is still to confirm; if not, a distance check with PostGIS would replace it.

**Why are the thresholds in `application.yaml`?**
The grace period (10 min), the quiet time (15 min) and the near-end allowance (2 stops) are first guesses that should be tuned on real data, so they can change without recompiling. They're bound to a Java record with `@ConfigurationProperties`, and the record rejects a missing duration, so a typo stops the app at startup instead of causing a `NullPointerException` while deciding a trip at 1 a.m. That check caught a real YAML nesting mistake during development.

## Open Decisions

- **Buses only, or buses and O-Train?** Rail lines are `route_type = 0` and buses `3`, so either choice is easy to filter. Undecided until the realtime feed shows whether O-Train vehicles appear in it.

## Realtime Concepts Learned (Without Live API Access)

### Feed Health and Stale Data

If **all buses disappear** from the feed, it may indicate a **feed outage**, not that every bus suddenly vanished. Our app should monitor whether the *data itself* is still updating.

| Value | What it tells us |
| --- | --- |
| `lastSuccessfulPoll` | Last time our app successfully fetched a response |
| `lastFeedUpdate` | Last time the upstream feed says its content was updated |
| `feedStatus` | A derived status, such as healthy, stale, or unavailable |

Example: The app receives a successful HTTP response every 30 seconds, but the feed timestamp stays at `10:00:30` until `10:05:00`. The **requests are succeeding**, but the **data is stale**.

**Design idea:** Display a feed-health warning and **pause new `GHOST`/`VANISHED` decisions** when the feed is stale or unavailable; otherwise, missing realtime observations could create false positives. The exact timeout threshold will be decided and tested later. **Built into the rules (Dec 2):** `TripStatusRules` takes the feed's "healthy since" time and only allows `GHOST`/`VANISHED` when the feed was healthy for the whole waiting period (see "Trip status rules" above). Working out "healthy since" from `feed_polls` comes with Milestone 5.

### Interpreting Last-Seen GPS Positions

Hypothetical example for a trip scheduled to end at **11:35 PM**:

- Last seen **near the final stop at 11:34 PM** → possibly `COMPLETED`.
- Last seen **far away at 11:10 PM**, with no later updates → possibly `VANISHED`.

These are **potential classifications**, not guarantees. A vehicle can disappear due to tracking/network problems, and we need feed health and sensible thresholds before assigning a status.

## Realtime Feeds: First Look (Dec 4, 2026)

**Access (Dec 3):** API key from OC Transpo's developer portal (product **GTFS-RT**), stored only in the Windows user environment variable `OCTRANSPO_API_KEY` (never in code or config). Sent in the header `Ocp-Apim-Subscription-Key` (Azure API Management's standard header).

| Feed | URL |
| --- | --- |
| Vehicle positions | `https://nextrip-public-api.azure-api.net/octranspo/gtfs-rt-vp/beta/v1/VehiclePositions` |
| Trip updates | `https://nextrip-public-api.azure-api.net/octranspo/gtfs-rt-tp/beta/v1/TripUpdates` |

Both URLs say `beta`, and the portal warns of downtime during updates: outages are expected, which the "only accuse with a healthy feed" rule already handles.

**One snapshot, downloaded with `curl.exe` on Fri Dec 4 around 12:36 p.m. EST** (both `200`; vehicle positions 27,037 bytes, trip updates 285,637 bytes; kept as `vp.pb` / `tu.pb` for tests). Decoded with a throwaway raw-protobuf script; all numbers below are from this one snapshot.

- **Header:** `gtfs_realtime_version` `2.0`, `FULL_DATASET`, with a feed `timestamp` (vehicle positions 17:36:11 UTC, trip updates 17:36:51 UTC). Stale-feed detection on `feed_timestamp` will work.
- **Vehicle positions: 328 vehicles.** Each has a trip (`trip_id`, `start_time`, `start_date`, `schedule_relationship`, `route_id`), a position (latitude, longitude, bearing, speed), a timestamp (17:33:01–17:35:55 UTC, so up to ~3 minutes old) and a vehicle `id` (e.g. `2548`). **Never present:** `current_stop_sequence`, `stop_id`, `current_status`, `direction_id`, vehicle `label`. No vehicle appears twice.
- **Example:** bus `2548` on trip `4097060`, route 48, `start_time` 12:20:00, `start_date` 20261204, at 45.398, −75.619.
- **Trip updates: 582 trips.** `SCHEDULED` 533, `CANCELED` 43, `NEW` 6. 491 name a vehicle; 539 have stop predictions (0–73 per trip, average 21.7), each with `stop_sequence`, `stop_id` and an arrival time (departure on only 287 of 12,602); 21 stops are `SKIPPED`. A trip with a vehicle always has predictions, and its first prediction's `stop_sequence` is the next stop (e.g. trip `6706060`, route 7, next stop sequence 33).
- **Not every bus has predictions:** 76 of the 328 vehicles have no trip update; 252 trips are in both feeds. The poller needs both feeds.
- **No O-Train:** all 74 routes in vehicle positions are bus routes (no `1-373`, `2-354`, `4-354`).
- **Added trips have IDs that aren't schedule-like:** `NEW` trips use negative numbers (`-2090214176`, route 12) or `2000000073`-style IDs. They can't match `trips`, so storing feed rows without foreign keys (DATABASE.md 4.2) was the right call.

**Trip IDs match the schedule (confirmed, Dec 4).** The app imported a new schedule, **`S1000531`** (`feed_versions` id 8, `import_finished_at` 2026-12-04 17:49:56 UTC = 12:49 p.m.), when it was started for this check. Five vehicle trips checked against it: all exist, under service `3`, with the same route and a first departure equal to the feed's `start_time` to the second (`4097060` route 48 = 44400 s = 12:20; `1392060` route 67 = 44820; `12053060` route 85 = 45060; `23742060` route 18 = 42540; `3544060` route 68 = 43860). The two `NEW` IDs aren't in the schedule. The snapshot (12:36) already used IDs that exist in `S1000531`; whether they were also in `S1000530` can't be checked any more, so "does the feed switch IDs right away?" stays open.

**Cancellations (confirmed, Dec 4).** A cancelled trip is a trip update with `schedule_relationship = CANCELED`, no stop predictions and no vehicle. All 43 checked against `S1000531` and today's `trip_statuses`:

| Route | Cancelled in feed | In schedule | Planned today | Route's trips planned today |
| --- | --- | --- | --- | --- |
| 10 | 2 | 2 | 2 | 121 |
| 85 | 1 | 1 | 1 | 137 |
| 88 | 1 | 1 | 1 | 167 |
| 785 | 29 | 0 | 0 | 0 |
| 898 | 10 | 0 | 0 | 0 |

- On routes the app plans, every cancellation names a planned trip, so the "cancelled is not a ghost" rule (example 18) can work.
- The 39 unmatched cancellations are on routes 785 and 898, which have **no trips planned today at all**, so they can't leave a planned trip uncancelled. Route 898's are `2000000…` IDs (likely added trips that were cancelled; to confirm). Whether 785 and 898 exist in `routes` wasn't checked.
- Cancellations stay in the feed after their time: trips cancelled for 8:15 a.m. were still listed at 12:36 p.m. Today's span: 8:15 a.m. to 11:12 p.m.

**Decoding in the app (confirmed, Dec 4): 123 tests pass.** New package `realtime` (ghost-bus side). `GtfsRealtimeDecoder` (`@Component`, no database) turns raw feed bytes into our own records: `decodeVehiclePositions(bytes)` → `DecodedFeed<VehicleObservation>` and `decodeTripUpdates(bytes)` → `DecodedFeed<TripUpdateObservation>`; `DecodedFeed` carries the feed's own timestamp (for `feed_polls.feed_timestamp`). The records follow the V2 columns of `vehicle_observations` / `trip_update_observations` minus `received_at` (added by the poller). Conversions: `start_date` `"20261204"` → `LocalDate`, `start_time` `"12:20:00"` → 44400 s with the schedule loader's `GtfsTime.toSeconds`, epoch-second timestamps → `Instant`. Protobuf never returns `null` (a missing string reads `""`, a missing number `0`), so every field is checked with its `has…()` method and stored as `null` when absent. A malformed date or time becomes `null` instead of failing the whole poll; bytes that aren't a feed throw `IllegalArgumentException`.

- **Library replaced by generated classes.** MobilityData's `gtfs-realtime-bindings` 0.0.8 (the version its docs show) read both files, but a test showed it doesn't know `NEW` (the 2 added trips came out `null`), and the protobuf runtime (4.36.2, set by Spring Boot) logged "Vulnerable protobuf generated type in use" for its pre-2022 generated code (advisory GHSA-h4h5-3hr4-j3g2 / CVE-2022-3171: denial of service from crafted input; availability only). Now the official `gtfs-realtime.proto` (from `google/transit`, `proto2`, `java_package com.google.transit.realtime`, includes `NEW = 8`) lives in `src/main/protobuf/`, and `io.github.ascopes:protobuf-maven-plugin` 5.1.13 runs `protoc` 4.36.2 on every build (same version as the runtime, property `protobuf.version`). The generated classes have the same package and names, so no import changed. They're written to `target/generated-sources/` and never committed; IntelliJ needed **Maven → Generate Sources and Update Folders** once before it found them. CI downloads its own `protoc` on Linux without changes (run #5 green).
- Tests on the saved snapshot (`src/test/resources/gtfsrt/vehicle-positions.pb`, `trip-updates.pb`): `RealtimeFeedFilesTest` (2: the library classes read both files) and `GtfsRealtimeDecoderTest` (11): 328 vehicles + feed timestamp 17:36:11 UTC; first bus field by field (`2548`, trip `4097060`, 44400 s, 45.3985 / −75.6186, no stop sequence); all 328 have a trip and service date Dec 4; 2 `NEW`; malformed start time/date → `null` (feed built in code with the protobuf builders); garbage bytes rejected; 582 trip updates + timestamp 17:36:51 UTC; first trip `5588060` `CANCELED` with no bus; second `6706060` with bus `6540`; `{SCHEDULED=533, CANCELED=43, NEW=6}`; 491 name a bus.
- Not stored yet: trip updates' stop predictions (no column in V2). If the next stop sequence replaces the missing `current_stop_sequence`, it needs a small migration.

**Polling every 30 s (confirmed, Dec 4): 127 tests pass.** `RealtimeFeedClient.fetch(url)` (`HttpClient`, 10 s connect / 20 s request timeout, key header from `ghostbus.realtime.api-key` = `${OCTRANSPO_API_KEY:}`) returns `FeedResponse(status, body)`: error statuses are returned for recording, network failures throw `UncheckedIOException`, a blank key throws `IllegalStateException`; the key never appears in messages. Tested against a fake OC Transpo (`com.sun.net.httpserver.HttpServer` on localhost serving the saved snapshot; 4 tests). `RealtimePollJob` (`@ConditionalOnProperty ghostbus.realtime.enabled`, `@Scheduled` initial delay `PT20S`, fixed delay `PT30S`) fetches and decodes both feeds and logs one line each; a non-200 status or exception is logged as a warning and the next poll tries again. `spring.task.scheduling.pool.size: 3` so a ~1-minute schedule import no longer pauses polling (log shows `scheduling-1/2/3`). Off in every `@SpringBootTest` and the benchmark profile.

First real run, Fri Dec 4 from 2:27 p.m. EST (five polls, 30 s apart):

| Poll (EST) | Vehicles | VP built at (UTC) | VP age | Trips | TU built at (UTC) | TU age |
| --- | --- | --- | --- | --- | --- | --- |
| 14:27:48 | 364 | 19:26:58 | 50 s | 731 | 19:27:20 | 29 s |
| 14:28:19 | 364 | 19:26:58 (same) | 81 s | 734 | 19:27:53 | 26 s |
| 14:28:49 | 368 | 19:27:58 | 51 s | 736 | 19:28:20 | 29 s |
| 14:29:20 | 368 | 19:27:58 (same) | 82 s | 736 | 19:28:54 | 26 s |
| 14:29:50 | 363 | 19:28:59 | 51 s | 736 | 19:29:21 | 30 s |

- **Vehicle positions are rebuilt about once a minute**, trip updates about every 30 s. At a 30 s poll, every second vehicle-positions download is the same feed again (same `feed_timestamp`, same 364/368 vehicles). Saving it twice would duplicate rows; to decide in 5d.
- **Feed age at download:** vehicle positions 50–82 s, trip updates 26–30 s. Stale-feed detection (5e) must allow at least ~90 s of an unchanged vehicle-positions timestamp before calling the feed stale.
- Downloads took 143–660 ms each, decoding included.
- The same start planned **0 trips on 0 services for Thu Dec 3** under the new `S1000531`, but 8,242 trips for Dec 4: `S1000531` apparently doesn't cover Dec 3 (its `feed_start_date` is to confirm). Harmless today (Dec 3's last trips ended early on Dec 4), but a new schedule imported between midnight and ~3 a.m. that starts "today" would drop yesterday's late trips from planning (to consider).

**Saving every poll (confirmed, Dec 4): 144 tests pass.** `ObservationRepository` (`insertVehicles` / `insertTripUpdates`: one `batchUpdate`, every row of a poll gets the same `received_at`) and `FeedPollRepository` (`insert(FeedPoll)`, `latestFeedTimestamp(FeedType)` = newest successful poll with a feed timestamp, served by the V3 index `feed_polls (feed_type, polled_at)`). `FeedPoll` has two static factories, `succeeded(...)` and `failed(...)`; `FeedType` = `VEHICLE_POSITIONS`, `TRIP_UPDATES`. The work moved from the job into `RealtimePoller` (`pollVehiclePositions(Instant polledAt)` / `pollTripUpdates`): non-200 → failed poll row; 200 → decode → if the feed timestamp equals the newest saved one, record the poll but don't save the rows again; otherwise save the rows **and** the poll row in one `TransactionTemplate` transaction; any exception → failed poll row (`e.toString()`, which contains the URL, never the key), and if even that fails, only a log line. `RealtimePollJob` is now three lines and the only place that reads the clock (`Instant.now()`). Tests: `ObservationRepositoryTest` (6), `FeedPollRepositoryTest` (5), `RealtimePollerTest` (6, real database + decoder, Mockito mock for the client: saved + linked by time, same feed twice saved once, 401, timeout, garbage bytes, trip updates).

First saving run, Fri Dec 4, 2:58–3:05 p.m. EST (13 polls of each feed, all `success`, 30 s apart):

- **Vehicle positions:** feed timestamps 19:58:01, 19:59:01, 20:00:04, 20:01:31, 20:02:32, 20:03:32, 20:04:01 UTC: rebuilt every 29–87 s (usually ~60 s). The duplicate skip worked: `vehicle_observations` has exactly **7 groups for 13 polls** (398, 400, 404, 411, 417, 417, 417 vehicles; 2,864 rows), one per new feed timestamp. Age at download 13–82 s.
- **Trip updates:** a new feed timestamp on every poll (every ~30 s), 840–859 trips, so all 13 were saved.
- **Live trips matched to the plan:** over those ~6 minutes, **464 distinct trip IDs** seen in vehicle positions, **459 (98.9%) found in today's `trip_statuses`** with the same service date. The 5 others are to check (most likely `NEW` trips, which aren't in the schedule).

**Feed health from real polls (confirmed in tests, Dec 4): 155 tests pass.** "Healthy" = the newest feed is at most `ghostbus.realtime.max-feed-age` (`PT3M`) old. Pure logic in `engine`: record `FeedSighting(feedTimestamp, firstSeenAt)` and `FeedHealth.fromSightings(sightings, now, maxAge)`, oldest first, three rules: a feed already older than `maxAge` when first downloaded breaks the stretch; a feed first seen after the previous one went stale (`feedTimestamp + maxAge`) starts a new stretch (`healthySince` = its first download); at the end, unhealthy if `now` is past the newest feed's stale time (exact tie still healthy). `FeedHealth.both(a, b)`: unhealthy if either is, otherwise the **later** "since" (losing trip updates alone means cancellations are invisible, so a cancelled trip could look like a ghost). `FeedPollRepository.sightingsSince(type, since)` (`GROUP BY feed_timestamp`, `MIN(polled_at)`, oldest first) and `FeedHealthService.current(now)` (looks back 12 h; a stretch that began earlier only makes "since" later, which is safe) feed it from `feed_polls`. `RealtimePollJob` logs `Feeds healthy since …` after each poll pair. Tests: `FeedHealthTest` (+6, built from the real 5d timings: steady run healthy since 19:58:41; frozen feed unhealthy at 20:07:02 but not 20:07:01; after an outage healthy only since 20:15:30; feed 8 min old on arrival; no feeds; `both`), `FeedPollRepositoryTest` (+2), `FeedHealthServiceTest` (3). Why 3 minutes: vehicle positions were rebuilt every 29–87 s and first downloaded up to ~51 s after being built, so a normal gap stays under ~2.5 min; to confirm with the one-hour run's worst gap.

**Long run (confirmed, Dec 4, 2:58–4:40 p.m. EST, 1 h 42 min without a break): Milestone 5's "done when".**

| Check | Result |
| --- | --- |
| Polls | 199 per feed, **199 succeeded** each (no timeout, no HTTP error) |
| Distinct trips seen live | **1,309**, of which **1,296 (99.0%)** matched today's `trip_statuses` |
| Vehicle rows | 45,604 (about 27,000 an hour on a weekday afternoon; vehicle positions saved about once a minute) |
| Worst gap between new feeds (first download minus the previous feed's timestamp) | vehicle positions **136 s**, trip updates **93 s**: both under the 180 s `max-feed-age`, so the 3-minute limit never flagged a normal hour (44 s of margin) |

- After a restart at 4:42 p.m. (last poll before 4:40:50, first after 4:42:43), the very first health line already said `Feeds healthy since 2026-12-04T19:58:41.583795Z`: the gap stayed under 3 minutes, so the stretch from 2:58:41 p.m. continued. That time is the trip-updates feed's first poll (0.3 s after vehicle positions), so `both()` picked the later one. It stayed the same on every following line.
- Vehicles at 4:43 p.m.: 457–459 (rush hour), trip updates 800–809.

**Consequence for the state engine:** with no `current_stop_sequence`, a quiet bus's last stop is always unknown, so today's rules would always choose `COMPLETED` and `VANISHED` would never fire. Candidate replacement: the next stop's `stop_sequence` from the trip-updates feed for the same trip (or the PostGIS distance check). To decide when building the 30-second runner.

## Realtime Questions

- [x] Do GTFS-Realtime `trip_id` values match the IDs in `trips.txt` directly? **Yes** (5 of 5 checked, same route and start time; Dec 4).
- [x] How is a cancelled trip represented in OC Transpo's trip-updates feed? `schedule_relationship = CANCELED`, no stop predictions, no vehicle; listed all day.
- [x] Do all vehicle-position records include a `trip_id`? **Yes**, 328 of 328.
- [x] Does the feed always include `start_date`? **Yes**, on every vehicle and trip update, with `start_time`.
- [x] Do vehicle positions include `current_stop_sequence`? **No** (0 of 328). The `COMPLETED` vs `VANISHED` rule needs another source.
- [x] Do O-Train vehicles appear in the vehicle-positions feed? **No** (bus routes only, in this snapshot).
- [x] What does an actual vehicle-positions or trip-updates response look like when decoded? See "Realtime Feeds: First Look" above.
- [ ] After OC Transpo publishes a new schedule, does the feed switch to the new trip IDs right away? (The mid-day schedule change rule assumes yes.)
- [ ] Do the answers above hold at other times (rush hour, overnight, weekends)? One snapshot so far.

**API access since Dec 3, 2026.** Registration had failed with a server error for weeks (emails to `octranspo-dev@ottawa.ca`, 311 and OC Transpo's chat); the portal finally worked on Dec 3.

## Next Steps

- [x] Identify the roles of the main GTFS Static files.
- [x] Trace one real trip from route to stop times and operating days.
- [x] Check the calendar for exceptions, including a real service-removal example (`service_id = 5`).
- [x] Understand GTFS overnight times and service days.
- [x] Trace `shape_id = shp-11-54` and distinguish shape points from stops.
- [x] Understand the difference between successful polling and fresh data.
- [x] Design the database schema (see `docs/DATABASE.md`).
- [x] Record row counts and data quirks for `agency.txt`, `routes.txt`, and `stops.txt`.
- [x] Confirm the station / platform hierarchy in `stops.txt` (`location_type`, `parent_station`).
- [x] Record row count and quirks for `trips.txt`.
- [x] Record patterns and quirks for `calendar.txt` and `calendar_dates.txt`.
- [x] Confirm which routes use the named (`TCFD`, `CFD`, `TRIL`) services.
- [x] Record row count, quirks and a parse-time baseline for `stop_times.txt`.
- [x] Record row count, quirks and a parse-time baseline for `shapes.txt`.
- [x] Load every table, including `stop_times`, into PostgreSQL and confirm counts and constraints.
- [x] Time `stop_times` with PostgreSQL `COPY` (~25–28 s vs ~33 s for `batchUpdate`).
- [x] Time `stop_times` with plain JPA `saveAll` (100,000-row sample: 130.5 s; full run estimated at ~63 min).
- [x] Confirm the JPA statement count: 200,000 statements for 100,000 inserts (a `SELECT` before every `INSERT`, no batching).
- [x] Measure JPA with both causes fixed: 100,000 rows in 5.2 s with 100 statements (estimate ~2.5 min for the full table).
- [x] Measure tuned JPA on the full table: 70.6 s, 2,902 statements.
- [x] Choose the `stop_times` method for the real loader: `COPY` (fastest in every run; `batchUpdate` version deleted, JPA benchmark kept behind a profile).
- [x] Confirm why clearing a full schedule with `DELETE` takes ~200 s (`DELETE FROM stops`: 242.9 s; `TRUNCATE`: 0.019 s).
- [x] Replace the `DELETE`s with `TRUNCATE` in the loader (full reload back to ~46 s).
- [x] Move the loader into the Spring app as the `GtfsScheduleImporter` bean (same counts and read-back; whole import 44.5 s).
- [x] Check for a new schedule at startup and every 6 hours (`@Scheduled`), without crashing on failure.
- [x] Automated tests for the reader and the importer (32 pass); temporary `main` methods removed. **Milestone 3 complete.**
- [x] Download the zip automatically, hash it with SHA-256, read it without unzipping, and skip the import if unchanged.
- [x] Save the feed's version and dates from `feed_info.txt` in `feed_versions` (`S1000528`, 2026-11-20 to 2026-12-20).
- [x] Record every import in `feed_versions` (`LOADING` → `ACTIVE` / `FAILED`, old `ACTIVE` → `SUPERSEDED`); failure test confirmed the rollback through the importer.
- [x] Check the calendar of the active schedule `S1000530` and work out which services run on Sun Nov 29 and Mon Nov 30, with example trips past midnight (expected values for the planner tests).
- [x] Split the `gtfs` package into `gtfs` (reading), `gtfs.model`, `gtfs.importer` and `gtfs.calendar`.
- [x] `ServiceCalendar`: which services run on a date, with 5 unit tests on real feed data (37 tests pass).
- [x] Turn GTFS seconds into real `America/Toronto` times, including both clock-change days (`ServiceDay`, 11 test runs; 48 tests pass).
- [x] Find each planned trip's first departure and last arrival in one query on `stop_times`, and time it (4,515 trips for a Sunday in 0.18 s).
- [x] Wrap the planned-trips query in Java (`PlannedTripRepository`), with 4 tests on the tiny feed (52 tests pass).
- [x] Load the calendar back from the database into a `ServiceCalendar` (`ServiceCalendarRepository.load()`, 3 tests on the tiny feed: WK runs Tue Dec 1, nothing on the removed Fri Dec 25, HOL on its added Sat Dec 26; 55 tests pass).
- [x] Write one `SCHEDULED` `trip_statuses` row per planned trip, safely repeatable (`TripStatusRepository.insertScheduled`: one `batchUpdate`, `ON CONFLICT (service_date, trip_id) DO NOTHING` so a second run adds no copies and never resets a status the app already changed; times sent as `OffsetDateTime` at UTC because the driver rejects text for `TIMESTAMPTZ`. 3 tests; 58 pass).
- [x] The daily planner: one date → services → trips → `trip_statuses` (`DailyPlanner.planDay`, 4 tests; 62 pass).
- [x] Run the planner by itself for yesterday and today (30 s after startup, then every 15 minutes); measured on the real schedule: 8,213 trips per weekday in 0.2–0.8 s, no copies after a restart. **Milestone 4 complete.**
- [x] Design the trip status rules: diagram, rules in order and 18 worked examples (`docs/STATE_ENGINE.md`).
- [x] Implement the rules as one pure method (`TripStatusRules.decide`), with one test per worked example; thresholds read from `application.yaml` (87 tests pass).
- [x] Decide and build what happens to already-planned rows when a new schedule with different trip IDs is imported mid-day: switch over at the moment the new schedule became active (12 worked examples; 110 tests pass).
- [x] Run the tests on GitHub Actions on every push (110 pass in ~32 s on a fresh Ubuntu runner, Testcontainers included).
- [x] Measure coverage with JaCoCo 0.8.15 (first version line with official Java 25 support: 0.8.14), locally and as a CI artifact; generated protobuf classes excluded. First report (Dec 4, 155 tests): **83% of instructions, 79% of branches**. By package (instructions / branches): `engine` 99% / 96%, `gtfs.model` 99% / 84%, `gtfs.calendar` 94% / 90%, `realtime` 92% / 76%, `planner` 91% / 100%, `gtfs` 83% / 87%, `gtfs.importer` 77% / 58%, root package 37% (the `main` method), `benchmark` 0% (manual profile-only tool). Never run by tests: the three `@Scheduled` job classes (switched off in tests on purpose), the `benchmark` classes, and in `gtfs.importer` the network side (`GtfsFeedDownloader` / `GtfsScheduleUpdater`), which could be tested with the same fake local `HttpServer` as `RealtimeFeedClientTest`.
- [x] Get API access and look at both live feeds: trip IDs match the schedule, `start_date` always present, cancellations visible, no `current_stop_sequence` (Dec 4).
- [x] Decode both feeds in the app into our own records, with classes generated from the official `gtfs-realtime.proto`, tested on the saved snapshot (123 tests pass).
- [x] Poll both feeds every 30 s with the API key, logging each result (first run: 363–368 vehicles, 731–736 trips; vehicle positions rebuilt every ~60 s, trip updates every ~30 s).
- [x] Save observations and one `feed_polls` row per attempt, skipping a feed already saved (144 tests pass; first run: 459 of 464 live trips matched today's plan).
- [x] Work out "healthy since" for the state engine from `feed_polls`: newest feed at most 3 min old, both feeds required (155 tests pass).
- [x] Let the poller run for an hour without crashing: 1 h 42 min, 199/199 polls per feed, 1,309 distinct trips seen (99.0% matched to the plan), worst feed gap 136 s. **Milestone 5 complete.**
- [ ] Run the trip status rules every 30 s on the saved observations (Milestone 6 runner).

## Reference

GTFS Schedule specification: https://gtfs.org/documentation/schedule/reference/

GTFS-Realtime reference: https://gtfs.org/documentation/realtime/reference/