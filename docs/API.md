# REST API

Four read-only endpoints that the live map and anyone curious can call. All return JSON; the app listens on port 8080. Every request below is in `http/ghostbus-api.http` (IntelliJ HTTP client). Built Dec 5, 2026 (Milestone 7); the map that uses them was built Dec 6 (Milestone 8). All numbers are measured on live data.

## Endpoints

| Endpoint | Parameters (all optional) | Returns |
| --- | --- | --- |
| `GET /api/feed/health` | – | Whether both live feeds are healthy, since when, and each feed's newest download |
| `GET /api/trips` | `date` (`2026-12-05`), `route` (`39`), `status` (`GHOST`) | One service day's trips with their status, in start order |
| `GET /api/stats` | `date` | Trips per status for the day and for each route, most ghosts first |
| `GET /api/vehicles/live` | – | Every bus in the newest vehicle feed, as a GeoJSON `FeatureCollection` |

### Conventions

- **Times** are UTC in ISO-8601 (`2026-12-05T20:52:00Z` = 3:52 p.m. in Ottawa).
- **Dates** are service dates: a trip at 12:40 a.m. Sunday that belongs to Saturday's service is under Saturday. Without `date`, "today" means today **in Ottawa** (`ghostbus.time-zone`), so at 9:30 p.m. Saturday, when UTC is already Sunday, `/api/trips` still lists Saturday.
- **Routes** are `route_short_name`, the number on the bus (`39`, `E1`).
- **Statuses** are the eight `TripStatus` names in capitals: `SCHEDULED`, `DUE`, `TRACKED`, `CANCELLED`, `MISSING`, `GHOST`, `VANISHED`, `COMPLETED` (see `docs/STATE_ENGINE.md`).
- **Bad parameters** (`status=BANANA`, `date=05/12/2026`) get `400 Bad Request` with Spring's default error JSON (`"status": 400, "error": "Bad Request", "path": "/api/trips"`).
- **Compression:** responses over 2 kB are sent gzipped when the client accepts it (`server.compression.enabled: true`, added Dec 6). Smaller answers (feed health, an empty ghost list) are sent as they are.

### `GET /api/feed/health`

```json
{
  "checkedAt": "2026-12-06T02:06:05.343828Z",
  "healthy": true,
  "healthySince": "2026-12-06T00:04:26.273147Z",
  "vehiclePositions": { "lastSuccessfulPollAt": "2026-12-06T02:06:04.411744Z", "builtAt": "2026-12-06T02:05:58Z", "ageSeconds": 7, "entityCount": 200 },
  "tripUpdates":      { "lastSuccessfulPollAt": "2026-12-06T02:06:04.770731Z", "builtAt": "2026-12-06T02:05:32Z", "ageSeconds": 33, "entityCount": 313 }
}
```

- `healthy` uses the same rule as the state engine (newest feed of each type at most 3 minutes old, both feeds). While it's `false`, no new `GHOST` or `VANISHED` verdicts are made, and the map says so.
- `builtAt` is OC Transpo's own feed timestamp; `ageSeconds` = `checkedAt − builtAt`. A feed's value is `null` if it was never downloaded.
- Live check, Dec 5 at 9:06 p.m.: the values matched `feed_polls` to the microsecond.

### `GET /api/trips?date=&route=&status=`

`GET /api/trips?status=GHOST` on Dec 5 at 9:23 p.m.:

```json
{
  "date": "2026-12-05", "route": null, "status": "GHOST", "count": 3,
  "trips": [
    { "tripId": "21277100", "route": "6", "headsign": "Rockcliffe",
      "scheduledStart": "2026-12-06T00:16:00Z", "scheduledEnd": "2026-12-06T01:12:00Z",
      "status": "GHOST", "statusChangedAt": "2026-12-06T01:12:04.695263Z",
      "firstSeenAt": null, "lastSeenAt": null, "vehicleId": null, "lastSeenStop": 1, "lastStop": 61 },
    "…"
  ]
}
```

- Every combination of filters is one SQL statement: `(CAST(:route AS TEXT) IS NULL OR route_short_name = :route)`, where the `CAST` tells PostgreSQL the type of a parameter that may be `NULL`.
- Route 39's 59 `MISSING` trips on Dec 5 came back in 13 ms (17 kB).
- The largest list the map asks for is `?status=MISSING`: 1,439 trips on Dec 6 at 2:20 p.m., **420 kB** as plain JSON (about 292 bytes per trip), **25 kB** gzipped.

### `GET /api/stats?date=`

```json
{
  "date": "2026-12-05",
  "totals": { "SCHEDULED": 397, "DUE": 3, "TRACKED": 239, "CANCELLED": 37, "MISSING": 1396, "GHOST": 3, "VANISHED": 1, "COMPLETED": 2647 },
  "routes": [
    { "route": "25", "trips": 78,  "counts": { "SCHEDULED": 13, "DUE": 0, "TRACKED": 3, "CANCELLED": 0, "MISSING": 23, "GHOST": 2, "VANISHED": 0, "COMPLETED": 37 } },
    { "route": "6",  "trips": 148, "counts": { "…": 0, "GHOST": 1 } },
    "…"
  ]
}
```

- Every status is always present (0 when none), in routes and totals.
- Order: most ghosts first; ties in route-number order (shorter names first, then text: `6`, `25`, `39`, `E1`, `105`).
- The brief named it `/api/stats/today`; it takes an optional `date` instead (default today in Ottawa), so yesterday can be checked after midnight.
- Live, Dec 5 at 10:22 p.m.: the totals add up to exactly the 4,723 Saturday trips planned and match SQL; 72 routes, 10 kB, 70 ms. Friday (`?date=2026-12-04`): 7,438 trips, 167 routes, 23 kB, 14 ms.

### `GET /api/vehicles/live`

```json
{
  "type": "FeatureCollection",
  "receivedAt": "2026-12-06T03:29:06.610345Z",
  "features": [
    { "type": "Feature",
      "geometry": { "type": "Point", "coordinates": [-75.59078979492188, 45.4212532043457] },
      "properties": { "vehicleId": "2106", "route": "25", "tripId": "28299100", "headsign": "Millennium",
        "status": "TRACKED", "bearing": 64.0, "speedMps": 21.904959, "reportedAt": "2026-12-06T03:27:52Z" } },
    "…"
  ]
}
```

- **Coordinates are `[longitude, latitude]`** (GeoJSON order), the reverse of Leaflet's `L.marker([lat, lon])`. `L.geoJSON(data)` and `L.GeoJSON.coordsToLatLng` read them correctly; hand-written markers must swap them.
- "Live" = the buses of the newest saved vehicle feed (`received_at = MAX(received_at)`, served by the V3 index). `receivedAt` says how old that snapshot is (e.g. after the app was off).
- The trip's status comes from `trip_statuses` through a `LEFT JOIN` on the trip ID; a bus whose trip isn't planned that day keeps its position with `status: null` and the feed's route.
- Live, Dec 5 at 10:29 p.m.: **167 buses** (same as SQL, none without a position), snapshot 21 s old, longitudes −75.93 to −75.45 and latitudes 45.25 to 45.48 (all Ottawa), 47 kB in 78 ms. Statuses: `TRACKED` 149, `null` 6, `CANCELLED` 5, `DUE` 3, `SCHEDULED` 2, `COMPLETED` 2.
- Dec 6 at 2:28 p.m.: about 240 buses, 67 kB as plain JSON, **9.5 kB** gzipped.

## The live map (`/`)

One page (`src/main/resources/static/index.html`, `map.css`, `map.js`; Leaflet 1.9.4 and OpenStreetMap tiles, no build step) that Spring Boot serves at `http://localhost:8080/`. It shows the live buses, whether the feed can be trusted, today's counts per route and the trips that didn't run as planned.

### What it asks for

Every refresh sends six requests at once (`Promise.all`): `/api/vehicles/live`, `/api/feed/health`, `/api/trips?status=GHOST`, `?status=VANISHED`, `?status=MISSING` and `/api/stats`. The next refresh starts 30 s after the previous one finished (fixed delay, like the poller), so a slow answer never overlaps the next. If any request fails, the page keeps what it last showed and says the app can't be reached.

| Request (Dec 6, about 2:30 p.m.) | Plain JSON | Sent (gzip) |
| --- | --- | --- |
| `/api/trips?status=MISSING` (1,439 trips) | 420 kB | **25 kB** |
| `/api/vehicles/live` (about 240 buses) | 67 kB | **9.5 kB** |
| `/api/feed/health`, `?status=GHOST`, `?status=VANISHED` | 72–383 B | not compressed (under 2 kB) |
| **One whole refresh** (the 5 requests above, before `/api/stats` was added) | about 490 kB | **about 36 kB** |
| `/api/stats` (added with the route table; not measured in the browser yet) | about 10 kB on Dec 5 | – |

### What's on the screen

| Part | Reads | Shows |
| --- | --- | --- |
| Bus dots + legend | `/api/vehicles/live` | Blue: running a planned trip. Pale blue: trip already `COMPLETED`, bus still reporting it. White with a red ring: on a trip marked `CANCELLED`. Grey: unplanned trip (`status: null`). One dot per bus, moved in place, so an open popup stays open. The legend counts each kind and gives the snapshot time |
| Banner | `/api/feed/health` | Green "Live. Feeds healthy since 2:03:03 p.m.; only trips starting after that can newly become ghosts." Amber when a feed is unhealthy. Red, with every dot greyed, when the bus positions are over 3 min old (`vehiclePositions.ageSeconds > 180`) or the app can't be reached |
| Day summary + route table | `/api/stats` | "4,063 bus trips planned: 0 ghosts, 0 vanished, 22 announced cancelled." The 10 routes with the most ghost, then vanished, then cancelled trips; clicking a route filters the lists below, clicking it again shows all |
| Trip lists + route filter | `/api/trips?status=…` | Ghosts; vanished; "late, not seen yet" (`MISSING`, scheduled end still ahead); "not judged" (`MISSING`, scheduled end passed), closed by default |

- **"Now" comes from the server.** The late / not-judged split uses `checkedAt` and the old-positions check uses `ageSeconds`, both from `/api/feed/health`, so a PC with a wrong clock can't change what the map says.
- **Text is never read as HTML.** Every headsign, route and time is written with `textContent`.

### Live checks (Sun Dec 6, 2026)

| Check | Page | SQL |
| --- | --- | --- |
| Buses in the newest snapshot, 1:45:10 p.m. | 239 | 239 |
| Unplanned buses, 2:00:21 p.m. | 4 | 4 (routes 7, 10, 24, 404; none of the trip IDs is in the schedule) |
| Healthy since, 1:57 p.m. | 1:34:35 p.m. | `healthySince` 18:34:35Z |
| App stopped | Red banner and grey dots within 30 s | – |
| App restarted | Green again from the first poll (2:03:03 p.m.) | – |
| Ghosts / vanished / late / not judged, 2:17:30 p.m. | 0 / 0 / 2 / 1,437 | 0 / 0 / 2 / 1,437 |
| Trips planned / cancelled, 2:56 p.m. | 4,063 / 22 | 4,063 / 22 |
| Route table (top 10) | 6, 20, 7, 61, 39, 51, 62, 85, 87, 88 | same rows and order |

## What the map has to handle (found on live data), and how it does

| Case | Seen | How the map shows it |
| --- | --- | --- |
| `MISSING` mostly means "not watched" | 1,396 of Saturday's 4,723 trips, mostly before the app's first start at 12:16 p.m.; 5,580 of Friday's 7,438; 1,439 on Sunday Dec 6 at 2:17 p.m. (the app was off from 12:14 a.m. to 1:34 p.m., then restarted while the map was being built) | Split at the scheduled end: "late, not seen yet" while the trip could still run (2 at 2:17 p.m.), "not judged" afterwards (1,437), closed by default. After the end, the rules only leave a trip `MISSING` when the feed wasn't healthy the whole time; a trip that ended in the last 30 s can show as "not judged" for one runner pass before it becomes `GHOST` |
| A bus on a trip marked `CANCELLED` | 5 of 167 buses on Dec 5 at 10:29 p.m. (routes 168, 58, 14, 12, 41; two of them moving); 1 of 247 on Dec 6 at 2:55 p.m. | White dot with a red ring and the popup note "This trip was announced as cancelled, but this bus is reporting it." A cancelled trip that runs anyway stays `CANCELLED` (known limitation) |
| `status: null` | 6 buses on Dec 5 (one added trip, and five on routes 404–406 with schedule-like trip IDs: why those have no planned row is **to confirm**); 4 on Dec 6 at 2:00 p.m., all on trip IDs that aren't in the schedule (three negative IDs, and `2000000202` on route 7) | Grey dot, "Unplanned trip", popup "No trip with this ID is planned today." |
| A bus on an added trip that runs a planned trip | Dec 6: bus 2227 ran route 10's 1:40 p.m. trip to Hurdman as added trip `-104914678` | Grey, because the map joins buses to trips by trip ID. The runner matches such a sighting to the planned trip (`mergeAddedTripSightings`, since the evening of Dec 6 also when two planned trips share the start), but the map still draws the bus grey |
| `SCHEDULED` / `DUE` on a moving bus | 2 and 3 buses on Dec 5; 3 and 2 on Dec 6 at 1:45 p.m. | Blue like a running bus, with the popup note "Just started reporting; the status catches up within 30 s." (The runner copies sightings every 30 s, so it can be one run behind.) |
| An old snapshot | `receivedAt` far in the past after an outage or restart | Red banner "Bus positions are N min old" or "Can't reach the app", and every dot greyed (one CSS class on the map's marker layer) |

## Design decisions

| Question | Decision | Why |
| --- | --- | --- |
| What does an endpoint return? | Its own response records (`TripListResponse`, `StatsResponse`, …), never database rows or engine classes | The map's JSON stays stable when a column or an internal record changes; the field names are chosen for the reader (`route`, not `route_short_name`) |
| Where do the API's queries live? | Read-only repositories in the `api` package (`TripSearchRepository`, `StatsRepository`, `LiveVehicleRepository`) | They read `trip_statuses` for display; the runner's repositories read and write it for decisions, with different columns and rules |
| How does a controller know "now"? | An injected `Clock` bean (`ClockConfig`, `Clock.systemUTC()`) | Controller tests run at a fixed moment (9:30 p.m. Saturday = 2:30 a.m. Sunday UTC) and prove that "today" is Ottawa's date |
| How are the controllers tested? | `@WebMvcTest` with `@MockitoBean` repositories and `MockMvcTester` JSON checks; the SQL separately with Testcontainers; the JSON-shaping logic (stats grouping, GeoJSON) in plain JUnit | Controller tests need no database or Docker; each layer is tested where its bugs would be |
| One SQL per filter combination? | No: one statement with `(:param IS NULL OR column = :param)` | Eight combinations without building SQL strings; the parameters are always bound, so a route can't break the query |
| Counts per route: SQL or Java? | `GROUP BY route, status` in SQL, then a pure Java method turns the rows into one entry per route | SQL does the counting over thousands of rows; Java fills in the zeros and the order, and that part is unit-tested without a database |
| Vehicles as plain JSON or GeoJSON? | GeoJSON | Leaflet draws it with `L.geoJSON(data)`; geojson.io and other tools open it too |
| Pagination? | None yet | A whole Friday of trips (`/api/trips?date=2026-12-04`, 7,438 trips) is the largest response; the map asks for filtered lists |
| The map downloads the full `MISSING` list every 30 s (added Dec 6) | Keep the list, turn on gzip | Measured first: 420 kB per refresh for 1,439 trips (Friday's 5,580 would be about 1.6 MB). One setting cut it to 25 kB, with no new endpoint and no slower refresh. A count-only option stays open if busier days need it |
| The map's page: framework or plain files? (Dec 6) | Plain HTML, CSS and JavaScript in `static/`, Leaflet from a CDN with `integrity` hashes | Spring Boot serves the folder with no code; nothing to build or install. The JavaScript is checked by hand against SQL; a Java test (`MapPageTest`) checks the page is served with the tile attribution and the "not affiliated" note |
| Which clock does the map use? (Dec 6) | The server's (`checkedAt`, `ageSeconds` from `/api/feed/health`) | The same moment the API used; a wrong PC clock can't grey out the map or move trips between "late" and "not judged" |

## Interview Q&A: the API

**How is the API structured?**
Four small controllers, one per endpoint, in an `api` package. Each returns its own response records, never database rows, so the JSON stays stable if the schema changes. The queries live in read-only repositories next to the controllers. Logic that shapes the JSON, like grouping counts per route or building GeoJSON, is a pure static method with plain unit tests.

**How did you test the controllers without a database?**
With Spring's `@WebMvcTest`, which starts only the web layer. The repositories are replaced by Mockito fakes, and `MockMvcTester` checks the status and the JSON. The SQL is tested separately against a real PostgreSQL with Testcontainers. A fixed `Clock` lets a test run at 9:30 p.m. on a Saturday, which is already Sunday in UTC, and prove that "today" means Saturday in Ottawa.

**How do you handle optional filters?**
One SQL statement for all combinations: each condition is "the parameter is null, or the column equals it". PostgreSQL needs to know the type of a parameter that might be `NULL`, so the null check casts it to text. Values are always sent as bound parameters, so a route like `39'; DROP TABLE` is just a route that matches nothing.

**What happens with bad input?**
Spring converts query parameters to the method's types before the method runs: an unknown status can't become a `TripStatus`, and a date has to be `yyyy-MM-dd`. Either failure is a 400 without any code of mine, and controller tests check both.

**What did building the API teach you about the rest of the app?**
The first live call to the ghost list showed only the evening's ghosts. All of the afternoon's had changed to `MISSING` at the same second, right after a restart. The rules recompute unfinished trips every 30 seconds, and their ghost condition meant "healthy since the start, until now", so any outage undid them. I changed the rule so a verdict reached while the feed was watched is kept, and verified it with a 21-minute outage. Calling the trip list also showed that one "ghost" was really a bus reporting the wrong trip ID.

**Why GeoJSON for the live buses, and what's the trap?**
Leaflet can draw a GeoJSON `FeatureCollection` directly, and every GIS tool reads it. The trap is coordinate order: GeoJSON is longitude first, while people and Leaflet's markers use latitude first. Swapped, Ottawa's buses end up near Antarctica, so one unit test exists only to check the order.

## Interview Q&A: the map

**What's on the map, in 30 seconds?**
Every OC Transpo bus in the live feed, refreshed every 30 seconds and coloured by what its trip's status says: running, finished, on a cancelled trip, or not in today's schedule. A strip at the top says whether the feed can be trusted right now. The panel gives today's numbers per route and lists the trips that didn't run as planned: ghosts, vanished buses, late trips that may still come, and trips the app couldn't judge.

**How does the map avoid misleading people?**
It never shows more certainty than the data has. Trips the app didn't watch from start to end are labelled "not judged" instead of "missing"; on Dec 6 that was 1,437 trips against 2 really late ones. When the positions are more than 3 minutes old, or the app can't be reached, the banner turns red and every bus turns grey, and the age is measured on the server, not by the visitor's clock.

**Why did you turn on compression, and how did you decide?**
I measured first. The map downloads the full list of missing trips every 30 seconds, and on Dec 6 that was 420 kB for 1,439 trips, about 50 MB an hour for one open browser. JSON with the same field names repeated thousands of times compresses well, so one setting (`server.compression.enabled`) brought it to 25 kB and the bus positions from 67 kB to 9.5 kB, without a new endpoint or a slower refresh.

**Why plain JavaScript and no framework?**
The script is about 340 lines for a map, a banner, a table and a few lists, refreshed every 30 seconds. Plain files in Spring Boot's `static/` folder need no build step and no second toolchain, and every number on the page was checked against SQL on live data.