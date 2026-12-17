# Deployment: running the detector 24/7

The app only gives useful verdicts while it runs without gaps. On Sun Dec 6 it was off from 12:13 a.m. to 1:34 p.m., so 1,437 trips could not be judged. This document covers moving it off a laptop onto a server that stays on: how old data is kept in check, the container image, the server, and what was measured on the way.

| Step | What | Status |
| --- | --- | --- |
| 10a | Retention: delete raw feed rows older than 7 days every night | **Done** (Dec 6) |
| 10b | `Dockerfile` for the app; measure its memory | **Done** (Dec 6) |
| 10c | Production Compose file (app + database), secrets from a host `.env` | **Done** (Dec 6) |
| 10d | Server: host, Docker, firewall, HTTPS | **Done** (Dec 7): **https://34-130-235-198.sslip.io** on Google Cloud |
| 10e | Run for a few days; README with live link and real findings | |

---

## 1. Retention of raw observations (10a)

### 1.1 Why

- The two raw feed tables grow every 30 seconds and nothing read them after 12 hours. On a server with a small disk, they would eventually fill it.
- Only these two tables are trimmed. The project's actual history is small and kept forever.

| Table | One row = | Kept | Who reads it |
| --- | --- | --- | --- |
| `vehicle_observations` | one bus in one saved poll | **7 days** | runner (rows since its last run, at most 12 h back after a restart), live map (newest poll only) |
| `trip_update_observations` | one trip in one saved poll | **7 days** | runner (cancellations, added trips, next stops) |
| `trip_statuses` | one verdict per trip per service day | forever | API, map |
| `feed_polls` | one fetch attempt | forever | feed health, outage history |

- Why 7 days: long enough to re-check a finding by hand (like route 10 on Dec 6) and still small on disk (section 1.4). It must stay well over the runner's 12-hour catch-up.

### 1.2 How it works

**One batch (`ObservationRepository`).** Postgres has no `DELETE … LIMIT`, so the statement first picks up to N ids of old rows, then deletes those ids:

```sql
DELETE FROM trip_update_observations
WHERE id IN (SELECT id
             FROM trip_update_observations
             WHERE received_at < ?
             LIMIT ?)
```

- `deleteOldVehicles(cutoff, batchSize)` / `deleteOldTripUpdates(cutoff, batchSize)` return how many rows they deleted.
- `<`, not `<=`: a row received exactly at the cutoff is kept.
- The `received_at` indexes from V3 serve the subquery (planned for this in Milestone 2).

**The loop (`ObservationRetention.deleteOlderThan(cutoff, batchSize)`).** Deletes one batch at a time and stops when a batch comes back short (fewer than `batchSize`, including 0). Returns `DeletedRows(vehicles, tripUpdates)` and logs one line.

- **No `@Transactional` on purpose.** Each `jdbcTemplate.update` commits on its own, so every batch is a short transaction. With one transaction around the loop it would be one giant delete again.
- `batchSize < 1` is rejected: with `LIMIT 0` every batch deletes 0 and the loop would never end.

**The schedule (`ObservationRetentionJob`).** `@Scheduled(cron = "${ghostbus.retention.cron}", zone = "${ghostbus.time-zone}")`, cutoff = `clock.instant().minus(keep)` from the `Clock` bean.

- Refuses at startup to keep less than 1 day, so a typo such as `PT7H` stops the app instead of deleting almost everything.

```yaml
ghostbus:
  retention:
    enabled: true
    keep: P7D               # at least 1 day: the runner reads back 12 h
    batch-size: 50000
    cron: "0 30 3 * * *"    # every night at 3:30 a.m. in ghostbus.time-zone
```

- Spring cron has 6 fields, seconds first.
- `spring.task.scheduling.pool.size` went from 4 to 5. There are now 5 jobs (schedule check, planner, poller, runner, retention), and each running job holds a thread.
- The job is off in every `@SpringBootTest` (`ghostbus.retention.enabled=false`) and in the `jpa-benchmark` profile.

**Example: the first night with something to delete, Sat Dec 12, 3:30 a.m.** Cutoff = Dec 5, 3:30 a.m. Ottawa time, so all of Friday Dec 4 goes:

```
trip_update_observations  149,492 rows → 50,000, 50,000, 49,492   (short → stop)
vehicle_observations       59,485 rows → 50,000,  9,485           (short → stop)
```

(149,492 rather than 199,492 because of the hand delete in section 1.6. The job only runs while the app is running at 3:30 a.m., so on a laptop that sleeps it usually doesn't.)

### 1.3 Tests (261 pass, Dec 6)

- `ObservationRepositoryTest` +5: old poll deleted and newer kept, the cutoff row kept, one call deletes at most one batch (328 rows with batch 100 → 100, 100, 100, 28, 0), the same for trip updates, each method touches only its own table.
- `ObservationRetentionTest` (6): several batches across both tables, rows that divide exactly into batches (328 = 4 × 82, then one empty batch), nothing old → `DeletedRows(0, 0)`, batch size 0 rejected, the job's cutoff is "now − keep" from a fixed `Clock`, and keep under a day is rejected.

### 1.4 Measured: size and growth (Dec 6, 8:33 p.m.)

**Table sizes** (`pg_total_relation_size`, i.e. table + indexes):

| Table | Rows | Table | Indexes | Total | Bytes per row |
| --- | --- | --- | --- | --- | --- |
| `trip_update_observations` | 935,326 | 83 MB | 27 MB | **110 MB** | 123 |
| `vehicle_observations` | 305,851 | 37 MB | 8.8 MB | **45 MB** | 155 |
| `trip_statuses` | 31,096 | 5.4 MB | 2.9 MB | 8.4 MB | 277 |
| `feed_polls` | 5,056 | 0.4 MB | 0.4 MB | 0.9 MB | 187 |

**Whole database: 807 MB** (8:37 p.m.). About 650 MB of it is the schedule and everything other than the observations.

**Rows per Ottawa day** (days the app ran only part of the time):

| Day | Trip-update rows | Saved polls | Rows per poll | Vehicle rows | Saved polls | Rows per poll |
| --- | --- | --- | --- | --- | --- | --- |
| Fri Dec 4 | 199,492 | 339 | 588 | 59,485 | 181 | 329 |
| Sat Dec 5 | 458,753 | 1,296 | 354 | 151,855 | 675 | 225 |
| Sun Dec 6 (to 8:33 p.m.) | 277,081 | 813 | 341 | 94,511 | 429 | 220 |

- **Vehicles are saved on about half the polls.** OC Transpo rebuilds the vehicle-positions feed about once a minute, and the poller skips a feed it already saved (Milestone 5). So a full day saves about 1,440 vehicle polls and 2,880 trip-update polls. The earlier figure of about 2.6M rows a day counted vehicles on every poll.
- **Weekends are much smaller:** about 345 trip updates and 222 vehicles per poll, against 588 and 329 on Friday.

**Estimated full day** (rows per poll × saved polls per day × bytes per row):

| | Weekday | Weekend |
| --- | --- | --- |
| Trip updates | 1.69M rows ≈ 208 MB | about 1.0M rows ≈ 122 MB |
| Vehicles | 0.47M rows ≈ 73 MB | about 0.32M rows ≈ 50 MB |
| **Total** | **about 2.2M rows ≈ 280 MB** | **about 1.3M rows ≈ 170 MB** |

- These are **upper bounds**. The rows per poll come from hours the app happened to run, mostly daytime, and nights have fewer buses. A real 24-hour day comes in 10e (to confirm).
- **7 days kept ≈ 1.7 GB at most.** Without retention: about 8 GB a month and growing.
- Kept forever: `trip_statuses` about 8,700 rows a day ≈ 2.4 MB a day ≈ 0.9 GB a year; `feed_polls` 5,760 rows a day ≈ 1 MB a day ≈ 0.4 GB a year.

**Predictions vs. results:**

| Prediction | Result | Verdict |
| --- | --- | --- |
| About 580 trip updates per poll | 588 Fri, 354 Sat, 341 Sun | right for weekdays only (forgot weekends) |
| 240–300 vehicles per poll | 329 Fri, 225 Sat, 220 Sun | range too narrow, same reason |
| 120–150 B per row | 123 and 155 | right |
| Trip updates about 2× vehicles | 2.4× | right |
| About 300 MB a day | about 280 weekday, 170 weekend | close for weekdays, partly by luck: counted vehicles on every poll |
| 2–3 GB kept with 7 days | about 1.7 GB at most | too high, same reason |
| Whole database 0.5–0.7 GB | 807 MB | too low (the schedule is bigger than expected) |

### 1.5 Measured: one batch

`EXPLAIN (ANALYZE, BUFFERS)` of one batch of 50,000 trip-update rows older than Dec 5, 3:30 a.m., inside `BEGIN … ROLLBACK` (Dec 6, about 9:44 p.m.):

```
Index Scan using idx_trip_update_observations_received_at → Limit 50,000    16 ms   find 50,000 old ids
Hash (4 MB)                                                                  25 ms   lookup table of those ids
Seq Scan on trip_update_observations (907,674 rows)                          43 ms   keep rows whose id is in it
Delete                                                                      142 ms   total (planning 7 ms)
```

- **142 ms per batch.** The prediction was 300–1,500 ms, about 2–10× too pessimistic.
- **A weekday night today:** about 34 trip-update batches + about 10 vehicle batches ≈ **5–6 s**.
- **To watch:** Postgres reads the whole table for each batch. With 7 days kept, the trip-update table will hold about 10–12M rows, so a batch could take about 0.5–1 s and a night **about 20–35 s** (estimate). Still fine at 3:30 a.m.; Postgres may also switch to primary-key lookups once the table is big. To confirm in 10e from the job's own log line.
- **Space on disk:** a `DELETE` doesn't shrink the files. Autovacuum later marks the space reusable, and new rows fill it. By default autovacuum starts when about 20% of a table's rows are dead, and one night deletes about 1/8 of the table, so it may only run every second night. The tables should settle at about 8–10 days' worth of space (to confirm in 10e).

### 1.6 Live checks and an accidental delete

**The job, live (Dec 6, 9:12–9:20 p.m.).** Nothing was older than 7 days (both tables `0`, 9:12:57 p.m.). With the temporary argument `--ghostbus.retention.cron=0 * * * * *`:

```
21:16:00  scheduling-4  Deleted 0 vehicle rows and 0 trip-update rows received before 2026-11-30T02:16:00.0016Z in 11 ms
21:17:00  scheduling-4  Deleted 0 … before 2026-11-30T02:17:00.0011Z in 3 ms
… once a minute through 21:20:00, 3 ms each
```

- Cutoff = now − 7 days, in UTC, as predicted. Polling and the runner carried on normally (the runner on `scheduling-5`, so the fifth thread was used).

**50,000 trip-update rows deleted by hand (Dec 6, about 9:20–9:40 p.m.).** While timing a batch with `psql`, one `EXPLAIN ANALYZE DELETE` ran **without its `BEGIN`**, so it committed. (`EXPLAIN ANALYZE` really runs the statement.)

- It happened in a mix-up with the pager (`(END)` screen, where pasted text is ignored) and closed terminal tabs.
- Two other attempts stayed open as `idle in transaction` (17 and 14 minutes) after their tabs were closed, because `psql` kept running inside the container. They held locks on the same rows, so the next attempt waited silently until they were ended with `pg_terminate_backend`, which rolled them back.

| | Before | After |
| --- | --- | --- |
| Oldest trip-update row | Dec 4, 2:58:41 p.m. | Dec 4, **3:29:41 p.m.** |
| Dec 4 trip-update rows | 199,492 | **149,492** |
| Oldest vehicle row | Dec 4, 2:58:41 p.m. | unchanged |
| `trip_statuses`, `feed_polls` | | unchanged |

- **Lost:** raw trip updates for Fri Dec 4, about 2:58–3:29 p.m. (about 60 polls of 840–859 trips; the prediction "about 3:45 p.m." used the day's average of 588 per poll and was wrong).
- **Not affected:** every verdict, all bus positions, the runner, the API and map (12 h at most), and the open checks (all Dec 5, or in `trip_statuses`). The first-run measurements from those minutes are already written in NOTES.md. The nightly job would have deleted these rows on Dec 12 anyway.
- **The safe way to time a delete by hand:** `\pset pager off` first, then all three statements **on one line** (`BEGIN; EXPLAIN (ANALYZE) DELETE …; ROLLBACK;`), and check for `idle in transaction` sessions before leaving.

### 1.7 Server size, so far

| What | Size |
| --- | --- |
| Schedule and the rest (today) | about 0.65 GB |
| Observations, 7 days kept | at most about 1.7 GB (plus the space autovacuum hasn't reused yet) |
| `trip_statuses` + `feed_polls` | about 1.3 GB a year |
| **First year** | **under 5 GB** |

- A 20–30 GB disk is plenty, so disk doesn't decide the server size. Memory will (measured in 10b).

---

## 2. The container image (10b)

`Dockerfile` (project root), two stages:

```
build   eclipse-temurin:25-jdk   mvnw + pom + src → ./mvnw -B -DskipTests package → app.jar   (thrown away)
final   eclipse-temurin:25-jre   app.jar only, run as user ghostbus (uid 10001)                 (shipped)
```

- `sed -i 's/\r$//' mvnw`: a Windows checkout can give the wrapper Windows line endings, which Linux can't run.
- `RUN --mount=type=cache,target=/root/.m2`: Maven's downloads are kept between builds but never put in the image.
- Tests are skipped in the image build because they need Docker (Testcontainers); CI runs them.
- `.dockerignore` keeps `.env`, `target`, `.git`, `.idea`, `data`, `docs` and `http` out of the build context (750 kB sent).

**Measured (Dec 6):**

| | Result |
| --- | --- |
| First build | 86 s (Maven 51.6 s) |
| Rebuild, nothing changed | 2 s (every step `CACHED`) |
| Image | 171 MB compressed (content size); 589 MB disk usage |
| Memory, app running about 3 min | **385 MiB** (`docker stats`) |

- Inside a container `localhost` is the container itself, so the database address comes from an environment variable (`SPRING_DATASOURCE_URL=jdbc:postgresql://db:5432/…`). Environment variables override `application.yaml`.
- The API key is passed at run time (`-e OCTRANSPO_API_KEY` copies it from the host); it is not in the image (`docker image inspect … --format "{{.Config.Env}}"`).
- Spring Boot's Docker Compose support isn't in the packaged jar (no "Using Docker Compose file" line).

## 3. App and database together (10c)

`compose.prod.yaml` starts PostGIS and the app with one command: `docker compose -f compose.prod.yaml up -d --build`.

| Setting | Why |
| --- | --- |
| `restart: unless-stopped` (both) | Docker restarts them after a crash or a reboot |
| `${DB_PASSWORD:?…}`, `${OCTRANSPO_API_KEY:?…}` | Compose refuses to start without them: no weak defaults on a server |
| `healthcheck` (`pg_isready`) + `depends_on: condition: service_healthy` | The app waits until Postgres accepts connections |
| No `ports` on `db` | The database can't be reached from outside |
| `mem_limit: 1g` + `-XX:MaxRAMPercentage=75` | Java may use up to 768 MB, room above the 385 MiB measured. Changed on the server: 60% from Dec 10, 1.5 GiB from Dec 15 (section 4.3) |
| `name: ghostbus-prod` | Its own network and volume, separate from the dev database |

- Secrets live in a git-ignored `.env` next to the file.
- **First start on an empty database (Dec 6, 10:36 p.m.):** database healthy after 11 s, 6 migrations, schedule import 38.5 s (3,490,913 stop times). The planner's first run (30 s after startup) came before the import finished, so the first plan only appears at its next run 15 minutes later. That only happens on a brand-new database.

## 4. Server (10d)

### 4.1 First try: Azure for Students (blocked by quota)

Azure for Students was activated on Dec 6 (US$143 credit, valid to Dec 6, 2027, renewed yearly only while a student). Creating a VM failed:

| Size | Family quota (Canada Central) | Offered to the subscription? |
| --- | --- | --- |
| B1ms, B2als_v2, B2ls_v2 (B series) | 4 / 10 / 10 | No (`NotAvailableForSubscription`) |
| DS1_v2, D2s_v3 | 4 | No |
| D2als_v7 (2 vCPU, 4 GiB, US$65.41/month) | **0** | Yes |

- Canada East and East US 2 gave the same result. The total regional limit is 6 vCPUs.
- The automatic quota request for 2 vCPUs of `StandardDalsv7Family` in Canada Central was rejected (Dec 6, 11:07 p.m.), and a support request isn't possible: "Your subscription isn't eligible for a quota increase" unless it is upgraded to Pay-As-You-Go.
- **Conclusion: Azure for Students can't run a VM for this account.** Options: a small VPS (DigitalOcean 2 GB in Toronto, $12/month after its free credit), or Azure managed services paid from the credit (App Service or Container Apps plus Azure Database for PostgreSQL).

### 4.2 Google Cloud free trial (live since Dec 7, 2026)

- **Why:** the free trial gives US$300 (shown as $427 in the account's currency) for 90 days, and Google doesn't charge when it ends: the VM is stopped unless the account is upgraded by hand. Data can be recovered for 30 days after that. A card is needed only to verify identity.
- **Trial ends March 8, 2027.** Before then: record a demo, export a `pg_dump`, then let it stop or move to a small VPS.

| Setting | Value |
| --- | --- |
| VM | `ghostbus-vm`, **e2-medium** (2 shared vCPU, 4 GB), zone `northamerica-northeast2-b` (Toronto), about $29/month from the credit |
| Disk | 20 GB balanced persistent disk, Ubuntu 24.04 LTS (x86-64) |
| IP | **34.130.235.198**, promoted to static (`ghostbus-ip`) |
| Firewall | HTTP and HTTPS allowed (network tags `http-server`, `https-server`); SSH through Google's SSH-in-browser |
| Docker | 29.10.1, Compose v5.8.1 (`curl -fsSL https://get.docker.com \| sudo sh`, user added to group `docker`) |
| Address | **https://34-130-235-198.sslip.io** (sslip.io turns the name into the IP; no domain to buy) |

**HTTPS:** a third Compose service, `caddy:2`, listens on 80/443 and forwards to `app:8080` (`Caddyfile`: `{$SITE_ADDRESS} { reverse_proxy app:8080 }`). Caddy got a Let's Encrypt certificate by itself in about 3 s (TLS-ALPN challenge checked from 7 places). The app's port is now published only as `127.0.0.1:8080`, so the only public way in is through Caddy.

**Deploying:** the server clones the public repo; `.env` (`DB_PASSWORD` from `openssl rand -base64 24`, `OCTRANSPO_API_KEY`, `SITE_ADDRESS`) is created by hand with `chmod 600`. Update: `git pull && docker compose -f compose.prod.yaml up -d --build`.

**First start on the server (Dec 7):**

| | Laptop (Dec 6) | Server |
| --- | --- | --- |
| Image build | 86 s | 60 s (`Built 59.7s`) |
| Schedule import (3,490,913 stop times) | 38.5 s | **117 s** (stop times 97 s): shared CPU and network disk |
| First poll | | 12:09:27 p.m.: 317 vehicles, 564 trips |
| Map | | 12:19 p.m.: 317 buses, green, 7,438 bus trips planned (Monday), 28 announced cancelled |

- The app restarted when Caddy was added (port change), and "healthy since" stayed at 12:09:27 p.m. because the gap was under 3 minutes. The restart also ran the planner with the schedule already loaded, so trips appeared at once.

### 4.3 Running 24/7: the first days (checked Dec 10, 2026)

| Check | Result |
| --- | --- |
| Polls per full day | 2,856 (Dec 8), 2,855 (Dec 9) per feed: a poll takes about 0.5 s on top of the 30 s fixed delay |
| Gaps over 2 minutes since Dec 7, 12:09 p.m. | **none** |
| Failed polls | trip updates 14 / 28 / 17 a day (Dec 8–10), vehicles 0–8: **68 × HTTP 400** from OC Transpo's API, 3 download errors. Single failures; the next poll 30 s later succeeds |
| Disk | 9.3 GB of 19 GB used (Dec 10) |
| Memory | app **988 MiB of its 1 GiB limit**; database 230 MiB; Caddy 15 MiB |

**The app was killed twice for memory.** The kernel log (`sudo dmesg -T`) shows `Memory cgroup out of memory: Killed process … (java)` on Dec 9 at 12:21 a.m. and 6:22 p.m. (Ottawa), at about 1,000 MiB. Docker restarted it within seconds (`restarts=2`), so the gap check didn't see it. Both came about 1 minute after a 6-hourly schedule *check*; no schedule was imported then (`feed_versions`: only Dec 7 and Dec 8, 12:19 a.m., `S1000531--`). The thread that hit the limit was an `HttpClient` worker, so the likely cause is the 50 MB zip download on top of a process already near the limit (to confirm). Java with `MaxRAMPercentage=75` uses up to 768 MB of heap plus about 250 MB of its own overhead, which is the whole 1 GiB.

- **Fix (Dec 10, 10:40 p.m.):** `-XX:MaxRAMPercentage=60` (heap up to about 614 MB, about 410 MB for the rest of the 1 GiB). Check: `sudo dmesg -T | grep -c "Killed process"` stays at 2.
- **Correction (Dec 15):** these docs said the Dec 10 fix also raised `mem_limit` to 1536m. It didn't: commit `d155d31` only changed 75 → 60, and the limit stayed **1 GiB until Dec 15** (see "Checked Dec 15" below).

**Checked again Dec 11, 12:10 p.m.:**
- **Memory fix held through a real schedule import.** The server imported OC Transpo's new schedule `S1000532--` (valid Dec 11 to Jan 23; 4,175,634 stop times, about 20% more than `S1000531--`) at 4:43 a.m., and the kill count is still **2**.
- **First feed gap not caused by us:** the trip-updates feed answered **HTTP 400 six times in a row**, 3:54:57 to 3:57:28 a.m., so there was no successful trip-updates poll for **3 min 31 s** (3:54:27 to 3:57:58). Vehicle positions had no gap, and nothing was killed, so the app kept running and OC Transpo's API was refusing requests. Because health needs both feeds no more than 3 minutes old, "healthy since" restarted at 3:58:28 a.m. Trips whose whole run overlapped those minutes stay "not judged"; at 4 a.m. few buses run.
- **Deploy with V7 (12:06 p.m.):** image rebuilt in 41 s (Maven 35.4 s with cached dependencies); migration applied in 27 ms. "Healthy since" stayed at 3:58:28 a.m. (the restart gap was under 3 minutes). Dec 10 and Dec 11 rows were planned before V7, so they have no last-stop coordinates; Sat Dec 12 is the first full day with them (to confirm).

**Checked Dec 12, about 11 a.m.:**
- Two more trip-updates gaps, vehicle positions unaffected, kill count still 2: **1:29:24 to 1:31:55 a.m.** (2 min 31 s, under the 3-minute health limit) and **9:12:56 to 9:18:31 a.m.** (5 min 35 s), so "healthy since" restarted at 9:19 a.m. Whether these were HTTP 400s again is to confirm (`feed_polls.http_status`).
- Sat Dec 12 is the first day planned with last-stop coordinates: 4,723 of 4,723 trips.
- The arrival check first read both raw tables in full once trips had locations (runner 1.7–2.5 s per run); fixed the same morning by limiting the reads to recent rows (statement 10 ms, runner about 0.6 s). Details in `claude/HANDOFF.md` → stale-trip-ID fix, step 4b.

**Checked Dec 12, about 9 p.m.:**
- Statuses for Sat Dec 12 add up to the 4,723 planned trips: 3,708 `COMPLETED`, 647 `SCHEDULED` (still to run), 268 `TRACKED`, 60 `CANCELLED`, 17 `VANISHED`, 11 `DUE`, **10 `GHOST`**, 2 `MISSING`.
- Runner runs during the afternoon and evening: 136–175 ms.
- The arrival check marked **6 trips** as seen (one per log line, "1 seen arriving"). Hand-checked: **1 right, 1 wrong, 4 should have been skipped** (section 5). Fixed and deployed at 9:33 p.m. (commit `Skip cancelled trips and arrivals that belong to another trip`, 281 tests); first run after the restart 2,092 ms (12 h catch-up, "0 seen arriving"), then 216 ms.

**Checked Dec 14, about noon:**
- Sun Dec 13, final: 4,063 trips = 3,980 `COMPLETED`, 43 `CANCELLED`, **21 `GHOST`** (20 real, section 5), 12 `TRACKED`, 5 `VANISHED`, 2 `MISSING`. Kill count still 2.
- The retention job ran at 3:30 a.m. and deleted 0 rows in 9 ms: the server's data starts Dec 7, 12:09 p.m., after the cutoff (Dec 7, 3:30 a.m.). **The first night that really deletes is Dec 15.**
- **A health restart without a poll gap:** 8 trip-updates polls failed overnight (HTTP 400, 12:50 to 4:23 a.m.), and no stretch without a successful poll was over 3 minutes (longest: 12:49:30 to 12:51:31 a.m.), yet "healthy since" restarted at **1:55:25 a.m.** Health counts the feed's own timestamp, not our polls: no new trip-updates feed arrived for 2 min 30 s (1:52:54 to 1:55:25), and the one before was already about 40 s old when it arrived, so it was more than 3 minutes old. Gap checks must therefore look at `feed_timestamp` (each new timestamp's first download, its age then, and the time since the previous one), not only at failed polls.
- Deploy of fix 3 (11:57 a.m., section 5): first run 2,604 ms (catch-up), then 601–640 ms on a Monday (about 4,900 trips). "With new sightings" alternates between 318 and 0 from one run to the next, because the vehicle feed changes about once a minute.

**Checked Dec 15, about 10 a.m.:**
- **Memory:** app **842 MiB of its 1 GiB limit** (82%), kill count still **2**: the 60% heap share alone held for 5 days, including the Dec 11 schedule import. The limit was still 1 GiB, not the 1.5 GiB these docs claimed.
- **Raised to 1.5 GiB (Dec 15, about 10:40 a.m.):** `mem_limit: 1536m` (commit `Give the app 1.5 GiB on the server`), heap up to about 920 MB. The VM has 3.8 GiB and the database uses about 340 MiB. The image came from cache (build 1.9 s), and only the app restarted.
- **First retention night that really deleted:** "Deleted 238625 vehicle rows and 768620 trip-update rows received before 2026-12-08T08:30Z in 30379 ms". About 1.0 M rows in 21 batches is about 1.4 s a batch, **10× the 142 ms measured on the laptop** (section 1.5). It's still fine for a 3:30 a.m. job, and later nights to watch.
- **Mon Dec 14, final:** 7,446 trips = 7,273 `COMPLETED`, 128 `CANCELLED`, **24 `GHOST`** (all real, plus about 2 missed: section 5), 16 `VANISHED`, 4 `TRACKED`, 1 `MISSING`.

**Checked Dec 17, about noon:**
- **Memory:** app **1.13 GiB of 1.5 GiB** (75%) two days after the raise, kill count still **2**. My prediction (800–1,000 MiB) was wrong: the heap may grow to about 920 MiB (60%) before collecting hard, plus about 250 MiB of Java's own overhead, so about 1.17 GiB is where it settles.
- **Retention, two full weekdays deleted:**
  - Dec 16: 383,833 vehicle and 1,248,771 trip-update rows (1.63 M, 33 batches) in 53.6 s.
  - Dec 17: 380,306 and 1,291,452 (1.67 M, 34 batches) in 83.3 s.
  - That's about 1.6 s, then 2.5 s, per batch. Section 1.5 estimated 0.5–1 s with 7 days kept, so it's slower than estimated and still growing. Fine at 3:30 a.m.; to watch.
- **Database 2,533 MB:** `trip_update_observations` 1,190 MB, `stop_times` 685 MB, `vehicle_observations` 470 MB, `shapes` 119 MB, `trip_statuses` 24 MB. The two raw tables (1.66 GB with 7 days kept) match the Dec 6 estimate of at most about 1.7 GB (section 1.4). Each night now deletes about one day's worth, so they should stay this size.
- **Disk: 14 GB of 19 GB used** (prediction 10–13 GB: wrong).
  - The difference was Docker's build cache: 2.7 GB, of which 2.1 GB was left over from the deploys since Dec 7. Images were 1.68 GB, volumes 2.78 GB.
  - `docker builder prune -f` reclaimed 2.04 GB, leaving **12 GB used, 6.9 GB free**. Repeat it every few deploys.
- **Tests: 283 pass** (laptop, Dec 17). JaCoCo: **87.5% of instructions, 84.6% of branches**. Without the `benchmark` package, which only runs with its profile, that's 91.1% and 86.5%.

## 5. First findings: ghosts on fully watched weekdays

| Day | Bus trips | Flagged `GHOST` | Vanished | Cancelled (announced) | Completed |
| --- | --- | --- | --- | --- | --- |
| Tue Dec 8 | 7,446 | 35 | 18 | 140 | 7,243 |
| Wed Dec 9 | 7,438 | 35 | 21 | 235 | 7,131 |
| Mon Dec 14 (with the fix) | 7,446 | 24 | 16 | 128 | 7,273 |
| Tue Dec 15 (with the fix) | 7,444 | 25 | 28 | 209 | 7,174 |
| Wed Dec 16 (with the fix) | 7,438 | 38 | 20 | 152 | 7,213 |

**Every flagged ghost was checked by hand** (Dec 10) against OC Transpo's own trip-updates feed and the named bus's positions:

| Evidence | Ghosts | Verdict |
| --- | --- | --- |
| The trip-updates feed never named a bus (23 with no rows at all, 1 with timetable predictions only) | 24 | **Real**: OC Transpo had dropped the trip without announcing it. Includes all six morning trips of block 20-01 (Tue 4:36–10:49 a.m.) and route 18's 11:45 p.m. on Wed |
| A bus was named but never reported a position during the trip (e.g. bus 6681, all three route 39 trips Wed 6:40–7:41 p.m.) | 9 | **Real**: assigned on paper only |
| The named bus was elsewhere and never came within 4 km of the trip's last stop (route 86 Tue 2:24 p.m., route 165 Wed 5 p.m.) | 2 | **Real** |
| The named bus reached the trip's last stop (within 0.3 km), while still reporting **its previous trip's ID**, which had already ended | 33 | **False ghost**: the trip ran, the bus never switched its trip ID |
| Unclear (bus appeared late, 0.8 km from the end; or sat at the end stop) | 2 | Not counted |

- **Confirmed ghosts: about 21 on Tue Dec 8 and 14 on Wed Dec 9** (0.3% and 0.2% of bus trips). The app flags 35 a day; about half are the stale-ID pattern.
- **The stale-ID pattern:** route 45 (Wed 9:00–9:35 p.m.): bus 4838 reported the 8:35 p.m. trip for four short runs; route 58 (Tue 6:26–7:25 p.m.): bus 4700 reported the 5:32 p.m. trip for an hour; route 34 (Tue 9:08 and 9:36 p.m.): bus 4657 still reported its previous trip on **route 39** (an interlined block). One case (route 51, Tue 6:34 a.m.) was a bus on an added trip (`-1082007003`) that the matching rule didn't pair.
- **The fix (deployed Dec 11–12):** treat a never-seen trip as run when the trip-updates feed names a bus for it **and** that bus reports a position within about 0.3 km of the trip's last stop between its halfway point and end + 15 minutes, having been at least 1 km away before. On Dec 8–9 that rule would clear the 33 false ghosts and keep all 35 real ones; the two unclear ones would need a decision.
- **First day with the fix (Sat Dec 12), checked by hand at 9 p.m.:** it marked 6 trips as seen.
  - **Right (1):** route 75, 8:06 p.m. (`4436070`): bus 6675 waited at Barrhaven Centre until 8:06, drove in steadily (15.2 → 0 km) and reached Tunney's Pasture at about 8:44 (scheduled end 8:48), reporting its old trip `3562070` the whole way. The stale-ID case the fix was built for.
  - **Wrong (1):** route 12, 7:10 p.m. (`14339070`): bus 6690 was finishing **another trip that ends at the same stop** (`13916070`, route 12, 5:40 → 6:20 p.m., an hour late) and sat at Blair from 7:21 to 7:31. It was already named for its next trip, so at the halfway point (7:29:30) the fix counted it. The bus then drove to Parliament and ran the trip under its own ID from 7:39, so the final verdict (`COMPLETED`) happened to be right.
  - **Should have been skipped (4):** routes 10, 75, 11 and 12 (1:35, 2:45, 4:42 and 5:44 p.m.) were already `CANCELLED` 13 to 54 minutes before they were marked. Their status didn't change (the runner never re-judges a cancelled trip), but their sighting columns are now filled; left as they are.
  - **Fix (deployed 9:33 p.m.):** the check skips `CANCELLED` trips, and ignores a position if the trip the bus is reporting at that moment also ends within 0.3 km of this trip's last stop. Checked on today's six: route 12's reported trip ends 0.00 km away (skipped), route 75's 15.24 km away (kept). Where it errs, it errs safe: on a loop route a real stale-ID trip can be skipped and stays a ghost, as before the fix.
  - **First night after that (checked Sun Dec 13, 12:40 p.m.): 4 trips marked, all 4 right.** Route 5 (10:36 p.m.), route 90 (10:55 p.m.), route 14 (12:30 a.m.), route 105 (2:45 a.m.); none cancelled. In each, the bus was reporting the same route's previous trip in the other direction, which ended 0.00–0.13 km from this trip's **first** stop (and 5.7–10.8 km from its last), then drove the whole trip: 28–41 positions, starting 5.7–10.6 km from the last stop. Two more trips first seen after their halfway point that morning (route 36 10:33 a.m., route 7 10:03 a.m.) came from added-trip matching, more than 15 minutes after their end, not from this check.
- **Sun Dec 13, the first full day with both fixes, checked by hand on Dec 14:** 21 trips flagged `GHOST`.
  - **20 real:** 19 never had a bus named in the trip-updates feed, several in runs like dropped blocks (route 6 at 6:53, 7:40 and 8:40 a.m.; route 18 at 1:34 and 2:27 p.m.; route 30 at 6:15 and 6:50 p.m.; route 11 at 8:50 and 10:50 p.m.); route 39 at 5:08 p.m. had its bus 11.8 km away.
  - **1 false, caused by the Dec 12 rule:** route 56 at 11:11 p.m. (`2063080`), a shuttle between Tunney's Pasture and Inglewood / Macfarlane. Bus 6477 reported route 62's 9:35 p.m. trip (`2378080`, ending at Tunney's Pasture C) from 10:50 to 11:40 p.m. It ran the 10:59 trip out to Inglewood (marked by the fix) and the 11:11 trip back to Tunney's Pasture E, within 0.3 km of the route 62 trip's end, so the rule took it for "finishing the route 62 trip".
  - **The fix marked 2 trips, both right:** route 111 at 10:20 p.m. (bus 4642 still reporting a route 116 trip that ended 0.02 km from this trip's first stop) and route 56 at 10:59 p.m. (bus 6477, the route 62 trip ended 0.08 km from its first stop).
  - **Confirmed ghosts: 20 of 4,063 trips (0.5%).**
- **Fix 3 (deployed Dec 14, 11:57 a.m.):** the "finishing another trip" skip no longer applies when the bus, still reporting that trip, had already been at its end and then at least 1 km away: the other trip was over, and this is a later trip back to the same stop. Route 12 (Dec 12) is still skipped: bus 6690 reported `13916070` from 6:33 p.m. and first reached Blair at 7:21 p.m. Sunday's route 56 ghost stays (past days aren't rewritten).
- **Mon Dec 14, the first full weekday with all three fixes, checked by hand on Dec 15:** 24 trips flagged `GHOST`, **all 24 real**.
  - **19** never had a bus named in the trip-updates feed, again often in runs: route 12 at 4:02, 4:43 and 5:24 a.m.; five route 13 trips from 6:14 to 7:41 a.m.; three on route 14; two on route 44.
  - **4** had a named bus that never came within 0.3 km of the last stop: route 56 at 10:59 a.m. (1.58 km), route 226 at 5:20 p.m. (4.30 km), route 153 at 5:30 p.m. (no positions), route 81 at 7:02 p.m. (8.67 km).
  - **Route 138 at 8:05 a.m.** (`17723090`, St-Louis Residence → Place d'Orléans): bus 2190 was named, but it first reported at 8:38, 11 minutes after the trip's scheduled end, already standing at the trip's last stop. It then left the other way to run the 8:40 trip. The "at least 1 km away before" condition kept it from counting: right.
  - **The fix marked 5 trips:** route 21 at 7:10 a.m. (right: bus 6609 still reporting a route 226 trip that ended 0.03 km from this trip's first stop); route 138 at 8:40 a.m. (right: bus 2190 left Place d'Orléans at 8:38 and reached St-Louis Residence at 9:01, scheduled 9:02, reporting two added trips); route 41 at 7:30 p.m. (probably right: bus 6522 drove in from 6.98 km under a route 25 trip); route 93 at 8:25 and 8:45 a.m. (probably right, below).
  - **Route 93 (bus 6489), 2 missed ghosts:** the block has four trips between Leitrim and Bank / Rotary (7:52, 8:12, 8:25, 8:45 a.m.), but the bus first appeared at 8:10, standing at Leitrim and reporting the 7:52 trip (`1745090`). It left at 8:25:10, the 8:25 trip's start, and ran two trips on time while its trip IDs stayed two trips behind. So the 7:52 and 8:12 trips most likely never ran, but they show `COMPLETED` because the bus reported their IDs.
  - **Confirmed ghosts: 24 flagged, all real, plus about 2 missed, so about 26 of 7,446 trips (0.35%).**
- **Known limitation: stale IDs can hide a ghost.**
  - A late bus that reports an earlier trip's ID makes that trip look run. Nothing in the trip-updates or vehicle feeds tells it apart from a real run.
  - The Dec 12 skip is also checked one position at a time. At 8:47 bus 6489 reached Bank / Rotary reporting `1745090`, which ends there (skipped). At 8:48, still at the stop, it already reported `17717090`, which ends at Leitrim (allowed). A bus that switches its ID while standing at the stop gets through.
  - Here that happened to give the right answer for our trip. On route 12 (Dec 12) the same pattern would give a wrong one.
- **Tue Dec 15 and Wed Dec 16, sorted by evidence on Dec 17 (one query, then the last 3 by hand):** 25 and 38 flagged, **all 63 real**.
  - **No bus ever named in the trip-updates feed: 18 and 34.** Wednesday's came in runs, like dropped blocks: route 10 ×7 (4:59–10:41 p.m.), route 30 ×5 (8:22–10:59 p.m.), route 12 ×4 (4:49–8:37 p.m.), route 112 ×3 (1:04–2:34 p.m.).
  - **Named bus never reported a position: 1 and 2. Named bus never within 0.3 km of the last stop: 5 and 0.**
  - **Named bus within 0.3 km of the last stop: 1 and 2, all real.** These were route 70 on Tue at 4:09 p.m. (bus 6544), route 261 on Wed at 7:03 a.m. (bus 2149) and route 173 on Wed at 5:30 p.m. (bus 4636).
    - In each, the bus's first position came at or after the trip's scheduled end, already at the last stop, while it reported another trip that ends 3.6–5.9 km away.
    - It had never been 1 km away before: it pulled in to start its next trip, like route 138 on Monday. The "at least 1 km away before" condition kept these from counting.
    - My prediction (at least 2 of the 3 skipped as "finishing another trip there") was wrong: none were.
  - The fix marked 13 and 5 trips as run that would otherwise have been ghosts. These weren't checked by hand.
  - **Confirmed ghosts: 25 of 7,444 trips (0.34%) and 38 of 7,438 (0.51%).**
- **Idea for later: a first-stop rule.** Count a trip only if the named bus was near its **first** stop around its start and then reached its last stop. It fits every hand-checked case so far: route 12 skipped; routes 56, 75, 93 and 138 counted. It needs each trip's first-stop location saved (migration V8, the planner, the SQL and its tests).
- Cancellations were much higher than expected: 140 and 235 a day on Dec 8–9, then 128–209 on Dec 14–16 (prediction 20–60).

**Before and after the fix**, every flagged ghost checked (Dec 8–9 and 13–14 by hand; Dec 15–16 by evidence query, with the 3 closest cases by hand):

| Day | Flagged `GHOST` | Real | False | Missed (real ghosts shown as run) |
| --- | --- | --- | --- | --- |
| Tue Dec 8, before the fix | 35 | about 21 | about 14 (mostly stale IDs) | not checked |
| Wed Dec 9, before the fix | 35 | about 14 | about 21 (mostly stale IDs) | not checked |
| Sun Dec 13 | 21 | 20 | 1 (route 56; fixed on Dec 14) | not checked |
| Mon Dec 14 | 24 | 24 | 0 | about 2 (route 93, stale IDs) |
| Tue Dec 15 | 25 | 25 | 0 | not checked |
| Wed Dec 16 | 38 | 38 | 0 | not checked |

Before the fix about half of the flagged ghosts were false. Since Dec 14, all 87 flagged on three weekdays were real.
- Queries used: see `claude/HANDOFF.md` → how-tos.

---

## Interview Q&A

**Why delete old observations at all?**
About 2.2M raw rows arrive on a weekday (about 280 MB), and after 12 hours no code reads them: the runner catches up at most 12 hours after a restart, and the map only reads the newest poll. The verdicts in `trip_statuses` are the real history, at about 2.4 MB a day, and those are kept. Keeping 7 days of raw rows leaves time to re-check a finding by hand and caps them at about 1.7 GB.

**Why delete in batches of 50,000 instead of one `DELETE`?**
A single delete would work at 2M rows, and in Postgres it wouldn't block the poller's inserts. Batches keep each transaction short, so a failure loses one batch instead of the night's work, the disk load is spread out, and the log shows progress. One batch took 142 ms on the real data, so a weekday night is a few seconds today.

**Postgres has no `DELETE … LIMIT`. How do you delete one batch?**
A subquery picks up to 50,000 ids with `received_at` before the cutoff, using the `received_at` index, and the `DELETE` removes those ids. The method returns how many rows it deleted, and a batch that comes back short tells the loop to stop.

**Why is there no `@Transactional` on the loop?**
With one transaction around it, all the batches would commit together, which is the giant delete again, just slower. Without it, each `JdbcTemplate.update` commits on its own. I also saw what a long open transaction does: a forgotten `psql` session that had deleted rows without committing made a second delete on the same rows wait silently for 14 minutes.

**What stops a bad setting from deleting everything?**
The job refuses to start with `keep` under one day, so a typo such as `PT7H` (7 hours) stops the app at startup. A test covers it. The cutoff comes from an injected `Clock`, so a test can check "now − 7 days" exactly without waiting a week.

**Does deleting rows free disk space?**
Not directly. Postgres marks deleted rows dead, autovacuum later makes their space reusable, and new rows fill it, so the files stop growing instead of shrinking. `VACUUM FULL` would shrink them but locks the table while it rewrites it, which a 24/7 poller can't accept. I expect the tables to settle at about 8–10 days' worth of space and will check that on the server.

**How did you size the server?**
From measurements, not guesses: bytes per row from `pg_total_relation_size` (123 and 155), rows per saved poll per day from the data, and the fact that vehicles are only saved on about half the polls. That gives under 5 GB in the first year, so disk isn't the constraint; memory is measured separately once the app runs in a container.

**Why a two-stage Dockerfile?**
Compiling needs the JDK, Maven, every library and `protoc`; running needs only a Java runtime and the jar. The first stage builds the jar and is thrown away; the final image is the JRE plus the jar, run as an ordinary user. It's smaller (171 MB compressed) and has no source code or build tools in it.

**How does the same image run on a laptop and a server?**
Everything that differs comes from environment variables, which override `application.yaml`: the database address (`db:5432` inside Compose, `localhost:15432` from IntelliJ), the database password and the API key. The image itself never contains a secret; `.dockerignore` keeps `.env` out of the build, and Compose refuses to start if a secret is missing.

**How did you choose the server size?**
From measurements: the app used 385 MiB in a container, so it gets a 1 GB limit with 75% for the Java heap, plus Postgres; disk is under 5 GB in the first year with 7-day retention. That pointed to a 2 GB server. Azure for Students then turned out to offer only sizes with zero quota, which is its own lesson: check quotas before planning around a cloud's free tier. It runs on a Google Cloud e2-medium (4 GB) on the free trial instead.

**How is HTTPS set up?**
Caddy runs as a third container in front of the app on ports 80 and 443 and gets and renews a Let's Encrypt certificate by itself. The app's own port is bound to the server's loopback address only, so the internet can reach it only through Caddy. The address uses sslip.io, a free DNS name that resolves to the server's IP, so no domain had to be bought.

**How do you know the ghosts are real?**
I checked every one flagged on two fully watched weekdays against independent evidence: whether OC Transpo's own trip-updates feed named a bus for the trip, and where that bus actually was. 35 of 70 had no bus at all or a bus that never reported or was kilometres away: real. 33 had a bus that reached the trip's last stop while still reporting its previous trip's ID: the trip ran, so those are false ghosts. The app's rule only trusts the trip ID, so it over-counts by about half; the fix is to also accept "the assigned bus reached this trip's last stop during its time". With the fix, Monday Dec 14 flagged 24, and all 24 were real when checked by hand. About 2 more were missed because a late bus reported earlier trips' IDs, which no feed can tell apart from a real run. Tuesday and Wednesday's 63 were all real too.

**What went wrong in production?**
The app was killed twice by the kernel for exceeding its 1 GiB container limit. Docker restarted it within seconds, so polling never had a gap over 2 minutes and I only found it by checking `restarts` and `dmesg`. Java's heap was allowed 75% of the limit and its own overhead took the rest. I lowered the heap share to 60%, which stopped the kills (none in the next 5 days, including a schedule import). When it still used 82% of the limit, I raised the limit to 1.5 GiB. I'd also had the docs wrong for five days: they said the limit was already raised. Checking the real file on the server caught it.