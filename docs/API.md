# REST API

Four read-only endpoints that the live map (Milestone 8) and anyone curious can call. All return JSON; the app listens on port 8080. Every request below is in `http/ghostbus-api.http` (IntelliJ HTTP client). Built Dec 5, 2026 (Milestone 7); all numbers are measured on live data that evening.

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

- `healthy` uses the same rule as the state engine (newest feed of each type at most 3 minutes old, both feeds). While it's `false`, no new `GHOST` or `VANISHED` verdicts are made, and the map should say so.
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

- **Coordinates are `[longitude, latitude]`** (GeoJSON order), the reverse of Leaflet's `L.marker([lat, lon])`. `L.geoJSON(data)` reads them correctly; hand-written markers must swap them.
- "Live" = the buses of the newest saved vehicle feed (`received_at = MAX(received_at)`, served by the V3 index). `receivedAt` says how old that snapshot is (e.g. after the app was off).
- The trip's status comes from `trip_statuses` through a `LEFT JOIN`; a bus whose trip isn't planned that day keeps its position with `status: null` and the feed's route.
- Live, Dec 5 at 10:29 p.m.: **167 buses** (same as SQL, none without a position), snapshot 21 s old, longitudes −75.93 to −75.45 and latitudes 45.25 to 45.48 (all Ottawa), 47 kB in 78 ms. Statuses: `TRACKED` 149, `null` 6, `CANCELLED` 5, `DUE` 3, `SCHEDULED` 2, `COMPLETED` 2.

## What the map has to handle (found on live data)

| Case | Seen | What to show |
| --- | --- | --- |
| `MISSING` mostly means "not watched" | 1,396 of Saturday's 4,723 trips, mostly before the app's first start at 12:16 p.m.; 5,580 of Friday's 7,438 | Don't present `MISSING` as missing buses; label trips from before the app was watching (later: a "not watched" flag) |
| A bus on a trip marked `CANCELLED` | 5 of 167 buses at 10:29 p.m. (routes 168, 58, 14, 12, 41; two of them moving) | A cancelled trip that runs anyway stays `CANCELLED` (known limitation); draw these buses differently rather than hide them |
| `status: null` | 6 buses: one added trip (route 35, `-1417920419`) and five on routes 404, 405 and 406 with schedule-like trip IDs (`23162100`, `11517100`, `8866100`, `28742100`, `23203100`). Why those five have no planned row that day is **to confirm** | Show as "unplanned trip" |
| `SCHEDULED` / `DUE` on a moving bus | 2 and 3 buses | The runner copies sightings every 30 s, so a bus that just started reporting can be one run behind; not an error |
| An old snapshot | `receivedAt` far in the past after an outage | Grey out the buses and show the feed-health banner |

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