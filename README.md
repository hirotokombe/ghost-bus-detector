# Ottawa Ghost-Bus Detector

[![CI](https://github.com/hirotokombe/ghost-bus-detector/actions/workflows/ci.yml/badge.svg)](https://github.com/hirotokombe/ghost-bus-detector/actions/workflows/ci.yml)

A Java/Spring Boot service that compares OC Transpo's published schedule with its live GTFS-Realtime feed to find **ghost buses**: trips that are on the schedule (and often shown in trip-planner apps) but never actually run.

> **Not affiliated with OC Transpo or the City of Ottawa.** This is an independent personal project that uses OC Transpo's public open data.

**Status:** live and running 24/7 since Dec 7, 2026 at **https://34-130-235-198.sslip.io** (a Google Cloud VM, Docker Compose, HTTPS). The app loads OC Transpo's schedule by itself, plans each day's bus trips (calendar plus exceptions, real clock times including daylight-saving days), polls both live feeds every 30 seconds, and every 30 seconds decides each trip's status (`TRACKED`, `GHOST`, `CANCELLED`, `VANISHED`, …) with tested rules. It only accuses OC Transpo when the live feed was working the whole time, and keeps a verdict once made. A REST API serves the results, and a live map shows every bus, whether the feed can be trusted right now, today's counts per route and the trips that didn't run as planned. **On three weekdays (Dec 14–16, 2026) it flagged 87 ghost trips, and all 87 were real when checked against OC Transpo's own feeds.** Before a fix for buses that keep reporting their previous trip's ID, about half of its ghosts were false. See [What it found](#what-it-found) and [Limitations](#limitations).

![The live map on Sunday, Dec 6, 2026: every bus in OC Transpo's live feed, the feed-health banner, today's counts per route and the trips that didn't run as planned](docs/images/map.png)

---

## What it does

1. **Load the schedule.** Import OC Transpo's GTFS static zip (routes, stops, trips, stop times, calendars) into PostgreSQL, and work out which bus trips should run on a given day.
2. **Watch the live feed.** Poll the GTFS-Realtime vehicle-positions and trip-updates feeds every 30 seconds and record what was seen.
3. **Decide each trip's status.** Every 30 seconds, compare the two and give every trip a status:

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

   A trip counts as seen when a bus reports its trip ID. It also counts when the bus OC Transpo assigned to it reaches its last stop while still reporting an older trip's ID, the most common false alarm on live data (see [Design highlights](#design-highlights)).

   The exact rules, a state diagram and 23 worked examples are in [`docs/STATE_ENGINE.md`](docs/STATE_ENGINE.md); how they are applied to live data, and what that found, is in [`docs/TRACKING.md`](docs/TRACKING.md).

4. **Serve it.** A read-only REST API ([`docs/API.md`](docs/API.md)): feed health, one day's trips filtered by route and status, trips per status for each route (most ghosts first), and every live bus as GeoJSON.
5. **Show it.** A live Leaflet map (at https://34-130-235-198.sslip.io, or `http://localhost:8080/` when run locally), refreshed every 30 seconds: every bus coloured by its trip's status, a banner that says whether the feed can be trusted right now, the day's counts and the routes with the most problems, and lists of ghost, vanished, late and not-judged trips with a route filter.

It also watches the health of the live feed itself: if the feed stops updating, missing data doesn't mean missing buses, so no trip is marked as a ghost during an outage, and the map greys out its buses.

## Architecture

```mermaid
flowchart LR
    zip["GTFS static zip<br/>(checked every 6 h)"] --> loader["Schedule loader"]
    rt["GTFS-Realtime feeds<br/>(every 30 s)"] --> poller["Realtime poller"]
    loader --> db[("PostgreSQL")]
    poller --> db
    planner["Daily planner<br/>(every 15 min)"] --> db
    engine["Trip status runner<br/>(every 30 s)"] <--> db
    cleanup["Nightly clean-up<br/>(3:30 a.m., keeps 7 days)"] --> db
    db --> api["REST API<br/>(gzip)"]
    api --> map["Leaflet map<br/>(every 30 s)"]
```

The schedule loader and the calendar logic are kept in their own package (`gtfs`) with no ghost-bus logic in them, so they can be reused by other projects on the same data (a RAPTOR trip planner is planned next).

### In production

```mermaid
flowchart LR
    browser["Browser"] -->|"HTTPS (443)"| caddy["Caddy<br/>(Let's Encrypt certificate)"]
    caddy --> app["App container<br/>(Java 25, 1.5 GiB limit)"]
    app --> db[("PostgreSQL container<br/>(own volume, no public port)")]
    app -->|"every 30 s, API key"| oc["OC Transpo live feeds"]
```

- **One small server.** A Google Cloud e2-medium VM (2 shared vCPUs, 4 GB) in Toronto runs three containers from `compose.prod.yaml`: Caddy, the app and PostgreSQL.
- **Only Caddy faces the internet.** It gets and renews its HTTPS certificate by itself. The app's port is bound to the VM's own loopback address, and the database has no published port.
- **No secret in the image or the repository.** The database password and the OC Transpo API key live in a `.env` file on the server (`chmod 600`), and Compose refuses to start without them.
- **Restarts lose nothing.** Docker restarts a crashed container, and the runner's first run after a start reads back 12 hours of observations.
- **The database stays small.** Raw feed rows older than 7 days are deleted every night, 50,000 at a time, so it holds steady at about 2.5 GB.

Setup steps, sizing and every measurement are in [`docs/DEPLOYMENT.md`](docs/DEPLOYMENT.md).

## Tech stack

| Area | Choice |
|---|---|
| Language / framework | Java 25, Spring Boot 4.2 (Spring MVC for the API) |
| Database | PostgreSQL 17 in Docker (the PostGIS image; distances are plain SQL, so the extension isn't used yet) |
| Schema migrations | Flyway |
| Data access | `JdbcTemplate` with transactions, batch inserts and PostgreSQL `COPY` for bulk loading (compared against JPA `saveAll`) |
| CSV parsing | Apache Commons CSV, streamed row by row |
| Realtime feed | Protocol Buffers: Java classes generated from the official `gtfs-realtime.proto` on every build (`protobuf-maven-plugin`, `protoc` 4.36.2) |
| Map | Plain HTML, CSS and JavaScript served by Spring Boot (no build step), Leaflet 1.9.4, OpenStreetMap tiles |
| Tests | JUnit 5, Mockito, Testcontainers, `@WebMvcTest` with `MockMvcTester` |
| Build / run | Maven wrapper, Docker Compose, GitHub Actions, JaCoCo |
| Deployment | Multi-stage `Dockerfile` (JDK to build, JRE to run, non-root user), Docker Compose, Caddy for HTTPS, a Google Cloud Compute Engine VM |

---

## Running it locally

### Prerequisites

- **An OC Transpo API key** for the live feeds (from the [developer portal](https://www.octranspo.com/en/plan-your-trip/travel-tools/developers), product GTFS-RT), stored in the environment variable `OCTRANSPO_API_KEY`. Never put it in a file in the repository. On Windows: `setx OCTRANSPO_API_KEY "your-key"` in a normal PowerShell window, then restart your IDE. Not needed for the tests.
- **JDK 25**
- **Docker Desktop**, running (on Windows, with WSL 2)
- The **OC Transpo GTFS static zip** is downloaded by the app itself. A copy unzipped into `data/gtfs/GTFSExport/` (so that files like `data/gtfs/GTFSExport/stops.txt` exist) is only needed for the JPA benchmark; get it from the [OC Transpo developers page](https://www.octranspo.com/en/plan-your-trip/travel-tools/developers) or the [Mobility Database (feed mdb-2154)](https://mobilitydatabase.org/feeds/gtfs/mdb-2154).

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

Everything below then happens by itself while the app runs. Each job can be switched off with its `enabled` setting in `application.yaml` (`ghostbus.gtfs.update-enabled`, `ghostbus.planner.enabled`, `ghostbus.realtime.enabled`, `ghostbus.runner.enabled`, `ghostbus.retention.enabled`).

### 3. The schedule loads by itself

The app checks for a new OC Transpo schedule **10 seconds after startup and then every 6 hours** (`ghostbus.gtfs`). Each check downloads the zip, compares its SHA-256 with the active schedule's, and imports it only if it changed (about a minute for ~5.4 million rows; an unchanged check takes about 5 s). To see every import attempt:

```bash
docker compose exec db psql -U ghostbus -d ghostbus -c "SELECT id, status, publisher_version, feed_start_date, feed_end_date, import_finished_at, error_message FROM feed_versions ORDER BY id;"
```

### 4. Each day's bus trips are planned by themselves

About 30 seconds after startup, and then every 15 minutes, the app records yesterday's and today's planned **bus** trips in `trip_statuses` as `SCHEDULED` (log lines like `Planned 7438 trips on 3 services for 2026-12-04 in 236 ms`). Trains are left out because OC Transpo's live feeds don't include them, so they can't be checked. Running again adds nothing new. If a new schedule was imported during the day, the next run switches that day over to it from the moment it became active (log line `Schedule changed at ...: removed N unseen trips for <date>`). Settings are under `ghostbus.planner` and `ghostbus.time-zone`.

### 5. The live feeds are polled every 30 seconds

About 20 seconds after startup, and then every 30 seconds, the app downloads both live feeds with your API key, saves what they contain (`vehicle_observations`, `trip_update_observations`) and logs every attempt in `feed_polls`. A feed that hasn't changed since the last poll is logged but not stored twice. Each pair of polls logs `Feeds healthy since …` (`ghostbus.realtime`; a feed counts as healthy while its newest version is at most 3 minutes old).

Every night at 3:30 a.m. (Ottawa time), raw feed rows older than 7 days are deleted in batches of 50,000, each in its own transaction (`ghostbus.retention`). The verdicts in `trip_statuses` are kept.

### 6. Trip statuses are decided every 30 seconds

About 45 seconds after startup, and then every 30 seconds, the app copies new sightings into each trip's row and applies the status rules (log lines like `Decided 8740 trips in 57 ms: 10 changed {DUE=3, TRACKED=6, COMPLETED=1}; …`). Each run also checks trips never seen under their own ID. If the bus OC Transpo named for the trip came within 0.3 km of its last stop between the trip's halfway point and 15 minutes after its end, having been at least 1 km away before, the trip counts as seen (`N seen arriving` in the log line). Settings: `ghostbus.engine` (grace period 10 min, quiet time 15 min, near-end stops 3) and `ghostbus.runner` (`arrival`: 0.3 km, 1 km, 15 min). To see today's statuses:

```bash
docker compose exec db psql -U ghostbus -d ghostbus -c "SELECT status, COUNT(*) FROM trip_statuses WHERE service_date = CURRENT_DATE GROUP BY status ORDER BY status;"
```

The app's first run after a restart reads the last 12 hours of observations, so restarting doesn't lose sightings, and ghosts already found stay ghosts. Restarting does break the live feed's "healthy since" stretch if the app is off for more than 3 minutes: trips that run during the gap can't become ghosts (they stay `MISSING`).

### 7. Ask the API

With the app running, every endpoint answers on port 8080; `ghostbus-api.http` (project root) has ready-made requests for IntelliJ's HTTP client, and [`docs/API.md`](docs/API.md) shows real responses.

| Endpoint | What it returns |
| --- | --- |
| `GET /api/feed/health` | Whether both live feeds are healthy, since when, and each feed's newest download |
| `GET /api/trips?date=&route=&status=` | One service day's trips with their status, e.g. `?status=GHOST` for today's ghosts |
| `GET /api/stats?date=` | Trips per status for the day and for each route, routes with the most ghosts first |
| `GET /api/vehicles/live` | Every bus in the newest feed as GeoJSON, with its route and its trip's status |

Every parameter is optional. Times are UTC; without a `date`, "today" means today in Ottawa. A bad `status` or `date` gets a 400. Responses over 2 kB are gzipped (`server.compression.enabled`).

### 8. Open the map

Open **`http://localhost:8080/`** in a browser while the app runs. The page refreshes itself every 30 seconds:

| Part of the page | What it shows |
| --- | --- |
| Banner under the title | Green: "Live. Feeds healthy since …". Amber: a feed is unhealthy, so no new ghost or vanished verdicts. Red, with every bus greyed: the positions are over 3 minutes old, or the app can't be reached |
| Bus dots and legend | Blue: running a planned trip. Pale blue: trip already finished, bus still reporting it. White with a red ring: on a trip marked cancelled. Grey: a trip that isn't in today's schedule. Click a bus for its route, trip, status and last report |
| "Today so far" | Trips planned, ghosts, vanished and announced cancellations for the day, and the 10 routes with the most problems; click a route to filter the lists below (click again for all routes) |
| "Trips that didn't run as planned" | Ghosts, vanished trips, "late, not seen yet" (may still come) and "not judged" (ended unseen while the app wasn't watching the whole time, e.g. before it started) |

The map tiles come from [OpenStreetMap](https://www.openstreetmap.org/copyright) under its [tile usage policy](https://operations.osmfoundation.org/policies/tiles/) (normal interactive viewing only, with the attribution shown).

### Optional: rerun the JPA benchmark

The JPA comparison for `stop_times` runs only with the `jpa-benchmark` profile. It loads all of `stop_times.txt` with JPA inside a transaction, prints the time and Hibernate's statement count, then rolls back, so the loaded schedule is unchanged.

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=jpa-benchmark          # macOS / Linux
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=jpa-benchmark"    # Windows
```

In IntelliJ, set **Active profiles** to `jpa-benchmark` in the run configuration, and clear it afterwards. The profile turns off the web server, Docker Compose support and every scheduled job (schedule check, planner, poller, status runner and nightly clean-up), so start the database first (step 1).

### 9. Run the tests

```bash
./mvnw test          # macOS / Linux
.\mvnw test          # Windows (PowerShell; .\mvnw.cmd test also works)
```

283 tests: unit tests for the CSV reader, GTFS times, the calendar rules (checked against a slice of the real OC Transpo calendar), the conversion of schedule times to real moments (including both daylight-saving change days), the live-feed decoder (on a real snapshot of both OC Transpo feeds in `src/test/resources/gtfsrt/`), the feed-health rules, the trip status rules (one test per worked example in `docs/STATE_ENGINE.md`) and the API's JSON shaping (counts per route, GeoJSON); controller tests for every endpoint with `@WebMvcTest` (web layer only, no database), plus a check that the map page is served with its tile attribution and "not affiliated" note; and integration tests in a throwaway PostgreSQL + PostGIS container started by Testcontainers (so Docker must be running) that import a tiny fake feed (`src/test/resources/gtfs/tiny/`), plan its trips, switch a day to a newer schedule, save polls, copy sightings, run the status runner end to end, delete old observations in batches, check arrivals at the last stop on real stale-ID trips saved as fixtures (`src/test/resources/fixtures/stale-trip-id/`) and run the API's queries. The map's JavaScript has no automated tests; every number it shows was checked against SQL on live data ([`docs/API.md`](docs/API.md)). The tests switch every scheduled job off. GitHub Actions (`.github/workflows/ci.yml`) runs the same tests on every push and pull request; no test calls OC Transpo or needs the API key. JaCoCo measures coverage on every run (report in `target/site/jacoco/index.html`, and as the `coverage-report` artifact of each CI run); the last measured report (Dec 17, 2026, 283 tests) showed 87.5% of instructions and 84.6% of branches (91.1% and 86.5% without the `benchmark` package, which only runs with its profile). If the terminal says `JAVA_HOME environment variable is not defined correctly`, point it at your JDK first (PowerShell: `$env:JAVA_HOME = "C:\path\to\jdk-25"`), or run the tests from IntelliJ.

### Running it on a server

This is how the live site runs; details in [`docs/DEPLOYMENT.md`](docs/DEPLOYMENT.md).

1. A Linux VM with Docker and ports 80 and 443 open. 2 vCPUs and 4 GB are enough: the app uses about 1.1 GiB and the database about 300 MiB.
2. Get the code:

   ```bash
   git clone https://github.com/hirotokombe/ghost-bus-detector.git && cd ghost-bus-detector
   ```

3. Create a `.env` file next to `compose.prod.yaml` with `DB_PASSWORD=…`, `OCTRANSPO_API_KEY=…` and `SITE_ADDRESS=…` (your domain; a free [sslip.io](https://sslip.io) name such as `34-130-235-198.sslip.io` works too), then `chmod 600 .env`.
4. Start everything:

   ```bash
   docker compose -f compose.prod.yaml up -d --build
   ```

   The first start builds the image (about 1 minute) and imports the schedule (about 2 minutes on a 2-vCPU VM). On a brand-new database, trips appear at the planner's second run, 15 minutes later.
5. To deploy a new version, push it, then on the server:

   ```bash
   git pull && docker compose -f compose.prod.yaml up -d --build
   ```

   Every few deploys, `docker builder prune -f` frees the build cache they leave behind (2 GB after five deploys).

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
| `Vehicle positions: HTTP 401` in the log | `OCTRANSPO_API_KEY` is missing or wrong in the environment the app was started from | Set it (see Prerequisites) and restart the IDE so it picks the variable up |
| `JAVA_HOME environment variable is not defined correctly` | Running `mvnw` from a terminal that doesn't know where Java is | For this window: `$env:JAVA_HOME = "C:\path\to\jdk-25"`. Permanently: `setx JAVA_HOME "C:\path\to\jdk-25"` (new terminals only). Or run from IntelliJ's Maven panel |
| `The term 'mvnw' is not recognized` (PowerShell) | PowerShell doesn't run programs from the current folder by name | Type `.\mvnw` instead of `mvnw` |
| `'dependencies.dependency...' must be unique` … `duplicate declaration` | The same dependency is listed twice in `pom.xml`; Maven stops before compiling | Delete the second copy (the line number in the message points at it) |
| Many tests error with `ApplicationContext failure threshold (1) exceeded` | Spring couldn't start the app for the tests (often a missing, duplicated or mis-indented setting in `application.yaml`); this line only repeats the first failure | Find the one test that says `Failed to load ApplicationContext` and read its last `Caused by:`. PowerShell: `Select-String -Path target\surefire-reports\<TestClass>.txt -Pattern "Caused by"` |
| `Could not bind properties to 'TripStatusLimits'` … `NullPointerException: gracePeriod` | A `ghostbus.engine` setting is missing, misspelled, or nested at the wrong level in `application.yaml` | `engine:` must sit directly under `ghostbus:` (same column as `gtfs:` and `planner:`) |
| `found duplicate key` at startup | A block was pasted into `application.yaml` a second time | Add new lines into the existing block instead |
| A setting in `application.yaml` has no effect, and there's no error | The block is indented under another one (e.g. `server:` under `ghostbus:` becomes `ghostbus.server.compression`, which nothing reads) | Top-level blocks (`spring:`, `management:`, `ghostbus:`, `server:`) start at the very left of the line; restart the app after the change |
| `bad SQL grammar` … `The column name ... was not found in this ResultSet` | A row mapper asked for a column the query doesn't select (or used the Java field name instead of the SQL column name) | Add the column to the `SELECT`, or use the column name from it |
| `Can't infer the SQL type to use for an instance of java.time.Instant` | An `Instant` was passed straight to `JdbcTemplate` | Pass `instant.atOffset(ZoneOffset.UTC)` instead |
| An API call answers `400 Bad Request` | A `status` that isn't one of the eight names (they're capitals: `GHOST`), or a `date` not written `2026-12-05` | Fix the parameter; see [`docs/API.md`](docs/API.md) |
| The map page shows the title but no map, or no tiles | Leaflet couldn't load from the CDN (no internet, or its `integrity` hash was changed), or the map box has no height | Browser F12 → Console: an `integrity` error means the hash in `index.html` doesn't match the file |
| The map's banner is red: "Can't reach the app" | The app stopped or is restarting | Start it; the page recovers by itself within 30 s |
| The map's banner is red: "Bus positions are N min old" | No new vehicle feed for over 3 minutes: the poller is off (`ghostbus.realtime.enabled=false`), the API key is missing, or OC Transpo's feed stopped | Check the log for poll errors (e.g. `HTTP 401`) |
| A change to `index.html`, `map.css` or `map.js` doesn't show | The running app or the browser still has the old file | Rebuild (IntelliJ Ctrl+F9) and reload with Ctrl+F5 |
| IntelliJ shows `Unable to resolve table` / a red column in SQL strings | IntelliJ doesn't know which schema the SQL belongs to, or its copy of the table structure is older than the latest migration | Alt+Enter → Choose schema → `ghostbus` / `public`; then Database window → Refresh (Ctrl+F5). It doesn't affect the build |
| `Package statement is not allowed in compact source files` | Some fields or methods ended up outside the `class { ... }` block, so Java 25 reads the file as a "compact source file" | Wrap everything in the class; don't remove the `package` line |
| `'PT6Ho' is not a valid ISO-8601 duration` (or similar) at startup | A typo in a duration setting in `application.yaml` | Durations look like `PT30S`, `PT15M`, `PT6H` |
| A `feed_versions` row is stuck on `LOADING` | The app was stopped during an import | Nothing to do: the next check marks it `FAILED` ("Interrupted") |

---

## Project layout

```
src/main/java/com/hirokombe/ghostbus/
  GhostBusDetectorApplication.java
  ClockConfig.java            The Clock bean the API uses for "now" (fixed in tests)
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
  planner/                    Ghost-bus side: each day's planned bus trips
    PlannedTrip.java            One planned trip: route, headsign, first departure, last arrival, last stop and its location
    PlannedTripRepository.java  Lists the bus trips of a set of services in one query
    TripStatusRepository.java   Saves trips as SCHEDULED rows (safe to run twice); removes unseen rows of an older schedule
    DailyPlanner.java           planDay(date): services -> trips -> SCHEDULED rows; switches a day to a new schedule
    DailyPlannerJob.java        Plans yesterday and today 30 s after startup, then every 15 minutes
  realtime/                   Ghost-bus side: OC Transpo's live feeds
    GtfsRealtimeDecoder.java    Feed bytes -> our own records (missing or odd values become null; next stop from trip updates)
    VehicleObservation.java     One bus from the vehicle-positions feed (like a vehicle_observations row)
    TripUpdateObservation.java  One trip from the trip-updates feed, incl. cancellations and the next stop
    DecodedFeed.java            A decoded feed: the feed's own timestamp + its observations
    RealtimeFeedClient.java     Downloads one feed with the API key; returns the HTTP status and bytes
    RealtimePoller.java         One poll of one feed: download, decode, save (unless already saved), log in feed_polls
    RealtimePollJob.java        Runs both polls every 30 s (ghostbus.realtime.*)
    ObservationRepository.java  Saves vehicles and trip updates (one batch per poll)
    FeedPollRepository.java     The feed_polls logbook; newest feed timestamp, newest successful poll, new-feed sightings
    FeedHealthService.java      Since when both feeds have been healthy (newest feed at most 3 min old)
    ObservationRetention.java   Deletes raw rows older than a cutoff, 50,000 at a time, each batch in its own transaction (+ DeletedRows)
    ObservationRetentionJob.java  Runs it every night at 3:30 a.m.; refuses to keep less than 1 day
  engine/                     Ghost-bus side: the trip status rules (no database, no clock)
    TripStatus.java             The 8 statuses, spelled like the database CHECK
    TripFacts.java              What the rules know about one trip (schedule times, first/last sighting, stop, bus's next trip, cancelled)
    FeedHealth.java             Since when the live feed has been working ("healthy since"), worked out from feed sightings
    FeedSighting.java           One new feed: when OC Transpo built it, when we first downloaded it
    TripStatusLimits.java       Grace period, quiet time, near-end stops (from ghostbus.engine in application.yaml)
    TripStatusRules.java        decide(trip, feed, now): the new status
  tracking/                   Ghost-bus side: applying the rules to live data every 30 s
    SightingRepository.java     Copies sightings into trip_statuses (own trip IDs, added trips, arrival at the last stop, furthest stop); safe to repeat
    ArrivalLimits.java          The arrival check's settings: 0.3 km from the last stop, at least 1 km away before, up to 15 min after the end
    TripFactsRepository.java    Reads the trips still to decide as TripFacts; saves changed statuses
    UnfinishedTrip.java         A trip to decide: service date, trip ID, facts
    StatusChange.java           A trip whose status just changed
    TripStatusRunner.java       One run: copy sightings, read facts and feed health, decide, save (one transaction)
    TripStatusJob.java          Runs it every 30 s (ghostbus.runner.*)
  api/                        The REST API (read-only; see docs/API.md)
    FeedHealthController.java   GET /api/feed/health (+ FeedHealthResponse)
    TripController.java         GET /api/trips (+ TripListResponse, TripSearchRepository: optional filters in one query)
    StatsController.java        GET /api/stats (+ StatsResponse, StatusCount, StatsRepository: counts per route and status)
    LiveVehicleController.java  GET /api/vehicles/live (+ LiveVehiclesResponse as GeoJSON, LiveVehicle, LiveVehicleRepository)
  benchmark/                  JPA loading benchmark, runs only with the jpa-benchmark profile
src/main/protobuf/
  gtfs-realtime.proto         Official GTFS-Realtime schema; Java classes are generated from it on every build
src/main/resources/
  static/                     The live map, served at http://localhost:8080/
    index.html                  Page layout: header and note, feed banner, map, side panel (Leaflet from a CDN)
    map.css                     Layout, banner colours, legend, route table, trip lists
    map.js                      Refreshes every 30 s: bus dots and legend, feed banner, day summary, route table, trip lists
  db/migration/               Flyway migrations (V1 schedule, V2 tracking, V3 indexes, V4 stop progress, V5–V6 runner indexes, V7 last-stop location)
  application.yaml
src/test/resources/gtfs/tiny/  A nine-file fake GTFS feed for the integration tests
src/test/resources/gtfsrt/     One real snapshot of both live feeds (Dec 4, 2026) for the decoder tests
src/test/resources/fixtures/stale-trip-id/  Real trips, trip updates and bus positions of Dec 8–9 for the arrival-check tests
docs/
  DATABASE.md                 Schema, design decisions and indexes, with diagrams
  NOTES.md                    Findings from the real OC Transpo data, and performance measurements
  STATE_ENGINE.md             Trip status rules (diagram, rules in order, 23 worked examples) and the mid-day schedule change rule
  TRACKING.md                 How the rules run on live data, what the first runs found (real ghosts, false alarms), limitations
  API.md                      The REST API and the live map: real responses, what the map shows and why, sizes, design decisions
  DEPLOYMENT.md               Retention, the image, the server, running 24/7, and every flagged ghost checked by hand
  MILESTONES.md               Project plan
  images/map.png              Screenshot of the live map
compose.yaml                  PostgreSQL for local development
compose.prod.yaml             The server: Caddy, the app and PostgreSQL (secrets from .env)
Dockerfile                    Two stages: build the jar with the JDK, run it on the JRE as a non-root user (+ .dockerignore)
Caddyfile                     HTTPS in front of the app
ghostbus-api.http             Ready-made requests for every endpoint (IntelliJ HTTP client)
.github/workflows/ci.yml      Runs the tests and the coverage report on every push
```

## Design highlights

Details and trade-offs are in [`docs/DATABASE.md`](docs/DATABASE.md), [`docs/STATE_ENGINE.md`](docs/STATE_ENGINE.md), [`docs/TRACKING.md`](docs/TRACKING.md) and [`docs/API.md`](docs/API.md).

- **One schedule at a time, replaced in a single transaction.** A failed import rolls back completely, so the previous schedule stays in place instead of leaving a half-loaded one. This was tested by forcing a failure after loading: the deletes and all inserts were undone.
- **Times past midnight stored as seconds.** GTFS times like `25:30:00` (1:30 a.m., but part of the previous day's service) don't fit PostgreSQL's `TIME` type, so they're stored as seconds from the start of the service day.
- **Strict constraints on the schedule, permissive on the live feed.** Bad schedule data fails the import loudly; unexpected live-feed data is stored as-is so no poll is lost.
- **Bulk-load method chosen by measurement.** `stop_times` (2.9 million rows) was loaded three ways: PostgreSQL `COPY` (~25–31 s), JDBC `batchUpdate` (~33–40 s) and tuned JPA (70.6 s). The loader uses `COPY`; the JPA benchmark is kept in its own package behind a Spring profile so the comparison can be rerun.
- **Every import is recorded.** A `feed_versions` row is saved as `LOADING` before the load starts (so even a crash leaves a record), switched to `ACTIVE` in the same transaction as the new schedule, or marked `FAILED` with the root cause. A unique partial index allows only one `ACTIVE` row.
- **Download once, reload only when the schedule changed.** The app downloads OC Transpo's zip, computes its SHA-256 in the same pass, and skips the import if it matches the active schedule's. The files are read straight out of the zip, without unzipping to disk.
- **Calendar exceptions are not optional.** OC Transpo's weekly calendar alone would plan trips that never run: some services are removed on every date in their range, and Line 1's replacement services exist only as added dates. `ServiceCalendar` applies both files, is plain Java, and its tests use dates taken from the real calendar.
- **Daylight saving time handled the way GTFS defines it.** Schedule times count from "noon minus 12 hours" on the service date, not from midnight. On the two clock-change days that start point is 1:00 a.m. or 11:00 p.m. the evening before; `ServiceDay` does the arithmetic on exact instants, and its tests cover both change days.
- **No foreign keys from tracking history into the schedule.** Trip IDs (and even service IDs) can change with each schedule version, so trip statuses copy the few schedule facts they need instead of pointing at rows that will be replaced.
- **A new schedule mid-day doesn't create fake ghosts.** The moment the new schedule becomes active is the switch-over: trips that started before it keep their rows, old rows after it are replaced unless the live feed already reported them, and new trips that "already happened" aren't added. 12 worked examples, each with a test.
- **Live-feed classes generated from the official schema.** The published Java bindings were too old to recognise added (`NEW`) trips, and the protobuf runtime flagged their generated code as vulnerable, so the project compiles Google's current `gtfs-realtime.proto` on every build. Only the decoder touches protobuf.
- **Trip status rules are one pure method.** `TripStatusRules.decide(trip, feed, now)` takes plain values (the current time included) and returns a status, with no database or clock, so each of the 23 worked examples is a one-line test.
- **Only accuse with a healthy feed, and only with evidence.** `GHOST` and `VANISHED` are the only statuses that blame the agency. `GHOST` needs the feed to have been working since the scheduled start; `VANISHED` needs it working since the bus was first seen (so a stop number from before an outage can't accuse anyone), and isn't used when the same bus shows up on its next trip. An announced cancellation is `CANCELLED`, and a late sighting turns a `GHOST` back into `TRACKED`.
- **A verdict survives a later outage.** The rules re-decide unfinished trips every 30 seconds, and at first a ghost's condition meant "healthy since the start, until now": a 4-minute restart turned an afternoon's ghosts back into `MISSING`. It was found through the new API, and fixed so that a verdict reached while the feed was watched is kept until a sighting or a cancellation; a 21-minute outage later left the evening's ghosts in place.
- **Every rule change came from checking real accusations.** On live data each `GHOST` and `VANISHED` was checked by hand with SQL (the bus's next trip, its distance from the final stop, other buses on the route). That led to planning buses only (the live feeds have no trains), the first-sighting rule, the "bus moved on" rule, a 3-stop "near the end" setting, matching added trips to the planned trips they replace (counting only trips no other bus is running), and keeping verdicts after an outage; each came with a worked example and a test. See [`docs/TRACKING.md`](docs/TRACKING.md).
- **Runs every 30 s, safe to repeat and measured.** The runner re-reads a few minutes of overlap each time (and 12 hours after a restart) with statements that only ever move a value forward, so a late or failed run loses nothing. Two indexes chosen from measurements keep a run at 45–57 ms for ~8,700 trips on the laptop. On the server, with the arrival check, a run takes about 0.1–0.8 s.
- **A trip that ran under the wrong ID still counts as run.** On two fully watched weekdays (Dec 8–9), 33 of 70 flagged ghosts had run while the bus kept reporting its previous trip's ID. The fix is a third kind of sighting in SQL, not a new status rule. If OC Transpo named a bus for the trip, and that bus reached the trip's last stop after its halfway point, having been at least 1 km away, the trip was seen. Each condition came from a real case checked by hand, and each has a test built from real rows:
   - route 75 counted, when the bus drove 15 km to the end under its old ID;
   - route 12 skipped, when the bus was still finishing another trip that ends at the same stop;
   - a route 56 shuttle counted, when it came back to that stop later.

  Distances are plain SQL, without PostGIS.
- **Old raw data deleted in short batches.** PostgreSQL has no `DELETE … LIMIT`, so each batch deletes up to 50,000 ids picked by a subquery and commits on its own. A night deletes about 1.65 million rows in 54–83 s, and the raw tables stay at about 1.7 GB, as estimated before deploying.
- **Deployed from measurements.** The memory limit came from `docker stats`. The app was killed twice for memory on Dec 9, found only in the kernel log because Docker restarted it within seconds. Lowering Java's heap share to 60% stopped the kills; the limit was raised to 1.5 GiB on Dec 15, when the app was using 82% of it.
- **An API shaped for its reader and tested in layers.** Each endpoint returns its own response records (never database rows), "today" is Ottawa's date from an injected `Clock` (so a test at 9:30 p.m. Saturday, already Sunday in UTC, proves it), optional filters share one SQL statement, and live buses are GeoJSON that Leaflet draws as is (longitude first, checked by a test). Controllers are tested without a database (`@WebMvcTest`), queries with Testcontainers, and the JSON shaping with plain unit tests.
- **A map that never claims more than it knows.** Trips the app didn't watch from start to end are shown as "not judged", not "missing": on Sunday, Dec 6 that was 1,437 trips against 2 really late ones. When the bus positions are more than 3 minutes old, or the app can't be reached, the banner turns red and every bus turns grey; the age and "now" come from the server, so a wrong PC clock can't change what the map says. Every number on the page was checked against SQL on live data.
- **Measured before optimising the map's traffic.** The map downloads the full list of missing trips every 30 seconds: 420 kB for 1,439 trips. One setting (gzip for responses over 2 kB) brought a whole refresh from about 490 kB to about 36 kB, without a new endpoint or a slower refresh.

## What it found

### Running 24/7 (since Dec 7, 2026)

Every flagged ghost below was checked against OC Transpo's own trip-updates feed (did it name a bus for the trip?) and that bus's positions. From [`docs/DEPLOYMENT.md`](docs/DEPLOYMENT.md).

| Day | Bus trips | Flagged as ghosts | Real | False |
| --- | --- | --- | --- | --- |
| Tue Dec 8, before the fix | 7,446 | 35 | about 21 | about 14 |
| Wed Dec 9, before the fix | 7,438 | 35 | about 14 | about 21 |
| Sun Dec 13 | 4,063 | 21 | 20 | 1 (fixed the next day) |
| Mon Dec 14 | 7,446 | 24 | 24 | 0 |
| Tue Dec 15 | 7,444 | 25 | 25 | 0 |
| Wed Dec 16 | 7,438 | 38 | 38 | 0 |

- **Before the fix, about half the flagged ghosts were false.** Those trips had run, but the bus kept reporting its previous trip's ID. Since the fix, all 87 ghosts flagged on three weekdays were real: 0.3–0.5% of bus trips.
- **Most real ghosts were never given a bus.** 71 of those 87 were never assigned a bus in OC Transpo's own trip updates, and they come in runs, like dropped vehicle schedules. On Wed Dec 16, route 10 lost 7 trips between 4:59 and 10:41 p.m. On Mon Dec 14, route 13 lost 5 between 6:14 and 7:41 a.m.
- **Announced cancellations are far more common than ghosts:** 128–235 a day, against 24–38 ghosts on the same weekdays.
- **It still misses a few.** On Mon Dec 14 a late bus whose trip IDs ran two trips behind made 2 route 93 trips that most likely never ran look run (see [Limitations](#limitations)).

### First days (Dec 4–6, 2026, on the laptop)

From [`docs/TRACKING.md`](docs/TRACKING.md).

- **Route 41, Friday 11:05 p.m. to St-Laurent:** never in either live feed (not even as cancelled), and no bus covered it under another trip ID; riders waited an hour between buses.
- **One vehicle's schedule from 3:52 p.m. on Saturday (block `25-07`):** none of its trips was seen: four on route 39 (3:52–5:32 p.m.), two on route 38 (5:55 and 6:30 p.m.) and the evening's route 25 trips. Route 39 buses toward Place d'Orléans came every 60 minutes instead of 30.
- **Route 10, Sunday 2:10 p.m. to Main:** never in either live feed, and every other route 10 bus that afternoon is accounted for; riders toward Main had 1:40 and 2:40 p.m. instead of every 30 minutes.
- **Known false alarms:** twice on Saturday a bus ran a trip while reporting another trip's ID (route 53 at 1:05 p.m.; route 6 at 7:16 p.m., where bus 6621 kept its 6:02 p.m. trip's ID until 8:12 p.m., the exact end of the trip it was really running); both were documented as limitations. Route 6 is the pattern the arrival check (Dec 11) was later built for; route 53 isn't caught by it, because that bus's last report was 1.96 km from the trip's end. On Sunday a route 10 bus ran planned trips under new trip IDs that the app didn't connect to them, because two route 10 trips leave at the same minute (2:40 p.m. to Main became a false ghost). That one is fixed: an added trip now matches the only planned trip no other bus is running.

## Limitations

- **A late bus reporting an earlier trip's ID can make a dropped trip look run.** Nothing in either feed tells it apart: on Mon Dec 14, 2 route 93 trips were most likely missed this way.
- **A bus that switches its trip ID while standing at the stop passes the arrival check.** The check looks at one position at a time. A stricter "first stop, then last stop" check is the planned fix.
- **A bus that reports nothing during a trip can't be told from a ghost.** If it first reports at the last stop, the trip stays a ghost. There were 3 such cases on Dec 15–16, all checked: each bus first appeared at the last stop after the trip's scheduled end.
- **No verdict without a working feed.** Trips that run during an outage of OC Transpo's feed (HTTP 400 for 3½ minutes on Dec 11), or before the app's first start, are shown as "not judged", never as ghosts.
- **Short turns count as completed**, and a trip seen before an outage stays `TRACKED`.
- **Buses only.** The live feeds have no trains.
- **Raw observations are kept for 7 days**, so a ghost can be re-checked by hand only within a week. The verdicts are kept forever.

## Measured so far

From [`docs/NOTES.md`](docs/NOTES.md), [`docs/TRACKING.md`](docs/TRACKING.md), [`docs/API.md`](docs/API.md) and [`docs/DEPLOYMENT.md`](docs/DEPLOYMENT.md). On the laptop unless the row says **server**; only numbers actually measured.

| What | Rows | Time |
|---|---|---|
| Parse all of `stop_times.txt` into Java records (no database) | 2,901,867 | ~2.2 s |
| Insert routes one row at a time, a new connection and commit per row | 178 | ~1.7 s (~9.4 ms/row) |
| Insert agency, routes and stops one row at a time inside one transaction | 6,021 | ~3.5 s (~0.59 ms/row) |
| Insert shape points with `batchUpdate` (1,000 rows per batch) | 874,720 | ~14.4 s (~0.016 ms/row) |
| Same, with the PostgreSQL driver's `reWriteBatchedInserts=true` | 874,720 | ~9.4 s (~0.011 ms/row) |
| Insert stop times with `batchUpdate` | 2,901,867 | ~33–40 s |
| Load stop times with PostgreSQL `COPY` instead | 2,901,867 | **~25–31 s** |
| Load stop times with plain JPA `saveAll` (measured on 100,000 rows, then estimated) | 2,901,867 | ~1 hour (estimate, likely high) |
| Same, with JPA tuned (no `SELECT` before each `INSERT`, Hibernate batching on) | 2,901,867 | **70.6 s** |
| **Load the whole schedule** (clear with `TRUNCATE`, then every table, one transaction; `COPY` for stop times) | 3,856,963 | **~38–45 s** |
| Download the newer schedule (~50 MB zip) and load it straight from the zip | 5,402,962 | 60.8 s (4.4 s download + 56.4 s load; one run) |
| Download again, same SHA-256, import skipped | – | 5.4 s (one run) |
| List one day's planned trips with start, end and last stop (a Sunday, from 4.4 million stop times) | 4,515 trips | 0.18 s (`EXPLAIN ANALYZE`, one run) |
| Plan a whole weekday into `trip_statuses` (calendar, trip query, batch insert), inside the app | 7,438 bus trips | 0.16–0.3 s |
| Poll both live feeds every 30 s for 1 h 42 min (download, decode, save) | 199 polls per feed | 199/199 succeeded each; 143–660 ms per feed |
| Decide every unfinished trip (copy sightings, read facts, apply rules, save changes), every 30 s | ~8,740 trips | **45–57 ms** per run; 545 ms for the first run after a restart (12 h of catch-up) |
| Same, before the route + start-time index | ~9,000 trips | 183–264 ms; 12.5 s for the first run |
| API: one route's trips with a status (`/api/trips?date=…&route=39&status=MISSING`) | 59 trips (17 kB) | 13 ms |
| API: a whole day's counts per route (`/api/stats`, Saturday / Friday) | 72 / 167 routes | 70 ms / 14 ms |
| API: every live bus as GeoJSON (`/api/vehicles/live`, Saturday 10:29 p.m.) | 167 buses (47 kB) | 78 ms |
| Map: the day's missing trips, every 30 s (`/api/trips?status=MISSING`, Sunday 2:20 p.m.) | 1,439 trips | 420 kB as plain JSON → **25 kB** gzipped |
| Map: every live bus (`/api/vehicles/live`, Sunday 2:28 p.m.) | about 240 buses | 67 kB → **9.5 kB** gzipped |
| Map: one whole refresh (the 5 requests before the route table was added) | – | about 490 kB → **about 36 kB** |
| Clear the old schedule first with `DELETE` (all tables full) | 3,856,963 | 247 s (243 s of it in one table) |
| Clear it with one `TRUNCATE` instead | 3,856,963 | 0.02 s |
| **Server:** first schedule import on the 2-vCPU VM | 3,490,913 stop times | 117 s (laptop: 38.5 s) |
| **Server:** decide every unfinished trip of yesterday and today, arrival check included, every 30 s | – | about 0.1–0.8 s per run (Dec 12–14) |
| **Server:** delete one weekday of raw observations at night | 1.63–1.67 million | 54–83 s |
| **Server:** raw observations kept for 7 days (whole database 2.5 GB) | about 1.7 million a day | 1.19 GB of trip updates + 0.47 GB of positions |
| **Server:** memory while running 24/7 (`docker stats`, Dec 17) | – | app 1.13 GiB of its 1.5 GiB limit; database 290 MiB |

Wrapping the load in one transaction made row-by-row inserts about 16 times faster per row, and batching went much further (shape points in 9.4 s instead of an estimated 8.6 minutes). Clearing the old schedule turned out to matter as much as loading the new one: `DELETE FROM stops` took 243 s, because each deleted stop made PostgreSQL scan the 2.9 million `stop_times` rows for references; one `TRUNCATE` takes 0.02 s. Plain JPA `saveAll` ran **200,000 SQL statements for 100,000 rows** (a `SELECT` before every `INSERT`, and no batching); fixing both cut that to 100 statements, but tuned JPA still took about twice `batchUpdate` and 2.5 times `COPY` on the full table, so the loader uses `COPY` for `stop_times`.

## Roadmap

- [x] Setup: Spring Boot, PostgreSQL + PostGIS in Docker, Flyway
- [x] Study the OC Transpo GTFS static data ([`docs/NOTES.md`](docs/NOTES.md))
- [x] Database schema and indexes ([`docs/DATABASE.md`](docs/DATABASE.md))
- [x] Static schedule loader: downloads OC Transpo's zip itself every 6 hours, reloads only when it changed, in one transaction, with every attempt recorded
- [x] Today's planned service: calendar rules tested on the real calendar, real clock times (overnight trips, daylight-saving days), a `SCHEDULED` row per bus trip for yesterday and today, refreshed every 15 minutes
- [x] Trip status rules: state diagram and worked examples ([`docs/STATE_ENGINE.md`](docs/STATE_ENGINE.md)), one pure method with a test per example, thresholds in `application.yaml`
- [x] Mid-day schedule change: a day switches to a newly imported schedule from the moment it became active, without fake ghosts from changed trip IDs
- [x] CI: GitHub Actions runs all tests on every push (Testcontainers included; no API key needed), with a JaCoCo coverage report and a status badge
- [x] Realtime poller: both feeds polled every 30 seconds and saved, every attempt logged, feed health worked out from the poll log; 199/199 successful polls per feed in a 1 h 42 min run, 99.0% of live trips matched to the plan
- [x] Trip status runner: the rules applied to every unfinished trip every 30 seconds on live data, tuned with real accusations checked by hand; first real ghost buses found ([`docs/TRACKING.md`](docs/TRACKING.md))
- [x] REST API: feed health, trips by route and status, counts per route, live buses as GeoJSON ([`docs/API.md`](docs/API.md))
- [x] Live map: buses coloured by trip status, feed-health banner, counts per route, ghost / vanished / late / not-judged trips with a route filter
- [x] Match added trips when two planned trips share a route and start time (route 10, Dec 6): count only the trips no other bus is running; 250 automated tests
- [x] Deployment: a Docker image and Docker Compose with HTTPS (Caddy) on a Google Cloud VM, live since Dec 7, 2026; raw observations older than 7 days deleted every night ([`docs/DEPLOYMENT.md`](docs/DEPLOYMENT.md))
- [x] Stale trip IDs: a trip counts as run when its assigned bus reaches the last stop; every ghost flagged on three checked weekdays was real (before: about half); 283 automated tests
- [ ] A stricter "first stop, then last stop" check for buses with stale trip IDs (route 93, Dec 14)
- [ ] Group ghosts by dropped vehicle schedule (block) on the map

## Data and attribution

Schedule and realtime data: [OC Transpo open data](https://www.octranspo.com/en/plan-your-trip/travel-tools/developers), used under OC Transpo's developer terms. Map tiles and map data: © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors. This project isn't affiliated with or endorsed by OC Transpo or the City of Ottawa.