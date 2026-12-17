# Trip state engine: states and rules

The state engine decides each planned trip's status (`trip_statuses.status`) from the schedule, what the live feed has shown, the feed's health and the current time. The rules live in one pure method: no database, no Spring, no system clock. That makes every rule testable with made-up values.

## What the engine knows about one trip

| Input | Meaning | Example: trip `34669010` (route 75, service day Sun Nov 29) |
| --- | --- | --- |
| Current status | The trip's status after the previous run | `SCHEDULED` |
| Scheduled start / end | Copied from `trip_statuses` | Mon Nov 30, 12:01 a.m. / 1:03 a.m. EST |
| Last stop sequence | The trip's final stop, from the schedule | `40` (made up) |
| First seen at | When a bus first reported this trip in the vehicle-positions feed; empty if never seen. Since Dec 11 it can also be when the bus named for the trip reached its last stop while still reporting another trip's ID (see Arrival sightings) | `null` |
| Last seen at | When a bus last reported this trip in the vehicle-positions feed (the bus's own timestamp, or the time we received it if the feed sent none); empty if never seen | `null` |
| Last seen stop sequence | The highest **next stop** the trip-updates feed reported for this trip while a bus was assigned (`stop_sequence` of its first stop prediction); may be empty | `null` |
| Bus next seen at | When the same bus was first seen on a later trip (it kept reporting that trip after its last report on this one); empty if not | `null` |
| Cancelled | The latest trip update says `CANCELED` | `false` |
| Feed healthy since | When the feed last became healthy; empty if it's unhealthy now | 11:00 p.m. |
| Now | The time of this run (passed in, never read from the clock) | 12:12 a.m. |

## Limits (configurable)

| Limit | First value | Used for |
| --- | --- | --- |
| Grace period | 10 min | `DUE` → `MISSING` |
| Quiet time | 15 min | A tracked trip not seen for this long has stopped (completed or vanished) |
| Near-end stops | 3 (was 2 until Dec 5) | "Near the end" = last seen stop ≥ last stop sequence − 3 |

Tuned on real data (Dec 5): the trip-updates feed stops moving the next stop a few stops before the terminal; buses reported "3 stops from the end" were 32 m, 158 m and 964 m from their final stop. The worked examples below still use 2 (the unit tests build their own limits).

## Rules, checked in order (the first match wins)

1. **Status is `CANCELLED` or `COMPLETED`** → unchanged (final states).
2. **Cancelled in the feed** → `CANCELLED`.
3. **Seen at least once:**
    - seen within the quiet time → `TRACKED`
    - else near the end, or either stop sequence unknown → `COMPLETED`
    - else, if the same bus was seen on another trip within the quiet time after its last sighting → `COMPLETED` (it moved on)
    - else, if the trip is **already `VANISHED`**, or the feed has been healthy since the trip was **first** seen (we watched the whole trip without a break) → `VANISHED`
    - else → `TRACKED` (seen running; how it ended is unknown)
4. **Never seen:**
    - before the scheduled start → `SCHEDULED`
    - before start + grace period → `DUE`
    - before the scheduled end → `MISSING`
    - if the trip is **already `GHOST`**, or the feed has been healthy since the scheduled start → `GHOST`
    - else → `MISSING` (we can't tell)

## Diagram

```mermaid
stateDiagram-v2
    [*] --> SCHEDULED : planner creates the row
    SCHEDULED --> DUE : start passed
    DUE --> MISSING : grace period passed
    MISSING --> GHOST : end passed, feed healthy since start

    SCHEDULED --> TRACKED : seen
    DUE --> TRACKED : seen
    MISSING --> TRACKED : seen (late)
    GHOST --> TRACKED : seen (very late)
    VANISHED --> TRACKED : seen again

    TRACKED --> COMPLETED : quiet 15 min, near the end or bus on its next trip
    TRACKED --> VANISHED : quiet 15 min, far from the end, feed healthy since first seen

    SCHEDULED --> CANCELLED : CANCELED in feed
    DUE --> CANCELLED : CANCELED in feed
    MISSING --> CANCELLED : CANCELED in feed
    GHOST --> CANCELLED : CANCELED in feed
    TRACKED --> CANCELLED : CANCELED in feed
    VANISHED --> CANCELLED : CANCELED in feed

    CANCELLED --> [*]
    COMPLETED --> [*]
```

The rules are worked out from the facts on every run, so a trip doesn't have to pass through each state. If the app was off for an hour, a `SCHEDULED` trip can become `GHOST` in one run. Once a trip is `GHOST` or `VANISHED`, only a sighting (→ `TRACKED`) or a cancellation (→ `CANCELLED`) moves it; a later feed outage doesn't (since Dec 5, see design decisions).

## Three principles behind the rules

- **A sighting beats a guess.** `DUE`, `MISSING`, `GHOST` and `VANISHED` are conclusions drawn from *not* seeing a bus. A real sighting overrides them and the trip becomes `TRACKED`.
- **Only accuse with a healthy feed, and keep an accusation made that way.** `GHOST` and `VANISHED` blame OC Transpo, so they need the feed to have been healthy for the whole time we were waiting: since the scheduled start (`GHOST`) or since the trip was first seen (`VANISHED`). Once made, the verdict survives a later outage or restart; only new evidence changes it.
- **When in doubt, don't accuse.** If we can't tell, the trip keeps an honest, non-blaming status (`MISSING`, `TRACKED` or `COMPLETED`).

## Design decisions

| Question | Decision | Why |
| --- | --- | --- |
| Which states are final? | `CANCELLED` and `COMPLETED` | Neither should change again. A cancelled trip drops out of the feed after its time; a completed bus may sit at its last stop and still report the trip. |
| Can a `GHOST` become `TRACKED`? | Yes, if it's seen later | A sighting is evidence; "ghost" was a guess. Today's ghost counts then correct themselves. |
| `TRACKED`, then `CANCELED` in the feed? | `CANCELLED` | It was announced (e.g. a breakdown mid-route), and `VANISHED` means an *unannounced* disappearance. `first_seen_at` still shows it ran partly. `COMPLETED` stays `COMPLETED` (rule 1 comes first). |
| What counts as "near the end"? | Last seen stop ≥ last stop sequence − 2, checked once the trip has been quiet for 15 min (3 since Dec 5, see Limits) | Waiting for quiet avoids calling a bus finished while it's still driving; 2 stops allows for a bus that stops reporting just before the terminal. |
| What pauses while the feed is stale? | Only new `GHOST` and `VANISHED` verdicts | Clock-only moves (`SCHEDULED` → `DUE` → `MISSING`) continue; `MISSING` only means "not seen yet, may still come". The map shows the feed's state in its banner (from `/api/feed/health`) and greys out old bus positions. Sightings and cancellations can't arrive during an outage anyway. |
| Where does "last seen stop" come from? (decided Dec 4) | The trip-updates feed: the `stop_sequence` of a trip's first stop prediction ("next stop"), only from updates that name a bus; the highest value seen is kept | OC Transpo's vehicle positions never send `current_stop_sequence`, so without another source `VANISHED` could never fire. The next stop is already in every trip update with a bus. A bus doesn't drive backwards, so a lower value later (a lagging feed) is ignored. Rejected: PostGIS distance to the final stop (more work; loop routes look finished at their start; kept as an optional later check) and time only (late buses would be accused). |
| Which trips are judged? (decided Dec 4) | Buses only: the planner plans only `route_type = 3` | The live feeds have no O-Train: 0 train trips in either feed on Dec 4. A train trip could only end as `MISSING` or `GHOST`; the first night produced 4 false `GHOST`s on Line 4. |
| A quiet bus far from the end that is soon on another trip? (added Dec 5) | `COMPLETED` | A bus that keeps working didn't vanish. On Dec 5, 3 of the first 4 `VANISHED` buses were reporting their next trip on the same route about 1 min later (two of them 32 m and 158 m from their final stop). "Soon" = within the quiet time after the last sighting, so a bus that reappears hours later doesn't clear a real disappearance. Example 20 and 21. |
| A bus on an added (`NEW`) trip at the time of a planned trip? (added Dec 5) | Counts as a sighting of that planned trip, if it is the only planned trip on that route at that start time and nobody else is running it | OC Transpo sometimes runs a planned trip under a new trip ID. On Dec 5 route 163's 3:00 p.m. trip became a false `GHOST` while a bus ran it as trip `-1104212182`. Matching is done when sightings are copied (`SightingRepository.mergeAddedTripSightings`), not in the rules. **Changed Dec 6:** "the only planned trip" now means the only one that no other bus is running. Route 10 has two planned trips at each :40, one each way; bus 4814 ran one under its own ID and bus 2227 the other as an added trip, which the old count (2) never matched, so the 2:40 p.m. trip to Main became a false `GHOST`. After the change and a restart, all three of bus 2227's added trips (12:40, 1:40, 2:40 p.m.) were matched. Two free trips still mean no match (details in `docs/TRACKING.md`). |
| A trip run while the bus still reports its previous trip's ID? (added Dec 11, changed Dec 12 and 14) | Counts as seen, from an **arrival sighting**: the bus that the trip-updates feed named for the trip reached the trip's last stop (conditions in Arrival sightings below) | On two fully watched weekdays (Dec 8–9), 33 of 70 ghosts were trips like this. The rules themselves didn't change: the sighting fills in `first_seen_at`, and the usual rules then give `TRACKED` and, once quiet, `COMPLETED`. Since the change, every ghost flagged on Dec 14–16 (87) was real when checked. |
| `VANISHED`: healthy since the first or the last sighting? (changed Dec 4) | Since the **first** sighting | The stop number can come from before an outage. On Dec 4 the app was off from 10:25 to 10:55 p.m.; 20 trips kept stop numbers from 10:25 (e.g. route 36 "stop 1 of 34") and were seen again just after the restart, so the old rule (healthy since the last sighting) called them `VANISHED`. 18 of the 20 buses were on their next trip on the same route 1–2 min later: they had finished. Example 19. |
| A `GHOST` or `VANISHED` trip, then an outage or restart? (changed Dec 5, evening) | It keeps its status. Only a sighting (→ `TRACKED`) or a cancellation (→ `CANCELLED`) changes it | The verdict was reached while the feed was watched, and a later break doesn't make it less true. The old conditions meant "healthy since the start **until now**", so every outage undid them: on Dec 5 the app was off from 7:00:02 to 7:04:26 p.m., and the first run afterwards (7:04:25 p.m., feed not healthy yet) turned the afternoon's ghosts (route 39 3:52–5:32 p.m., route 38 5:55 p.m.) back into `MISSING`. After the change, a 21-minute outage (9:34–9:55 p.m.) left that evening's 3 ghosts as they were. Trips that *end* during an outage still stay `MISSING` ("can't tell"). Rejected for now: a history of healthy stretches and the question "healthy throughout this trip?", which would also judge trips after a restart but changes `FeedHealth`, `FeedHealthService` and the rules. Examples 22 and 23. |

## Worked examples (the unit tests)

Trip `34669010`: start 12:01 a.m., end 1:03 a.m., last stop sequence 40 (made up). Feed healthy since 11:00 p.m. unless stated.

| # | Current | Seen (first – last) | Cancelled | Feed healthy since | Now | → New status |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | `SCHEDULED` | never | no | 11:00 p.m. | 11:55 p.m. | `SCHEDULED` |
| 2 | `SCHEDULED` | never | no | 11:00 p.m. | 12:05 a.m. | `DUE` |
| 3 | `DUE` | never | no | 11:00 p.m. | 12:12 a.m. | `MISSING` |
| 4 | `MISSING` | never | no | 11:00 p.m. | 1:05 a.m. | `GHOST` |
| 5 | `MISSING` | never | no | 12:30 a.m. (outage before) | 1:05 a.m. | `MISSING` (can't tell) |
| 6 | `MISSING` | never | no | unhealthy now | 1:05 a.m. | `MISSING` |
| 7 | `SCHEDULED` | never | no | 11:00 p.m. | 2:00 a.m. (app was off) | `GHOST` |
| 8 | `GHOST` | 1:10 a.m., stop 2 | no | 11:00 p.m. | 1:10 a.m. | `TRACKED` (very late) |
| 9 | `TRACKED` | 12:05 – 12:40 a.m., stop 20 | no | 11:00 p.m. | 12:50 a.m. | `TRACKED` (quiet only 10 min) |
| 10 | `TRACKED` | 12:05 – 12:40 a.m., stop 20 | no | 11:00 p.m. | 12:56 a.m. | `VANISHED` |
| 11 | `TRACKED` | 12:05 – 12:40 a.m., stop 20 | no | 12:50 a.m. (outage after sighting) | 12:56 a.m. | `TRACKED` (can't tell) |
| 12 | `VANISHED` | 12:05 – 1:00 a.m., stop 30 | no | 11:00 p.m. | 1:00 a.m. | `TRACKED` (seen again) |
| 13 | `TRACKED` | 12:05 – 1:02 a.m., stop 39 | no | 11:00 p.m. | 1:18 a.m. | `COMPLETED` |
| 14 | `TRACKED` | 12:05 – 1:02 a.m., stop unknown | no | 11:00 p.m. | 1:18 a.m. | `COMPLETED` (don't accuse) |
| 15 | `TRACKED` | 12:05 – 12:40 a.m., stop 20 | yes | 11:00 p.m. | 12:45 a.m. | `CANCELLED` |
| 16 | `COMPLETED` | 12:05 – 1:02 a.m., stop 39 | yes | 11:00 p.m. | 1:20 a.m. | `COMPLETED` (final) |
| 17 | `CANCELLED` | 12:30 a.m., stop 5 | no | 11:00 p.m. | 12:30 a.m. | `CANCELLED` (final) |
| 18 | `SCHEDULED` | never | yes | 11:00 p.m. | 1:05 a.m. | `CANCELLED` (announced, so not a ghost) |
| 19 | `TRACKED` | 12:05 – 12:40 a.m., stop 20 | no | 12:30 a.m. (outage during the trip) | 12:56 a.m. | `TRACKED` (stop number may be stale) |
| 20 | `TRACKED` | 12:05 – 12:40 a.m., stop 20; same bus on another trip from 12:41 a.m. | no | 11:00 p.m. | 12:56 a.m. | `COMPLETED` (it moved on) |
| 21 | `TRACKED` | 12:05 – 12:40 a.m., stop 20; same bus on another trip only from 1:10 a.m. | no | 11:00 p.m. | 1:12 a.m. | `VANISHED` (too late to count) |
| 22 | `GHOST` | never | no | 1:30 a.m. (outage after its end) | 1:35 a.m. | `GHOST` (verdict kept) |
| 23 | `VANISHED` | 12:05 – 12:40 a.m., stop 20 | no | 1:00 a.m. (outage after the verdict) | 1:05 a.m. | `VANISHED` (verdict kept) |

Each example has a matching test in `TripStatusRulesTest`, marked with `// example N`. The rules are applied every 30 s by `TripStatusRunner` (see `docs/TRACKING.md`). "Stop" in the Seen column is the last seen stop sequence (the highest next stop reported). A single time means the trip was first and last seen at that moment.

## Arrival sightings: trips run under the previous trip's ID (Dec 11–14)

On Tue Dec 8 and Wed Dec 9 every ghost was checked by hand (`docs/DEPLOYMENT.md` section 5). 33 of the 70 had run.
- OC Transpo's trip-updates feed had named a bus for the trip, and that bus drove to the trip's last stop.
- But the bus's vehicle positions still reported its **previous** trip's ID, so the trip was never seen under its own.

The rules above didn't change. A third kind of sighting (next to the trip's own ID and added trips) fills in the trip's sighting columns, and the rules do the rest. It's built in `SightingRepository.mergeArrivalSightings(yesterday, since, now, limits)`, one SQL statement run every 30 s.

### The conditions (all must hold)

| # | Condition | Why (real case) |
| --- | --- | --- |
| 1 | The trip was never seen under its own ID (`first_seen_at` empty) | A sighting under its own ID is better evidence, and it's never overwritten |
| 2 | The trip-updates feed named a bus for this trip, between the trip's start and end + 15 min | Without a named bus there's nothing to follow. All 24 "no bus named" ghosts of Dec 8–9 stay ghosts |
| 3 | That bus came within **0.3 km** of the trip's last stop, from the trip's **halfway point** until end + 15 min | Route 45, Wed Dec 9, 9:00 p.m.: bus 4838, still reporting the 8:35 p.m. trip, was 0.17 km from the end at 9:04:51 p.m. |
| 4 | Before that, since the trip's start, the bus had been at least **1 km** from the last stop | A bus parked at the end stop didn't run the trip. Route 8, Wed Dec 9, 10:19 p.m.: bus 4764 moved 0.4 km in all. Route 138, Mon Dec 14, 8:05 a.m.: bus 2190 first reported 11 minutes after the trip's end, already standing at its last stop, then left to run its next trip. 3 more like it on Dec 15–16 |
| 5 | The trip isn't `CANCELLED` (since Dec 12) | On Dec 12, four trips already `CANCELLED` got sighting columns |
| 6 | At that position, the trip the bus is reporting doesn't also end within 0.3 km of this last stop (since Dec 12)... | Route 12, Sat Dec 12, 7:10 p.m.: bus 6690 was still finishing another route 12 trip that ends at Blair too, an hour late. It was counted at the halfway point |
| | ...**unless** the bus, while reporting that trip, had already been at its end and then 1 km away (since Dec 14) | Route 56, Sun Dec 13, 11:11 p.m.: bus 6477, a shuttle, came back to Tunney's Pasture still reporting route 62's 9:35 p.m. trip, which also ends there. It had already been at that end and left. Condition 6 alone made it a false ghost |

**What it writes:**
- `first_seen_at` = `last_seen_at` = the bus's first position within 0.3 km from the halfway point on
- `last_vehicle_id` = the bus
- `last_seen_stop_sequence` = the trip's last stop sequence

If two buses qualify, the first to arrive counts.

**Settings:**
- `ghostbus.runner.arrival`: `after-end` 15 min, `radius-km` 0.3, `min-km-away` 1.0 (record `ArrivalLimits`)
- the last stop's coordinates are copied into `trip_statuses` at planning (migration V7)
- distance in plain SQL: km = √((Δlat·111.2)² + (Δlon·111.2·cos lat)²)

**After it**, the rules see a trip seen once, at its last stop. That gives `TRACKED` while the sighting is within the quiet time, then `COMPLETED` (near the end). A trip already flagged `GHOST` is corrected like any late sighting (the "seen (very late)" arrow in the diagram).

**What it can't tell (known limitations):**
- **A late bus reporting an earlier trip's ID makes that earlier trip look run.** Route 93, Mon Dec 14: bus 6489 first appeared at 8:10 a.m. reporting the 7:52 trip, then ran the 8:25 and 8:45 trips under IDs two trips behind. So the 7:52 and 8:12 trips most likely never ran, but they show `COMPLETED`.
- **Condition 6 looks at one position at a time.** A bus that switches its ID while standing at the stop gets through. Idea: require the bus at the trip's **first** stop around its start too (needs the first stop's location, a V8 migration).
- **A bus that reports nothing during the trip can't be told from a ghost.** The trip stays `GHOST`.

### Worked examples (the tests)

Every case is a test in `ArrivalSightingTest`. The real rows of the 4 trips below (trips, trip updates, bus positions) are saved as fixtures in `src/test/resources/fixtures/stale-trip-id/`. The later cases add made-up positions for bus 4838.

| # | Case | → | Test |
| --- | --- | --- | --- |
| A1 | Route 45, Wed Dec 9, 9:00 p.m. (`14274040`): bus 4838 named, reporting the 8:35 p.m. trip, 0.17 km from the end at 9:04:51 p.m. | Seen at 9:04:51 p.m., bus 4838 | `staleIdTripCountsAsSeenWhenItsBusReachedTheLastStop` |
| A2 | Route 34, Tue Dec 8, 9:08 p.m. (`26740110`): bus 4657 still reporting its previous trip on **route 39** | Seen, bus 4657 | `aBusStillReportingAnotherRoutesTripCounts` |
| A3 | Route 39, Wed Dec 9, 6:40 p.m. (`8277040`): bus 6681 named, no positions at all | Not seen | `aNamedBusThatNeverReportedLeavesTheTripUnseen` |
| A4 | Route 8, Wed Dec 9, 10:19 p.m. (`19257040`): bus 4764 parked at the end stop, 0.4 km of movement | Not seen (condition 4) | `aBusParkedAtTheLastStopLeavesTheTripUnseen` |
| A5 | The same run twice | Returns 2, then 0; nothing changes | `returnsHowManyTripsWereSeenAndRunningAgainChangesNothing` |
| A6 | A trip already seen under its own ID | Left alone (condition 1) | `aTripAlreadySeenUnderItsOwnIdIsLeftAlone` |
| A7 | A trip whose end + 15 min was before the run's window | Skipped | `aTripWhoseWindowClosedBeforeTheRunsWindowIsSkipped` |
| A8 | A trip planned before V7 (no last-stop location) | Skipped | `aTripPlannedBeforeItsLastStopWasCopiedIsSkipped` |
| A9 | A service date before yesterday | Skipped | `earlierServiceDatesAreSkipped` |
| A10 | Run at 9:02 p.m.: route 45 reaches its halfway point at 9:02:30 | Route 45 not checked yet; route 34 seen | `aTripIsCheckedOnlyOnceItsHalfwayPointHasPassed` |
| A11 | Bus named only 45 min before the start | Not seen (condition 2) | `aBusNamedOnlyBeforeTheStartDoesNotCount` |
| A12 | The trip is `CANCELLED` | Skipped (condition 5) | `aCancelledTripIsSkipped` |
| A13 | The trip bus 4838 reports also ends at route 45's last stop (like route 12) | Not seen (condition 6) | `aBusFinishingAnotherTripThatEndsAtTheSameStopDoesNotCount` |
| A14 | The reported trip ended 1.58 km away (like route 75 on Dec 12) | Seen | `aBusWhoseReportedTripEndedElsewhereStillCounts` |
| A15 | Bus 4838 was at that other trip's end at 8:50 p.m. reporting it, 1.58 km away at 9:00, then came back (like route 56) | Seen (the "unless") | `aBusBackAtTheOtherTripsEndAfterLeavingItStillCounts` |
| A16 | As A15, but the 8:50 p.m. visit was under another trip ID | Not seen: the "unless" needs the same trip ID | `anEarlierVisitUnderAnotherTripIdDoesNotCount` |
| A17 | Radius 0.1 km instead of 0.3 | Seen later and closer: 9:05:37 p.m. at 0.00 km | `aSmallerRadiusFindsTheBusLaterAndCloser` |
| A18 | Minimum distance 2 km instead of 1 (bus 4838 came from 1.58 km) | Route 45 not seen; route 34 (from 6.98 km) still seen | `aBusThatCameFromCloserThanTheMinimumDoesNotCount` |

Worked out by hand over all 70 ghosts of Dec 8–9 before building it, conditions 1–4 turn the 33 stale-ID trips into seen trips and keep all 35 real ghosts as ghosts. The 2 unclear trips also stay ghosts. Conditions 5 and 6 came from the first days on the server (Dec 12–13).

## Mid-day schedule change

OC Transpo republishes the schedule often (4+ times in November 2026), and trip IDs change between versions: trip `10000010` (10:48 p.m.) was in `S1000528` and is gone from `S1000530`. The planner never changes a row it already saved (`ON CONFLICT DO NOTHING`), so without a rule, today's rows from the old schedule stay. Old IDs that the feed no longer uses would never be seen and would become fake `GHOST`s.

### The rule: switch over at the moment the new schedule became active

**Switch-over moment** = `feed_versions.import_finished_at` of the `ACTIVE` version (set when the import is marked `ACTIVE`).

When the planner plans a service date:

1. **The day has no rows from another feed version** → plan as usual: every trip of the day (a fresh start at 10 a.m. still gets this morning's trips).
2. **The new schedule has no trips on that day** → change nothing (keep the old plan rather than empty the day).
3. **Otherwise**, in one transaction:
    - **Remove** the day's rows from other versions that start **at or after** the switch-over moment and have **no evidence from the feed**: status `SCHEDULED`, `DUE`, `MISSING` or `GHOST`.
    - **Add** the new schedule's trips that start **at or after** the switch-over moment (`ON CONFLICT DO NOTHING` still applies).

### Why each part

| Part | Why |
| --- | --- |
| Cut at the switch-over moment | Before it, the old schedule was the published one, so the feed used the old IDs; after it, the new schedule is the best guess. |
| Keep rows with feed evidence (`TRACKED`, `VANISHED`, `COMPLETED`, `CANCELLED`) | A sighting beats a guess. A row the feed reported shows that ID was really in use. |
| Keep rows that started before the switch-over moment | They were judged while their IDs were live, so their status is real history. |
| Don't add new trips that started before the switch-over moment | Their IDs didn't exist yet, so the feed couldn't have shown them: they would become fake `GHOST`s. |
| Change nothing if the new schedule has no trips that day | A schedule that doesn't cover today (e.g. it starts tomorrow) shouldn't wipe today's plan. When in doubt, don't change. |
| One transaction | The state engine never sees a day with trips half removed, and a failure leaves the old plan in place. |
| Safe to repeat | The planner runs every 15 minutes. The second run finds nothing to remove, and the inserts hit existing rows. |

### Worked examples (the tests)

Same service day throughout. Old schedule = version 5, new schedule = version 6, switch-over moment 2:00 p.m., planner runs at 2:10 p.m. Trips other than `10000010` are made up.

| # | Row before | In version 6? | → After |
| --- | --- | --- | --- |
| R1 | `10000010`, 10:48 p.m., `SCHEDULED`, v5 | no | Removed |
| R2 | trip A, 8:00 a.m., `COMPLETED`, v5 | no | Kept, v5 (started before; has evidence) |
| R3 | trip B, 1:30 p.m., `MISSING`, v5 | no | Kept, v5 (started before 2:00 p.m.) |
| R4 | trip C, 2:05 p.m., `TRACKED`, v5 | no | Kept, v5 (seen) |
| R5 | trip D, 2:05 p.m., `DUE`, v5 | no | Removed (after 2:00 p.m., no evidence) |
| R6 | trip E, exactly 2:00 p.m., `SCHEDULED`, v5 | no | Removed (at the switch-over moment counts as after) |
| R7 | trip F, 6:00 p.m., `SCHEDULED`, v5 | yes, now 6:02 p.m. | Replaced: v6, start 6:02 p.m. |
| R8 | none | new trip G, 9:00 a.m. | Not added (started before 2:00 p.m.) |
| R9 | none | new trip H, 10:50 p.m. | Added, `SCHEDULED`, v6 |
| R10 | day never planned (e.g. tomorrow) | all trips | All added, v6 |
| R11 | all of the above, planner runs again at 2:25 p.m. | — | Nothing changes |
| R12 | trip F as in R7, but version 6 has no trips this day | — | Nothing changes (old plan kept) |

Built in `DailyPlanner.planDay` (one transaction), with `FeedVersionRepository.findActive()` (the switch-over moment) and `TripStatusRepository.hasRowsFromOtherVersions` / `removeUnseenFromOtherVersions`. Tests: R1–R6 in `TripStatusRepositoryTest`, R7–R12 in `DailyPlannerTest`, each marked `// example RN`.

## To confirm later

- **Resolved Dec 4: the replacement for `current_stop_sequence`** (OC Transpo sends it for 0 of 328 vehicles). The last seen stop is now the highest next stop from the trip-updates feed (see Design decisions). Saved per poll in `trip_update_observations.next_stop_sequence` and per trip in `trip_statuses.last_seen_stop_sequence` (migration V4). In the Dec 4 snapshot, 252 of 328 buses had a trip update with a next stop; the other 76 have no trip update, so their stop stays unknown and they can only end as `COMPLETED`. First live check (10:14 p.m., Dec 4): 288 trip updates, 272 with a next stop, 0 buses without one.
- **The next stop can lag behind the bus.** In the Dec 4 snapshot, 451 of 491 running trips (92%) had no prediction more than 60 s in the past; in 40 (8%) the first 1–8 predicted stops were already in the past. A lagging value makes a bus look further from the end, which points towards `VANISHED`. After the first real run of the runner, check the trips that became `VANISHED` (e.g. the distance from their last position to the final stop) and tune `near-end-stops` if needed.
- **Known limitations (Dec 5–6; details and real cases in `docs/TRACKING.md`):**
    - **Wrong trip IDs in the feed. Partly resolved Dec 11–14 by arrival sightings** (see above). Route 6 below is the pattern they were built for (not rechecked: its raw rows are only on the laptop). Route 53 isn't: its bus last reported 1.96 km from the final stop, so it isn't counted, and the false `VANISHED` on the 12:20 trip is outside the check. Also left: a late bus whose IDs run behind (route 93, Dec 14). On Dec 5 bus 4816 ran route 53's 1:05 p.m. trip while reporting the 12:20 trip's ID (another bus had already run it). One wrong ID made a false `GHOST` (1:05) and a false `VANISHED` (12:20). A second case the same evening: bus 6621 ran route 6's 7:16–8:12 p.m. trip while reporting its 6:02–7:01 p.m. trip's ID until 8:12:03 p.m., so the 7:16 trip became a false `GHOST`. Later ideas: a trip reported by two buses means one of them is really on another trip; a bus named by the trip-updates feed for a trip, and reporting positions during that trip's time, is evidence the trip ran.
    - **Resolved Dec 6: added trips not matched when two planned trips share the route and start** (route 10). The match now counts only planned trips no other bus is running.
    - **"Moved on" only sees each trip's last bus.** If two buses reported one trip, the other bus's next trip is not connected. Later idea: compute it from `vehicle_observations`.
    - **Short turns count as `COMPLETED`.** A bus sent back early (route 11 on Dec 5: 3.2 km from its final stop, on its next trip 1 min later) is not a vanished bus, but riders at the last stops lost service. A separate status would be a later feature.
    - **Trips seen before an outage stay `TRACKED` for the rest of the day** ("can't tell"). Correct by the rules, but a map would show them as tracked long after they ended. Live case: route 39's 6:54 p.m. trip on Dec 5, first seen 6:51 p.m., still `TRACKED` at 9:26 p.m. after the 7:00–7:04 p.m. outage.
    - **Trips that end during an outage stay `MISSING`** ("can't tell"), and so do trips before the app's first start of the day: 55 of route 39's 59 `MISSING` trips on Dec 5 were from 3:16 to 11:46 a.m., before the app started at 12:16 p.m. The map lists `MISSING` trips after their scheduled end as "not judged" (1,437 on Dec 6 at 2:17 p.m.).
    - **Trains are not judged** (buses only, since the live feeds have no O-Train).
- **Resolved Dec 5: "healthy since the first sighting" plus "bus moved on"** removed the false `VANISHED`s seen on Dec 4 and 5; the ones left (e.g. route 12, 3.8 km from the end, bus never seen again) are plausible real disappearances.
- **Resolved Dec 5 (evening): verdicts lost after a restart.** See the last design decision.
- **Cancellations match planned trips** (checked Dec 4): on routes the app plans, all 4 cancelled trips were planned that day. 39 others were on routes with no trips planned at all, so they can't affect statuses.
- **"Feed healthy since" is defined (Dec 4):** worked out from `feed_polls` by `FeedHealthService.current(now)`. Healthy = the newest feed of each type is at most 3 min old (`ghostbus.realtime.max-feed-age`); "since" = the start of the current unbroken stretch, the later of the two feeds. Checked over 1 h 42 min on Dec 4: the worst gap between new feeds was 136 s (vehicle positions) and 93 s (trip updates), so 3 minutes holds with 44 s of margin.
- **A cancelled trip that runs anyway** stays `CANCELLED` (known limitation).
- **Does the live feed switch to new trip IDs as soon as OC Transpo publishes?** The mid-day rule assumes yes. If the feed keeps the old IDs until the next service day, trips after the switch-over moment would be judged under IDs the feed doesn't use yet. Check with the first re-import after the API key arrives.