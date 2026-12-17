package com.hirokombe.ghostbus.tracking;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import com.hirokombe.ghostbus.engine.FeedHealth;
import com.hirokombe.ghostbus.engine.TripStatusRules;
import com.hirokombe.ghostbus.gtfs.calendar.ServiceDay;
import com.hirokombe.ghostbus.gtfs.importer.GtfsScheduleImporter;
import com.hirokombe.ghostbus.planner.PlannedTrip;
import com.hirokombe.ghostbus.planner.TripStatusRepository;
import com.hirokombe.ghostbus.realtime.FeedHealthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// Tiny feed on Tue Dec 1: T1 8:00 → 8:10 a.m. (last stop 3), T2 12:50 → 1:30 a.m. (Wed).
// Limits from application.yaml: grace 10 min, quiet 15 min, near end 2 stops. Feed healthy since 7:00 a.m.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class TripStatusRunnerTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");
    private static final ServiceDay DEC_1 = new ServiceDay(LocalDate.of(2026, 12, 1), ZoneId.of("America/Toronto"));
    private static final PlannedTrip T1 = new PlannedTrip("T1", "11", "11", "To C", 0, 28800, 29400, 3, 45.42, -75.68);
    private static final PlannedTrip T2 = new PlannedTrip("T2", "11", "11", "To C", 0, 89400, 91800, 3, 45.42, -75.68);

    @Autowired private GtfsScheduleImporter importer;
    @Autowired private TripStatusRepository tripStatuses;
    @Autowired private SightingRepository sightings;
    @Autowired private TripFactsRepository trips;
    @Autowired private TripStatusRules rules;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbcTemplate;

    private final FeedHealthService feedHealth = mock(FeedHealthService.class);   // set per test
    private TripStatusRunner runner;

    @BeforeEach
    void planT1AndT2() {
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");   // also empties trip_statuses
        jdbcTemplate.execute("TRUNCATE vehicle_observations, trip_update_observations");
        long feedVersionId = importer.importFrom(TINY_FEED, "test", "hash-1");
        tripStatuses.insertScheduled(DEC_1, feedVersionId, List.of(T1, T2));

        when(feedHealth.current(any(Instant.class))).thenReturn(new FeedHealth(est("2026-12-01T07:00")));
        runner = new TripStatusRunner(sightings, trips, feedHealth, rules, transactionManager,
                "America/Toronto", Duration.ofMinutes(5), new ArrivalLimits(Duration.ofMinutes(15), 0.3, 1.0));
    }

    // NEVER SEEN

    @Test
    void beforeTheStartNothingChanges() {
        assertEquals(0, runner.run(est("2026-12-01T07:50")));
        assertEquals("SCHEDULED", statusOf("T1"));
    }

    @Test
    void insideTheGracePeriodBecomesDue() {
        assertEquals(1, runner.run(est("2026-12-01T08:05")));

        assertEquals("DUE", statusOf("T1"));
        assertEquals(est("2026-12-01T08:05"), changedAt("T1"));
        assertEquals("SCHEDULED", statusOf("T2"));   // tonight's trip hasn't started
    }

    @Test
    void runningAgainChangesNothing() {
        runner.run(est("2026-12-01T08:05"));

        assertEquals(0, runner.run(est("2026-12-01T08:05:30")));
        assertEquals(est("2026-12-01T08:05"), changedAt("T1"));   // still the first change
    }

    @Test
    void neverSeenWithAHealthyFeedBecomesAGhost() {
        runner.run(est("2026-12-01T08:30"));

        assertEquals("GHOST", statusOf("T1"));
    }

    @Test
    void unhealthyFeedNeverMakesAGhost() {
        when(feedHealth.current(any(Instant.class))).thenReturn(FeedHealth.unhealthy());

        runner.run(est("2026-12-01T08:30"));

        assertEquals("MISSING", statusOf("T1"));
    }

    @Test
    void cancelledInTheFeedIsNotAGhost() {
        tripUpdate("T1", null, null, "CANCELED", "2026-12-01T08:28");

        runner.run(est("2026-12-01T08:30"));

        assertEquals("CANCELLED", statusOf("T1"));
    }

    @Test
    void yesterdaysTripAfterMidnightIsStillDecided() {
        assertEquals(2, runner.run(est("2026-12-02T00:55")));   // Wednesday 12:55 a.m.

        assertEquals("GHOST", statusOf("T1"));   // Tuesday morning's trip, never seen
        assertEquals("DUE", statusOf("T2"));     // Tuesday's 12:50 a.m. trip, 5 min late
    }

    // SEEN

    @Test
    void aBusReportMakesItTracked() {
        busReport("T1", "4001", "2026-12-01T08:02");

        runner.run(est("2026-12-01T08:03"));

        assertEquals("TRACKED", statusOf("T1"));
        assertEquals("4001", jdbcTemplate.queryForObject(
                "SELECT last_vehicle_id FROM trip_statuses WHERE trip_id = 'T1'", String.class));
    }

    @Test
    void quietFarFromTheEndVanishes() {
        pretendT1HasStops(40);
        busReport("T1", "4001", "2026-12-01T08:02");
        tripUpdate("T1", "4001", 20, "SCHEDULED", "2026-12-01T08:02:30");
        runner.run(est("2026-12-01T08:03"));   // TRACKED, heading to stop 20

        runner.run(est("2026-12-01T08:20"));   // quiet 18 min; 20 < 40 − 2; feed healthy since 7:00

        assertEquals("VANISHED", statusOf("T1"));
    }

    @Test
    void quietFarFromTheEndButBusOnItsNextTripCompletes() {
        pretendT1HasStops(40);
        busReport("T1", "4001", "2026-12-01T08:02");
        tripUpdate("T1", "4001", 20, "SCHEDULED", "2026-12-01T08:02:30");
        runner.run(est("2026-12-01T08:03"));            // TRACKED, heading to stop 20

        busReport("T2", "4001", "2026-12-01T08:04");     // the same bus now reports another trip
        runner.run(est("2026-12-01T08:20"));            // quiet 18 min, 20 < 40 − 2, but the bus moved on

        assertEquals("COMPLETED", statusOf("T1"));
    }

    @Test
    void addedTripRunAtThePlannedTimeIsNotAGhost() {
        jdbcTemplate.update("""
                INSERT INTO vehicle_observations (received_at, vehicle_timestamp, vehicle_id, trip_id, route_id,
                                                  start_date, start_time_seconds, schedule_relationship)
                VALUES (?, ?, '4696', '-1104212182', '11', ?, 28800, 'NEW')""",
                utc(est("2026-12-01T08:02:20")), utc(est("2026-12-01T08:02")), DEC_1.date());

        runner.run(est("2026-12-01T08:30"));   // T1 ended at 8:10, feed healthy since 7:00

        assertEquals("COMPLETED", statusOf("T1"));   // without 6p: GHOST
    }

    @Test
    void namedBusReachingTheLastStopUnderAnotherTripsIdCompletes() {
        tripUpdate("T1", "4001", null, "SCHEDULED", "2026-12-01T08:01");   // OC Transpo names bus 4001 for T1
        busAt("T9", "4001", "2026-12-01T08:00", 45.41, -75.69);           // still on its previous trip, at stop B
        busAt("T9", "4001", "2026-12-01T08:09", 45.42, -75.68);           // at stop C, T1's last stop

        runner.run(est("2026-12-01T08:30"));   // T1 ended at 8:10, feed healthy since 7:00

        assertEquals("COMPLETED", statusOf("T1"));   // without the arrival sighting: GHOST
        assertEquals(est("2026-12-01T08:09"), lastSeenOf("T1"));
    }

    @Test
    void namedBusParkedAtTheLastStopStillLeavesAGhost() {
        tripUpdate("T1", "4001", null, "SCHEDULED", "2026-12-01T08:01");
        busAt("T9", "4001", "2026-12-01T08:00", 45.42, -75.68);           // at stop C all along
        busAt("T9", "4001", "2026-12-01T08:09", 45.42, -75.68);

        runner.run(est("2026-12-01T08:30"));

        assertEquals("GHOST", statusOf("T1"));
    }

    @Test
    void quietNearTheEndCompletes() {
        pretendT1HasStops(40);
        busReport("T1", "4001", "2026-12-01T08:02");
        tripUpdate("T1", "4001", 39, "SCHEDULED", "2026-12-01T08:02:30");
        runner.run(est("2026-12-01T08:03"));

        runner.run(est("2026-12-01T08:20"));   // quiet 18 min; 39 ≥ 40 − 2

        assertEquals("COMPLETED", statusOf("T1"));
    }

    // CATCHING UP

    @Test
    void firstRunCatchesUpOnSightingsSavedBeforeIt() {
        busReport("T1", "4001", "2026-12-01T08:02");

        runner.run(est("2026-12-01T08:30"));   // first run, 28 min later: outside a 5-min window

        assertEquals("COMPLETED", statusOf("T1"));   // seen, quiet, stop unknown; not GHOST
    }

    @Test
    void laterRunsReadFromThePreviousRun() {
        runner.run(est("2026-12-01T08:03"));          // first run: DUE
        busReport("T1", "4001", "2026-12-01T08:04");   // saved between runs
        runner.run(est("2026-12-01T08:20"));          // next run 17 min later (e.g. runs were failing)

        assertEquals(est("2026-12-01T08:04"), lastSeenOf("T1"));
        assertEquals("COMPLETED", statusOf("T1"));
    }

    // HELPERS

    private String statusOf(String tripId) {
        return jdbcTemplate.queryForObject("SELECT status FROM trip_statuses WHERE trip_id = ?", String.class, tripId);
    }

    private Instant changedAt(String tripId) {
        return jdbcTemplate.queryForObject("SELECT status_changed_at FROM trip_statuses WHERE trip_id = ?",
                OffsetDateTime.class, tripId).toInstant();
    }

    private Instant lastSeenOf(String tripId) {
        return jdbcTemplate.queryForObject("SELECT last_seen_at FROM trip_statuses WHERE trip_id = ?",
                OffsetDateTime.class, tripId).toInstant();
    }

    // The tiny feed's trips have 3 stops, too few to be far from the end
    private void pretendT1HasStops(int lastStop) {
        jdbcTemplate.update("UPDATE trip_statuses SET last_stop_sequence = ? WHERE trip_id = 'T1'", lastStop);
    }

    // Bus reports trip on Dec 1 at this time; received 20 s later
    private void busReport(String tripId, String busId, String time) {
        jdbcTemplate.update("""
                INSERT INTO vehicle_observations (received_at, vehicle_timestamp, vehicle_id, trip_id, start_date)
                VALUES (?, ?, ?, ?, ?)""",
                utc(est(time).plusSeconds(20)), utc(est(time)), busId, tripId, DEC_1.date());
    }

    // Bus position on Dec 1 at this time, reporting tripId; received 20 s later
    private void busAt(String tripId, String busId, String time, double lat, double lon) {
        jdbcTemplate.update("""
                INSERT INTO vehicle_observations (received_at, vehicle_timestamp, vehicle_id, trip_id, start_date,
                                                  latitude, longitude)
                VALUES (?, ?, ?, ?, ?, ?, ?)""",
                utc(est(time).plusSeconds(20)), utc(est(time)), busId, tripId, DEC_1.date(), lat, lon);
    }

    private void tripUpdate(String tripId, String busId, Integer nextStop, String relationship, String receivedTime) {
        jdbcTemplate.update("""
                INSERT INTO trip_update_observations (received_at, trip_id, start_date, schedule_relationship,
                                                      vehicle_id, next_stop_sequence)
                VALUES (?, ?, ?, ?, ?, ?)""",
                utc(est(receivedTime)), tripId, DEC_1.date(), relationship, busId, nextStop);
    }

    // "2026-12-01T08:05" or "2026-12-01T08:05:30" in Ottawa winter time (EST)
    private static Instant est(String localTime) {
        return OffsetDateTime.parse(localTime + "-05:00").toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}