# Tracking: applying the rules to the live feed every 30 seconds

How the trip status rules (`docs/STATE_ENGINE.md`) are applied to OC Transpo's live data, what the first real runs showed (Dec 4–6, 2026 on the laptop; from Dec 7 on the server, see `docs/DEPLOYMENT.md`), the known limitations, and interview Q&A. All times are Ottawa time (EST) unless marked UTC; only measured numbers.

## What runs every 30 seconds

`tracking.TripStatusJob` (`@Scheduled`, `ghostbus.runner.*`: initial delay `PT45S`, interval `PT30S`, lookback `PT5M`) calls `TripStatusRunner.run(Instant.now())`. One run is **one transaction**:

1. **Copy new sightings into `trip_statuses`** (`SightingRepository`):
   - `mergeVehicleSightings`: per `(start_date, trip_id)` in `vehicle_observations`: `first_seen_at` (earliest), `last_seen_at` (newest; the bus's own timestamp, or the received time if the feed sent none), `last_vehicle_id` (bus of the newest report).
   - `mergeAddedTripSightings`: a bus on an added trip (`NEW`/`ADDED`, a trip ID not in the schedule) counts as a sighting of the planned trip with the same route, service day and scheduled start, if it is the only planned trip at that route and start, and no other bus is running it. The start is worked out in SQL with the same "noon minus 12 hours" rule as `ServiceDay`. "The only planned trip" means the only one that no other bus is running (since Dec 6; route 10 below).
   - `mergeArrivalSightings` (since Dec 11): a trip never seen under its own ID counts as seen when the bus the trip-updates feed named for it reached its last stop: within 0.3 km, from the trip's halfway point until end + 15 min, having been at least 1 km away before. Cancelled trips are skipped, and so is a bus that is still finishing another trip that ends at the same stop. Conditions, real cases and the 18 tests: `docs/STATE_ENGINE.md`, "Arrival sightings".
   - `mergeNextStops`: `last_seen_stop_sequence` = the highest "next stop" (first stop prediction's `stop_sequence`) from trip updates that name a bus. It never goes backwards.
   - Every statement only changes rows when the new value is newer or higher, so re-reading overlapping windows is harmless (it returns 0).
2. **Feed health**: `FeedHealthService.current(now)` ("healthy since", from `feed_polls`).
3. **Read the trips still to decide** (`TripFactsRepository.findUnfinished(yesterday, since)`): every row from yesterday on whose status isn't `CANCELLED` or `COMPLETED`, as `TripFacts` (including whether the newest trip update in the window says `CANCELED`, and when the same bus was first seen on a later trip).
4. **Decide** each with `TripStatusRules.decide(facts, feed, now)`.
5. **Save only the changed statuses** (`saveStatuses`, one batch; `status_changed_at` = the run's time).

The log line per run: `Decided 8740 trips in 57 ms: 10 changed {DUE=3, TRACKED=6, COMPLETED=1}; 238 with new sightings, 0 seen arriving, 26 further along; feed healthy since …` ("seen arriving" since Dec 11).

### Choices and why

| Choice | Why |
| --- | --- |
| Read from the previous successful run minus 5 min; the first run after startup reads 12 h back | Nothing is skipped between runs, after a restart, or while runs were failing. A first version read only the last 5 min every time, which would have made trips seen before the first run look never seen (fake `GHOST`s); caught before the first real run |
| Copy sightings before reading facts | A bus seen in the last poll counts in this run |
| One transaction | A failed run undoes its copies too; the next run redoes them (the overlap makes that safe), and readers never see a half-updated table |
| Save only changes | `status_changed_at` really means "when it changed"; no rewriting ~10,000 rows every 30 s |
| Trips from yesterday on | Yesterday's trips past 24:00:00 are still running after midnight |
| Cancellation = newest trip update in the window | Cancellations stay in the feed all day and `CANCELLED` is final once saved, so the runner only has to catch one; reading the whole day's trip updates (~2 million rows) every 30 s would be slow |
| `now` passed in; only the job reads the clock | Tests run "at 8:05 a.m. on Dec 1" |
| The arrival check reads the raw tables only from the earliest checked trip's start until now (Dec 12) | Without that window it read all 5.4 million trip updates and 1.8 million positions every run (1.7 s). With it, the statement takes about 10 ms |

### Schema changes

| Migration | What | Why |
| --- | --- | --- |
| V4 `add_stop_progress` | `trip_update_observations.next_stop_sequence`, `trip_statuses.last_seen_stop_sequence` | OC Transpo never sends `current_stop_sequence` (0 of 328 buses); the next stop from trip updates replaces it |
| V5 `index_trip_statuses_last_vehicle` | Partial index on `trip_statuses(last_vehicle_id)` | "Was this trip's bus seen on another trip later?" for every unfinished trip, every run |
| V6 `index_trip_statuses_route_start` | Index on `trip_statuses(service_date, route_id, scheduled_start)` | Matching added trips to planned ones; without it the runner went from ~60 ms to 183–264 ms per run and 12.5 s on the first run |
| V7 `add_last_stop_location` (Dec 11) | `trip_statuses.last_stop_lat`, `last_stop_lon`, copied by the planner | The arrival check needs each trip's last stop; copying it keeps `trip_statuses` free of joins into a schedule that gets replaced. Rows planned before V7 have none and are skipped |

## Decisions made with real data

### Where "last seen stop" comes from (Dec 4)

- Vehicle positions never contain `current_stop_sequence`, so `VANISHED` could never fire.
- In the saved snapshot (Dec 4, 12:36 p.m.): 539 of 582 trip updates had stop predictions, all with a `stop_sequence`, sorted ascending; all 252 trips in both feeds had one; 76 of 328 buses had no trip update (their stop stays unknown → `COMPLETED` at most).
- In 451 of 491 running trips (92%) the first prediction was really the next stop; in 40 (8%) the first 1–8 predicted stops were already in the past, so the value can lag behind the bus. Hence "keep the highest".
- Rejected: PostGIS distance to the final stop (more work; loop routes look finished at their start) and time only (late buses would be accused).

### Buses only (Dec 4)

- Train trips seen in either live feed that night: 0 and 0. A train trip could only end as `MISSING` or `GHOST`; the first night gave 4 false `GHOST`s on Line 4.
- The planner now plans only `route_type = 3`: 7,438 trips for Fri Dec 4 instead of 8,242 (804 train trips left out). 2,358 train rows planned since Dec 1 were deleted by hand.

### `VANISHED` needs the whole trip watched (Dec 4)

- The app was off from 10:25 to 10:55 p.m. Twenty trips kept stop numbers from 10:25 (e.g. route 36 "next stop 1 of 34") and were seen again after the restart; the old rule (feed healthy since the *last* sighting) called them `VANISHED`. 18 of the 20 buses were on their next trip on the same route 1–2 min later: they had finished.
- Rule changed to "feed healthy since the *first* sighting". On the next run all 20 were `TRACKED` again (example 19).

### A bus that moved on didn't vanish (Dec 5)

- First 2-hour run without restarts (12:16–2:14 p.m.): 4 `VANISHED`. Distance from the final stop when each went quiet: route 20 **32 m**, route 34 **158 m**, route 11 **3.2 km**, route 53 **7.8 km**. Three of the four buses were on their next trip about 1 min later.
- Rule added: the same bus seen on a later trip within the quiet time → `COMPLETED` (examples 20, 21). Distances are computed in plain SQL with the haversine formula (no PostGIS needed).

### "Near the end" = 3 stops (Dec 5)

- Buses reported "3 stops from the end" were 32 m, 158 m and 964 m from their final stop: the next-stop value stops updating just before the terminal. `ghostbus.engine.near-end-stops` 2 → 3.

### Added trips replace planned ones (Dec 5)

- Route 163's 3:00 p.m. trip to Kittiwake became `GHOST`, but bus 4696 ran it at exactly 3:00 as added trip `-1104212182` (no headsign, not in the schedule). Added-trip sightings are now matched to the planned trip (see step 1 above). After the change it was `COMPLETED`.

### Two planned trips at the same start (Dec 6)

- Found through the map's "late, not seen yet" list at 2:17 p.m.: route 10 to Hurdman, 1:40–2:31 p.m. (trip `13639010`), `MISSING`.
- At 2:00 p.m. bus 2227 was on route 10 with added trip `-104914678` (grey on the map, "unplanned"). Its trip updates: `NEW`, route 10, `start_time_seconds` 49200 = **1:40 p.m.**, seen from 1:44 to 2:18 p.m.
- Route 10 has **two** planned trips at 1:40 p.m., one each way: to Main (`16036010`, `TRACKED` by bus 4814) and to Hurdman (`13639010`). The rule needs exactly one planned trip at that route and start, found two, and matched none.
- One of the two was already being run by another bus, so only the trip to Hurdman was free: bus 2227 was almost certainly running it.
- It stayed `MISSING` (not `GHOST`) only because the app was restarted during the trip (2:00–2:03 p.m.). With the feed healthy throughout, it would have been a **false ghost** at 2:31 p.m.
- **An hour later it happened for real.** Route 10's 2:40 p.m. trip to Main (`25801010`) became `GHOST` at 3:32:04 p.m. (feed healthy since 2:06:56 p.m.). Bus 2227 ran it as added trip `-1648991245` (`NEW`, start 2:40 p.m., seen 2:49–3:45 p.m.), and bus 4814 ran the other 2:40 p.m. trip, to Hurdman (`13776010`). The two buses swapped directions every hour, and the rule refused to choose each time:

```
Route 10, Sun Dec 6   toward Hurdman                    toward Main
1:40 p.m.             bus 2227 (added -104914678)       bus 4814 (16036010)
2:40 p.m.             bus 4814 (13776010)               bus 2227 (added -1648991245)  -> false GHOST 25801010
```

- **Fixed the same evening:** the uniqueness check now counts only planned trips that are still free for this bus (no first sighting, or the same bus), the same condition the matched trip itself must meet. On route 10 at 1:40 and 2:40 p.m. that leaves one trip, so bus 2227 is matched to it. Two free trips still mean no match. Tests: `addedTripMatchesTheOnlyFreeTripWhenAnotherBusRunsItsTwin`, `addedTripIsMatchedOnceTheTwinsBusShowsUp` (`SightingRepositoryTest`).
- **Checked live** after a restart at about 6:09 p.m. (the first run reads 12 h back): all three of bus 2227's added trips were matched, and every route 10 trip from 12:40 to 3:40 p.m. had a bus except one:

| Start | To Hurdman | To Main |
| --- | --- | --- |
| 12:40 p.m. | bus 4814, `COMPLETED` | **bus 2227** (added trip), `COMPLETED` |
| 1:10 p.m. | bus 4769, `COMPLETED` | bus 2272, `COMPLETED` |
| 1:40 p.m. | **bus 2227** (added trip, seen 1:44–2:48), `COMPLETED` (was `MISSING`) | bus 4814, `COMPLETED` |
| 2:10 p.m. | bus 2156, `COMPLETED` | **nobody: `GHOST`** (the real one, block `48-03`) |
| 2:40 p.m. | bus 4814, `COMPLETED` | **bus 2227** (added trip, seen 2:48–5:09), `COMPLETED` (was a false `GHOST`) |
| 3:10 p.m. | bus 2150, `COMPLETED` | bus 2156, `COMPLETED` |
| 3:40 p.m. | bus 2128, `COMPLETED` | bus 4814, `COMPLETED` |

- My prediction that bus 2227 would run the 3:40 p.m. trip to Hurdman (and make another false ghost at 4:31 p.m.) was wrong: bus 2128 ran it under its own ID. Bus 2227 kept reporting its 2:40 p.m. added trip until 5:09 p.m., 1.5 h after that trip's scheduled end; what it was doing then is to check.

### Verdicts survive a later outage (Dec 5, evening)

- Found with the new `GET /api/trips` endpoint at 9:23 p.m.: today's `GHOST` list had only 3 trips (all after 7 p.m.), and the afternoon's route 39 ghosts were `MISSING`, all with `status_changed_at` 7:04:25 p.m.
- Cause: the app was off from 7:00:02 to 7:04:26 p.m. (4 min 24 s, longer than the 3-minute health limit). The first run after the restart (7:04:25 p.m.) found the feed not healthy yet, so "healthy since the scheduled start" was false for every earlier ghost, and the rules turned them back into `MISSING`. `GHOST` and `VANISHED` aren't final, and their conditions meant "healthy since … **until now**", so every outage or restart undid them.
- Rule changed: a trip already `GHOST` stays `GHOST` while still never seen; a trip already `VANISHED` stays `VANISHED` while still quiet. Sightings and cancellations still override both (examples 22, 23; STATE_ENGINE.md).
- Checked live: the app was then off from 9:33:54 to 9:55:27 p.m. (21 min 34 s). Afterwards the 3 evening ghosts were still `GHOST`, with unchanged `status_changed_at`.
- The afternoon's ghosts were already overwritten before the fix and stay `MISSING` for Dec 5.
- **Friday's ghosts were lost the same way.** `GET /api/stats?date=2026-12-04` on Dec 5 at 10:22 p.m. showed `GHOST` 0 and `VANISHED` 0 for Friday; route 41 had `MISSING` 101, `COMPLETED` 23, `TRACKED` 2, so its 11:05 p.m. ghost (`26326060`) is now `MISSING`. The runner keeps judging yesterday's unfinished trips, so a Saturday restart reset it. Most likely the app's first start on Saturday (12:16 p.m.); to confirm with that trip's `status_changed_at`. **Ghost counts saved before Dec 5, 9:33 p.m. (when the fix went in) are therefore incomplete;** the real cases are documented here instead.

### Trips run under the previous trip's ID (Dec 10–14, on the server)

- **Found (Dec 10).** All 70 ghosts of Tue Dec 8 and Wed Dec 9 were checked by hand (`docs/DEPLOYMENT.md` section 5). 33 had run while the bus kept reporting its previous trip's ID, and 35 were real.
- **Built (Dec 11).**
   - The last stop's location went into `trip_statuses` (V7).
   - A third kind of sighting was added: the bus named for the trip reached its last stop.
   - 4 real trips of Dec 8–9 were saved as test fixtures: 2 that ran, 2 real ghosts.
- **Too slow on the first real day (Sat Dec 12 morning).**
   - Once every trip had a location, runs went from about 0.5 s to 1.7–2.5 s. The statement read both raw tables whole.
   - It now reads them only from the start of the earliest trip being checked, so the time indexes are used. The statement takes about 10 ms, and runs went back to about 0.6–0.8 s.
- **First evening (Dec 12): 6 trips marked, only 1 right.**
   - Route 75 at 8:06 p.m. was right: bus 6675 drove 15.2 km to Tunney's Pasture under its old trip ID.
   - Route 12 at 7:10 p.m. was wrong: bus 6690 was finishing **another** route 12 trip that also ends at Blair, an hour late.
   - 4 trips were already `CANCELLED`.
   - Fixed the same night: skip cancelled trips, and skip a position whose reported trip also ends within 0.3 km.
- **Night of Dec 12–13: 4 marked, all right.** Each bus was still reporting the same route's previous trip in the other direction.
- **Sunday (Dec 13): 2 marked, both right. 21 ghosts, 20 real.**
   - The false one came from the new skip: route 56 at 11:11 p.m., a shuttle back at Tunney's Pasture, still reporting route 62's 9:35 p.m. trip, which also ends there.
   - Fixed Dec 14: the skip doesn't apply once the bus, reporting that trip, had already been at its end and then 1 km away.
- **Mon–Wed (Dec 14–16): 24, 25 and 38 ghosts, all real.** The check marked 5, 13 and 5 trips as run. Monday's 5 were checked by hand, all right or probably right.
   - About 2 ghosts were missed on Monday: a route 93 bus whose trip IDs ran two trips behind (see Known limitations).

## Real ghosts found

### Route 41, Fri Dec 4, 11:05 p.m. to St-Laurent (trip `26326060`)

- Never in the vehicle feed, and **never in the trip-updates feed at all** (not even as cancelled). `GHOST` at 11:37:13 p.m., 13 s after its scheduled end; feed healthy since 10:55 p.m.
- Route 41 buses that evening: 10:35 St-Laurent (bus 4843), 10:45 Billings Bridge (2199), 11:15 Billings Bridge (4843), 11:35 St-Laurent (2199). Nothing near 11:05 under any ID. Riders toward St-Laurent waited from 10:35 to 11:35.

### Block `25-07`, Sat Dec 5: one vehicle's afternoon and evening that never ran

- One vehicle's schedule (`trips.block_id` = `25-07`) runs routes 39, 38, 25 and 88 in turn. An earlier version of this file gave the block as `24872100`; that is the 3:52 p.m. trip's own ID.
- **None of its trips from 3:52 p.m. on was seen**, as of 9:57 p.m.:

| Route | Start | To | Trip | Status at 9:57 p.m. |
| --- | --- | --- | --- | --- |
| 39 | 3:52 p.m. | Place d'Orléans | `24872100` | `MISSING` (was `GHOST` until the 7:04 p.m. restart) |
| 39 | 4:32 p.m. | Blair | `506100` | `MISSING` (was `GHOST`) |
| 39 | 4:52 p.m. | Place d'Orléans | `14366100` | `MISSING` (was `GHOST`) |
| 39 | 5:32 p.m. | Blair | `7016100` | `MISSING` (was `GHOST`) |
| 38 | 5:55 p.m. | Trim | `10218100` | `MISSING` (was `GHOST` at 6:29 p.m.) |
| 38 | 6:30 p.m. | Blair | `4782100` | `MISSING` (to confirm whether it overlapped the 7:00–7:04 p.m. outage) |
| 25 | 7:50 p.m. | Millennium | `5306100` | `GHOST` |
| 25 | 8:28 p.m. | Carson's | `20553100` | `GHOST` |
| 25 | 9:12 p.m. | Millennium | `20382100` | `MISSING` (overlapped the 9:34–9:55 p.m. outage) |
| 25 | 9:58 p.m. | Blair | `16530100` | `SCHEDULED` (still to come) |
| 88 | 10:47 p.m. | Bayshore | `507100` | `SCHEDULED` (still to come) |
| 88 | 11:40 p.m. | Hurdman | `7222100` | `SCHEDULED` (still to come) |

- The block's earlier trips (before 3:52 p.m.) are to check. Every other route 39 trip from 11:37 a.m. to 6:32 p.m. was reported under its own ID, and route 39 had no added trips. Toward Place d'Orléans, route 39 riders had a bus every 60 min (3:22 → 4:22 → 5:22) instead of every 30.
- (A first guess, that bus 2154 stopped after its 3:32 p.m. trip, was wrong: the block query showed the ghosts form their own block.)
- The app was stopped before midnight on Dec 5 and didn't run overnight, so the block's last trips that night (route 25 at 9:58 p.m., route 88 at 10:47 and 11:40 p.m.) can't be judged.
- Later feature idea: group ghosts by block and report "dropped blocks".

### Route 10, Sun Dec 6, 2:10 p.m. to Main (trip `28535010`, block `48-03`)

- `GHOST` at 3:02:01 p.m.; feed healthy since 2:06:56 p.m. **Never in the trip-updates feed** (0 rows, not even as cancelled).
- Every route 10 bus from 2:00 to 3:15 p.m. was accounted for: toward Hurdman 2:10 (bus 2156), 2:40 (4814), 3:10 (2150); toward Main 1:40 (4814), 2:40 (2227, added trip), 3:10 (2156). Nothing near 2:10 toward Main under any ID, so riders had 1:40 → 2:40 instead of every 30 minutes.
- It is the last trip of block `48-03`. None of the block's seven trips (6:30 a.m. to Rideau, 7:44 a.m. to Bayshore, 9:00 a.m. to Tunney's Pasture, 11:10 a.m. to Hurdman, 12:16 p.m. to Carleton, 1:12 p.m. to Hurdman, 2:10 p.m. to Main) appears in either feed that day: no bus reported any of them, and none has a single trip-update row.
- But the app was **off from 12:13:57 a.m. to 1:34:35 p.m.** (gaps between trip-updates polls: that one, then 2:00:52–2:03:03 and 2:03:34–2:06:56 p.m.). So the first five trips weren't watched at all and nothing can be said about them. The 1:12 p.m. trip to Hurdman was watched from 1:34 p.m. to its end and never appeared (`MISSING` by the rules, since the feed wasn't healthy since its start). What is known: the block's last two trips weren't run; whether the bus ran earlier in the day is unknown.
- (A first guess, that bus 4769 left service after its 1:10 p.m. trip to Hurdman and this was its next trip, was wrong: that trip is in another block.)

## False accusations found, and what happened to them

| Case | Cause | Now |
| --- | --- | --- |
| 4 Line 4 train `GHOST`s (Dec 4) | Trains aren't in the live feeds | Fixed: buses only |
| 20 `VANISHED` after a 30-min app outage (Dec 4) | Stop numbers from before the outage | Fixed: healthy since the first sighting |
| Routes 20, 34, 11 `VANISHED` (Dec 5) | Bus finished (or was short-turned) and moved on | Fixed: bus moved on → `COMPLETED` |
| Route 163 3:00 p.m. `GHOST` (Dec 5) | Run as an added trip with a new ID | Fixed: added trips matched to planned ones |
| Route 53 1:05 p.m. `GHOST` + 12:20 p.m. `VANISHED` (Dec 5) | Bus 4816 ran the 1:05 trip (first report 1:05:02, last 1:44:32, 1.96 km from its final stop at Baseline) while reporting the 12:20 trip's ID, which bus 4706 had already run | **Still a limitation.** Arrival sightings (Dec 11) wouldn't count it: the bus's last report was 1.96 km from the final stop, not within 0.3 km. The false `VANISHED` on the 12:20 trip is outside the check |
| Route 6 7:16 p.m. to Rockcliffe `GHOST` (trip `21277100`, Dec 5) | The same kind: bus 6621 ran it while reporting its previous trip's ID. Bus 6621's three trips were scheduled 6:02–7:01 p.m. to Greenboro (`1666100`), 7:16–8:12 p.m. to Rockcliffe (`21277100`, the "ghost") and 8:16–9:09 p.m. to Greenboro (`17340100`). Its positions reported `1666100` until **8:12:03 p.m.**, 71 minutes after that trip's scheduled end and 3 s after the ghost's, then `17340100` from 8:13:04 p.m. The trip-updates feed had named bus 6621 for the ghost trip since 6:34 p.m. (next stop 1) | Probably fixed by arrival sightings (Dec 11): the named bus kept the old ID until the trip's end. Not rechecked: the raw rows are only on the laptop |
| Route 10 1:40 p.m. to Hurdman, would-be `GHOST` (trip `13639010`, Dec 6) | Run by bus 2227 as added trip `-104914678` (start 1:40 p.m.); not matched because route 10 has two planned trips at 1:40 p.m. (the other, to Main, was run by bus 4814). Stayed `MISSING` only because of a restart during the trip | Fixed (Dec 6): added trips are matched to the only planned trip no other bus is running; after the fix `COMPLETED` with bus 2227 |
| 33 `GHOST`s on Dec 8–9 (e.g. route 45 Wed 9:00 p.m., route 58 Tue 6:26 p.m., route 34 Tue 9:08 p.m.) | The bus ran the trip while still reporting its previous trip's ID | Fixed (Dec 11): arrival sightings |
| Route 12 7:10 p.m. counted as seen too early (Dec 12) | Bus 6690 was finishing another trip that ends at the same stop | Fixed (Dec 12): skip a position whose reported trip ends there too. The final status (`COMPLETED`) happened to be right |
| Route 56 11:11 p.m. `GHOST` (trip `2063080`, Dec 13) | That skip caught a shuttle coming back later to a stop where its reported trip also ends | Fixed (Dec 14): not skipped once the bus had already been at that end and left |
| Route 10 2:40 p.m. to Main `GHOST` (trip `25801010`, Dec 6) | The same gap, with the feed healthy: bus 2227 ran it as added trip `-1648991245` (start 2:40 p.m.) while bus 4814 ran the other 2:40 p.m. trip, to Hurdman | Fixed by the same change: `COMPLETED` with bus 2227 since 6:09 p.m. |

## Known limitations

- **Stale trip IDs: what arrival sightings can't fix.**
   - A late bus whose IDs run behind makes the trips it skipped look run. Route 93, Mon Dec 14: bus 6489's first position was at 8:10 a.m., standing at Leitrim and reporting the 7:52 trip. It left at 8:25 and ran two trips on time under IDs two trips behind, so the 7:52 and 8:12 trips (most likely never run) show `COMPLETED`.
   - The "finishing another trip" skip looks at one position at a time, so a bus that switches its ID while standing at the stop gets through.
   - A bus that reports nothing until it is at the last stop stays a ghost (route 138, Dec 14, and 3 more on Dec 15–16). That's on purpose: it can't be told from a bus that skipped the trip.
   - Ideas: require the bus at the trip's **first** stop around its start too (needs a V8 migration); a trip reported by two buses means one of them is really on another trip.
- **"Moved on" uses each trip's last bus, and only planned trips** (`trip_statuses`). Idea: compute it from `vehicle_observations`, which also contains added trips.
- **Short turns count as `COMPLETED`** (route 11 on Dec 5: 3.2 km from its final stop, on its next trip 1 min later). Riders at the last stops lost service; a separate status would be a later feature.
- **Trips seen before an outage stay `TRACKED` for the rest of the day** ("can't tell"). Live case: route 39's 6:54 p.m. trip (`25013100`) on Dec 5, first seen 6:51 p.m., still `TRACKED` at 9:26 p.m. after the 7:00–7:04 p.m. outage.
- **Trips that end during an outage, or before the app's first start of the day, stay `MISSING`** ("can't tell"). On Dec 5, 55 of route 39's 59 `MISSING` trips were from 3:16 to 11:46 a.m. (all changed at 12:16:44 p.m., the app's first start). On Dec 6, after a night without the app, 1,437 trips were `MISSING` after their end at 2:17 p.m. The map (Dec 6) lists these as "not judged", apart from the trips that may still come ("late, not seen yet").
- **A cancelled trip that runs anyway stays `CANCELLED`.** On Dec 5 at 10:29 p.m., 5 of the 167 buses in `/api/vehicles/live` were reporting trips marked `CANCELLED` (routes 168, 58, 14, 12, 41), two of them moving; on Dec 6 at 2:55 p.m., 1 of 247. Whether those trips were really run, or the buses only reported the cancelled trip's ID, is to check.
- **76 of 328 buses had no trip update** in the snapshot, so their stop is unknown and they can only end as `COMPLETED`.
- **Raw observations are kept for 7 days** (nightly clean-up since Dec 7), so a case can be rechecked by hand only within a week.
- **One app instance assumed** (the in-memory "last run" time, and the `@Scheduled` jobs).

## Measurements

| Run | Trips decided per run | Time per run |
| --- | --- | --- |
| Fri Dec 4 night, first version | ~5,860 | 20–25 ms (first run with catch-up 264 ms) |
| Sat Dec 5, 12:16–2:14 p.m. (2 h, no restart, no errors) | ~10,000–10,550 | 27–71 ms (first run 101 ms) |
| After "bus moved on" (V5 index) | ~9,600 | 58–74 ms (first run 322 ms) |
| After added-trip matching, before V6 | ~9,000 | 183–264 ms (**first run 12,517 ms**) |
| After V6 index | ~8,740 | **45–57 ms** (first run 545 ms) |
| **Server**, Fri Dec 11, before the arrival check had trips to look at | – | 491–534 ms (first run 2,617 ms) |
| **Server**, Sat Dec 12 morning, arrival check reading whole tables | – | 1,748–2,488 ms |
| **Server**, Sat Dec 12, after the read window | – | 608–840 ms (first run 1,452 ms) |
| **Server**, Sat Dec 12 afternoon and evening | – | 136–175 ms |
| **Server**, Sat Dec 12, 9:33 p.m., after the cancelled and "another trip" skips | – | 216 ms (first run 2,092 ms) |
| **Server**, Mon Dec 14, after the shuttle fix (about 4,900 trips) | – | 601–640 ms (first run 2,604 ms) |

- Server runs (e2-medium, 2 shared vCPUs) spread more than laptop runs: 136–840 ms on Dec 12 alone. The log line times the whole run, not each statement, so the spread hasn't been broken down. The first run after a restart catches up on 12 hours and takes 1.5–2.6 s.
- Feed health during the Dec 5 run: healthy since 12:16:20 p.m. without a break until 7:00 p.m., through the restarts at 3:23, 5:31 and 6:26 p.m. (each gap under 2 minutes).
- App outages on Dec 5 longer than 2 minutes (gaps between trip-updates polls, from noon): **7:00:02–7:04:26 p.m.** (4 min 24 s) and **9:33:54–9:55:27 p.m.** (21 min 34 s).
- Dec 5 at 5:37 p.m. (Saturday, 4,723 bus trips planned): `CANCELLED` 25, `COMPLETED` 1,441, `DUE` 20, `GHOST` 4, `MISSING` 1,387 (mostly trips before the app started at 12:16 p.m.), `SCHEDULED` 1,532, `TRACKED` 311, `VANISHED` 3.
- Dec 5 at 10:22 p.m., from `GET /api/stats` (matches SQL exactly; adds up to the 4,723 trips planned): `COMPLETED` 2,647, `MISSING` 1,396, `SCHEDULED` 397, `TRACKED` 239, `CANCELLED` 37, `DUE` 3, `GHOST` 3 (route 25 ×2, route 6, the latter a wrong-ID false ghost), `VANISHED` 1 (route 86). 72 routes; most `MISSING` trips are from before the app's first start at 12:16 p.m.
- Fri Dec 4, the same evening: 7,438 trips (the bus-only plan for that day): `MISSING` 5,580, `COMPLETED` 1,685, `TRACKED` 139, `CANCELLED` 34, no `GHOST` (see "Verdicts survive a later outage").
- Sun Dec 6 (the app was off from 12:13:57 a.m. to 1:34:35 p.m.; while the map was being built it was stopped 2:00:52–2:03:03 and 2:03:34–2:06:56 p.m., and restarted about 2:28 p.m. with a gap under 2 minutes): 4,063 bus trips planned. At 2:17 p.m.: `GHOST` 0, `VANISHED` 0, `MISSING` 1,439 (2 still before their scheduled end). At 2:56 p.m.: `CANCELLED` 22 (route 6 ×6, route 20 ×4, routes 7 and 61 ×2). At 3:46 p.m.: `GHOST` 2 (both route 10: 2:10 p.m. to Main, real; 2:40 p.m. to Main, false), `CANCELLED` 26. At 6:09 p.m., after the matching fix and a restart: route 10's 2:40 p.m. trip `COMPLETED`; route 10's only ghost left is 2:10 p.m. to Main.
- Tracked trips vs buses: 318 vs 256 on Dec 5 at 2:14 p.m.; the difference is trips whose bus finished less than 15 min ago and already started the next one.

## Interview Q&A: the tracking runner

**How does the app turn live feed data into trip statuses?**
Every 30 seconds one transaction copies new sightings into the trip's row (first and last seen, which bus, the furthest stop reached), reads every unfinished trip with everything the rules need, asks the pure `decide` method for each, and saves only the statuses that changed. The rules have no database and no clock, so all of that plumbing is separate from the logic, and the plumbing is tested against a real PostgreSQL with Testcontainers.

**Why does each run re-read a few minutes of data it has already processed?**
So nothing is lost if a run is late, fails or the app restarts. Each copy statement only changes a row when the new value is newer or higher, so reading the same sighting twice changes nothing. The first run after startup reads 12 hours back; a first design read only the last 5 minutes every time, and would have turned every trip seen before the first run into a fake ghost.

**OC Transpo doesn't send the stop a bus is at. How do you tell a finished bus from a vanished one?**
From the trip-updates feed: the first stop prediction is the stop the bus is heading to. I checked a real snapshot first: it was exactly the next stop in 92% of running trips and lagged a few stops behind in 8%, so the app keeps the highest value seen. On real data the value also stops updating near the terminal, so "within 3 stops of the end" counts as finished. And if the same bus is reporting its next trip soon after going quiet, it finished, whatever the stop number says.

**What went wrong when you first ran it on live data, and how did you find it?**
Every accusation was checked by hand with SQL. Four ghosts were trains, which the feed doesn't cover, so the planner now only plans buses. Twenty "vanished" buses had stop numbers from before a 30-minute app outage, so `VANISHED` now needs the feed healthy since the trip was first seen. Three more were buses that had moved on to their next trip (32 m and 158 m from the terminal), and one ghost was run under a new trip ID. Each fix came with a worked example and a test.

**What happens to a ghost if the app restarts?**
At first, it was lost. The rules run on every unfinished trip every 30 seconds, and the ghost rule asked "has the feed been healthy since the trip was due, until now?". A 4-minute restart made that false, so the afternoon's ghosts turned back into "missing". I found it through the new API: the ghost list showed only the evening's trips, and all the afternoon's had changed at the same second, right after the restart. Now a verdict reached while the feed was watched is kept, and only a sighting or a cancellation can change it. A 21-minute outage later that evening left the ghosts in place.

**Did it find real ghost buses?**
Yes. On Friday night a route 41 trip at 11:05 p.m. never appeared in either live feed, not even as cancelled, and no bus covered it under another ID, so riders waited an hour. On Saturday one vehicle's whole schedule from 3:52 p.m. on never ran: four route 39 trips, two route 38 trips and the evening's route 25 trips, which halved route 39's service toward Place d'Orléans for two hours. On Sunday route 10's 2:10 p.m. trip to Main never ran, was never announced, and every other route 10 bus that afternoon is accounted for; the trip before it in the same vehicle schedule wasn't seen either while the app was watching.

**What can't it detect correctly?**
Most wrong-ID cases are fixed now (next question). What's left: a bus running a trip under the wrong ID that never reports near the last stop (route 53, Dec 5: last report 1.96 km away) stays a false ghost. And a late bus whose trip IDs run behind makes the trips it skipped look run. On Dec 14 a route 93 bus first appeared 18 minutes after its first trip's start and reported IDs two trips behind, so about 2 real ghosts showed as completed. Nothing in either feed tells that apart from a real run. A bus that switches its ID while standing at the last stop can also slip through, and a bus that reports nothing during a trip can't be told from a ghost. Another kind is already fixed: on Dec 6 a route 10 bus ran planned trips under new trip IDs, and the matching rule refused to connect them because two planned route 10 trips leave at the same minute, even though another bus was already running the other one. An hour later that made a false ghost; the rule now counts only trips no other bus is running, and the re-run matched all three of that bus's trips. Short turns count as completed. Each is documented with a real case and an idea for fixing it.

**How did you stop the false ghosts from buses reporting their previous trip's ID?**
First I measured the problem: on two weekdays I checked all 70 ghosts by hand against OC Transpo's own trip-updates feed and the named bus's positions. 33 had run, with the bus still reporting its previous trip. So I added a third kind of sighting rather than a new status rule. If the feed named a bus for the trip, and that bus reached the trip's last stop after its halfway point, having been at least 1 km away, the trip was seen. I built it from 4 real trips saved as test fixtures. The first real evening showed two cases I hadn't thought of: cancelled trips, and a bus still finishing another trip that ends at the same stop. The first Sunday showed one my fix caused, a shuttle coming back to that stop an hour later. Each became a condition and a test. Since then, all 87 ghosts flagged on three weekdays were real, against about half before.

**How did you keep the runner fast?**
By measuring every change. On the server the arrival check first took runs from 0.5 s to 2.5 s, because once real trips matched, PostgreSQL read both raw tables whole. Reading only from the earliest checked trip's start let it use the time indexes: about 10 ms for the statement. Before that, on the laptop: adding the "was this bus seen on another trip?" check took runs from ~30 to ~60 ms, and matching added trips took them to ~200 ms with a 12.5-second first run, because a uniqueness check scanned the whole table for each candidate. Two indexes (on the trip's last bus, and on service day + route + start time) brought runs back to 45–57 ms for ~8,700 trips.