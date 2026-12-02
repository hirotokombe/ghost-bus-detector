# Trip state engine: states and rules

The state engine decides each planned trip's status (`trip_statuses.status`) from the schedule, what the live feed has shown, the feed's health and the current time. The rules live in one pure method: no database, no Spring, no system clock. That makes every rule testable with made-up values.

## What the engine knows about one trip

| Input | Meaning | Example: trip `34669010` (route 75, service day Sun Nov 29) |
| --- | --- | --- |
| Current status | The trip's status after the previous run | `SCHEDULED` |
| Scheduled start / end | Copied from `trip_statuses` | Mon Nov 30, 12:01 a.m. / 1:03 a.m. EST |
| Last stop sequence | The trip's final stop, from the schedule | `40` (made up) |
| Last seen at | Time of the latest vehicle observation for this trip; empty if never seen | `null` |
| Last seen stop sequence | `current_stop_sequence` from that observation; may be empty | `null` |
| Cancelled | The latest trip update says `CANCELED` | `false` |
| Feed healthy since | When the feed last became healthy; empty if it's unhealthy now | 11:00 p.m. |
| Now | The time of this run (passed in, never read from the clock) | 12:12 a.m. |

## Limits (configurable)

| Limit | First value | Used for |
| --- | --- | --- |
| Grace period | 10 min | `DUE` → `MISSING` |
| Quiet time | 15 min | A tracked trip not seen for this long has stopped (completed or vanished) |
| Near-end stops | 2 | "Near the end" = last seen stop ≥ last stop sequence − 2 |

These are first guesses; tune them once real feed data exists.

## Rules, checked in order (the first match wins)

1. **Status is `CANCELLED` or `COMPLETED`** → unchanged (final states).
2. **Cancelled in the feed** → `CANCELLED`.
3. **Seen at least once:**
   - seen within the quiet time → `TRACKED`
   - else near the end, or either stop sequence unknown → `COMPLETED`
   - else, if the feed has been healthy since the last sighting → `VANISHED`
   - else → `TRACKED` (seen running; how it ended is unknown)
4. **Never seen:**
   - before the scheduled start → `SCHEDULED`
   - before start + grace period → `DUE`
   - before the scheduled end → `MISSING`
   - if the feed has been healthy since the scheduled start → `GHOST`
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

    TRACKED --> COMPLETED : quiet 15 min, near the end
    TRACKED --> VANISHED : quiet 15 min, far from the end, feed healthy since last seen

    SCHEDULED --> CANCELLED : CANCELED in feed
    DUE --> CANCELLED : CANCELED in feed
    MISSING --> CANCELLED : CANCELED in feed
    GHOST --> CANCELLED : CANCELED in feed
    TRACKED --> CANCELLED : CANCELED in feed
    VANISHED --> CANCELLED : CANCELED in feed

    CANCELLED --> [*]
    COMPLETED --> [*]
```

The rules are worked out from the facts on every run, so a trip doesn't have to pass through each state. If the app was off for an hour, a `SCHEDULED` trip can become `GHOST` in one run.

## Three principles behind the rules

- **A sighting beats a guess.** `DUE`, `MISSING`, `GHOST` and `VANISHED` are conclusions drawn from *not* seeing a bus. A real sighting overrides them and the trip becomes `TRACKED`.
- **Only accuse with a healthy feed.** `GHOST` and `VANISHED` blame OC Transpo, so they need the feed to have been healthy for the whole time we were waiting: since the scheduled start (`GHOST`) or since the last sighting (`VANISHED`).
- **When in doubt, don't accuse.** If we can't tell, the trip keeps an honest, non-blaming status (`MISSING`, `TRACKED` or `COMPLETED`).

## Design decisions

| Question | Decision | Why |
| --- | --- | --- |
| Which states are final? | `CANCELLED` and `COMPLETED` | Neither should change again. A cancelled trip drops out of the feed after its time; a completed bus may sit at its last stop and still report the trip. |
| Can a `GHOST` become `TRACKED`? | Yes, if it's seen later | A sighting is evidence; "ghost" was a guess. Today's ghost counts then correct themselves. |
| `TRACKED`, then `CANCELED` in the feed? | `CANCELLED` | It was announced (e.g. a breakdown mid-route), and `VANISHED` means an *unannounced* disappearance. `first_seen_at` still shows it ran partly. `COMPLETED` stays `COMPLETED` (rule 1 comes first). |
| What counts as "near the end"? | Last seen stop ≥ last stop sequence − 2, checked once the trip has been quiet for 15 min | Waiting for quiet avoids calling a bus finished while it's still driving; 2 stops allows for a bus that stops reporting just before the terminal. |
| What pauses while the feed is stale? | Only `GHOST` and `VANISHED` | Clock-only moves (`SCHEDULED` → `DUE` → `MISSING`) continue; `MISSING` only means "not seen yet, may still come". The map should show the feed is down (see `/api/feed/health`). Sightings and cancellations can't arrive during an outage anyway. |

## Worked examples (these become the unit tests)

Trip `34669010`: start 12:01 a.m., end 1:03 a.m., last stop sequence 40 (made up). Feed healthy since 11:00 p.m. unless stated.

| # | Current | Seen | Cancelled | Feed healthy since | Now | → New status |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | `SCHEDULED` | never | no | 11:00 p.m. | 11:55 p.m. | `SCHEDULED` |
| 2 | `SCHEDULED` | never | no | 11:00 p.m. | 12:05 a.m. | `DUE` |
| 3 | `DUE` | never | no | 11:00 p.m. | 12:12 a.m. | `MISSING` |
| 4 | `MISSING` | never | no | 11:00 p.m. | 1:05 a.m. | `GHOST` |
| 5 | `MISSING` | never | no | 12:30 a.m. (outage before) | 1:05 a.m. | `MISSING` (can't tell) |
| 6 | `MISSING` | never | no | unhealthy now | 1:05 a.m. | `MISSING` |
| 7 | `SCHEDULED` | never | no | 11:00 p.m. | 2:00 a.m. (app was off) | `GHOST` |
| 8 | `GHOST` | 1:10 a.m., stop 2 | no | 11:00 p.m. | 1:10 a.m. | `TRACKED` (very late) |
| 9 | `TRACKED` | 12:40 a.m., stop 20 | no | 11:00 p.m. | 12:50 a.m. | `TRACKED` (quiet only 10 min) |
| 10 | `TRACKED` | 12:40 a.m., stop 20 | no | 11:00 p.m. | 12:56 a.m. | `VANISHED` |
| 11 | `TRACKED` | 12:40 a.m., stop 20 | no | 12:50 a.m. (outage after sighting) | 12:56 a.m. | `TRACKED` (can't tell) |
| 12 | `VANISHED` | 1:00 a.m., stop 30 | no | 11:00 p.m. | 1:00 a.m. | `TRACKED` (seen again) |
| 13 | `TRACKED` | 1:02 a.m., stop 39 | no | 11:00 p.m. | 1:18 a.m. | `COMPLETED` |
| 14 | `TRACKED` | 1:02 a.m., stop unknown | no | 11:00 p.m. | 1:18 a.m. | `COMPLETED` (don't accuse) |
| 15 | `TRACKED` | 12:40 a.m., stop 20 | yes | 11:00 p.m. | 12:45 a.m. | `CANCELLED` |
| 16 | `COMPLETED` | 1:02 a.m., stop 39 | yes | 11:00 p.m. | 1:20 a.m. | `COMPLETED` (final) |
| 17 | `CANCELLED` | 12:30 a.m., stop 5 | no | 11:00 p.m. | 12:30 a.m. | `CANCELLED` (final) |

## To confirm later

- **`current_stop_sequence` in OC Transpo's vehicle positions** (Milestone 5). If it's usually missing, rule 3 always picks `COMPLETED` and `VANISHED` never fires; the optional PostGIS check (distance from the last position to the final stop) would then be needed.
- **Where the last seen stop sequence is stored.** `trip_statuses` has `first_seen_at`, `last_seen_at` and `last_vehicle_id` but no stop sequence column. The runner can read it from `vehicle_observations` or a new column can be added; decide when building the runner.
- **"Feed healthy since"** comes from `feed_polls`; Milestone 5 defines "healthy" (`feed_timestamp` still advancing).
- **A cancelled trip that runs anyway** stays `CANCELLED` (known limitation).
- **Mid-day schedule re-import:** decide before the runner writes to `trip_statuses`, or old trip IDs that never appear in the feed will become fake `GHOST`s.