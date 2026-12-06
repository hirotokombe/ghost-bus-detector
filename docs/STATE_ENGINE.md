# Trip state engine: states and rules

The state engine decides each planned trip's status (`trip_statuses.status`) from the schedule, what the live feed has shown, the feed's health and the current time. The rules live in one pure method: no database, no Spring, no system clock. That makes every rule testable with made-up values.

## What the engine knows about one trip

| Input | Meaning | Example: trip `34669010` (route 75, service day Sun Nov 29) |
| --- | --- | --- |
| Current status | The trip's status after the previous run | `SCHEDULED` |
| Scheduled start / end | Copied from `trip_statuses` | Mon Nov 30, 12:01 a.m. / 1:03 a.m. EST |
| Last stop sequence | The trip's final stop, from the schedule | `40` (made up) |
| First seen at | When a bus first reported this trip in the vehicle-positions feed; empty if never seen | `null` |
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
| A bus on an added (`NEW`) trip at the time of a planned trip? (added Dec 5) | Counts as a sighting of that planned trip, if it is the only planned trip on that route at that start time and nobody else is running it | OC Transpo sometimes runs a planned trip under a new trip ID. On Dec 5 route 163's 3:00 p.m. trip became a false `GHOST` while a bus ran it as trip `-1104212182`. Matching is done when sightings are copied (`SightingRepository.mergeAddedTripSightings`), not in the rules. **Gap found Dec 6:** "the only planned trip" also counts trips another bus is already running. Route 10 has two planned trips at 1:40 p.m. (to Main, run by bus 4814; to Hurdman), so bus 2227's added trip `-104914678` (start 1:40 p.m.) wasn't matched and the Hurdman trip stayed unseen. Planned fix: count only planned trips no other bus is running (details in `docs/TRACKING.md`). |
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
    - **Wrong trip IDs in the feed.** On Dec 5 bus 4816 ran route 53's 1:05 p.m. trip while reporting the 12:20 trip's ID (another bus had already run it). One wrong ID made a false `GHOST` (1:05) and a false `VANISHED` (12:20). A second case the same evening: bus 6621 ran route 6's 7:16–8:12 p.m. trip while reporting its 6:02–7:01 p.m. trip's ID until 8:12:03 p.m., so the 7:16 trip became a false `GHOST`. Later ideas: a trip reported by two buses means one of them is really on another trip; a bus named by the trip-updates feed for a trip, and reporting positions during that trip's time, is evidence the trip ran.
    - **Added trips not matched when two planned trips share the route and start** (route 10, Dec 6: bus 2227 ran the 1:40 p.m. trip to Hurdman as an added trip, but a second route 10 trip also leaves at 1:40 p.m., already run by bus 4814). Planned fix: count only planned trips no other bus is running.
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