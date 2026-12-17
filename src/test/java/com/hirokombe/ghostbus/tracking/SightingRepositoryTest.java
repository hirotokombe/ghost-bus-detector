package com.hirokombe.ghostbus.tracking;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import com.hirokombe.ghostbus.gtfs.calendar.ServiceDay;
import com.hirokombe.ghostbus.gtfs.importer.GtfsScheduleImporter;
import com.hirokombe.ghostbus.planner.PlannedTrip;
import com.hirokombe.ghostbus.planner.TripStatusRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

// Trip T1 of the tiny feed on Tue Dec 1: 8:00 → 8:10 a.m. EST, last stop 3
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class SightingRepositoryTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");
    private static final ServiceDay DEC_1 = new ServiceDay(LocalDate.of(2026, 12, 1), ZoneId.of("America/Toronto"));
    private static final PlannedTrip T1 = new PlannedTrip("T1", "11", "11", "To C", 0, 28800, 29400, 3, 45.42, -75.68);
    private static final ZoneId OTTAWA = ZoneId.of("America/Toronto");

    @Autowired private GtfsScheduleImporter importer;
    @Autowired private TripStatusRepository tripStatuses;
    @Autowired private SightingRepository repository;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void planT1() {
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");   // also empties trip_statuses
        jdbcTemplate.execute("TRUNCATE vehicle_observations, trip_update_observations");
        long feedVersionId = importer.importFrom(TINY_FEED, "test", "hash-1");
        tripStatuses.insertScheduled(DEC_1, feedVersionId, List.of(T1));
    }

    // VEHICLE SIGHTINGS

    @Test
    void firstSightingsFillAllThreeColumns() {
        busReport("T1", "2026-12-01", "4001", "2026-12-01T08:02");
        busReport("T1", "2026-12-01", "4001", "2026-12-01T08:03");

        assertEquals(1, repository.mergeVehicleSightings(est("2026-12-01T07:55")));
        assertEquals(est("2026-12-01T08:02"), instantOf("first_seen_at"));
        assertEquals(est("2026-12-01T08:03"), instantOf("last_seen_at"));
        assertEquals("4001", textOf("last_vehicle_id"));
    }

    @Test
    void laterSightingMovesLastSeenAndTheBus() {
        busReport("T1", "2026-12-01", "4001", "2026-12-01T08:02");
        repository.mergeVehicleSightings(est("2026-12-01T07:55"));

        busReport("T1", "2026-12-01", "4002", "2026-12-01T08:05");   // another bus took over
        assertEquals(1, repository.mergeVehicleSightings(est("2026-12-01T07:55")));

        assertEquals(est("2026-12-01T08:02"), instantOf("first_seen_at"));   // unchanged
        assertEquals(est("2026-12-01T08:05"), instantOf("last_seen_at"));
        assertEquals("4002", textOf("last_vehicle_id"));
    }

    @Test
    void readingTheSameSightingsAgainChangesNothing() {
        busReport("T1", "2026-12-01", "4001", "2026-12-01T08:02");

        assertEquals(1, repository.mergeVehicleSightings(est("2026-12-01T07:55")));
        assertEquals(0, repository.mergeVehicleSightings(est("2026-12-01T07:55")));   // overlapping window
        assertEquals(est("2026-12-01T08:02"), instantOf("last_seen_at"));
    }

    @Test
    void sightingForAnotherServiceDateIsIgnored() {
        busReport("T1", "2026-12-02", "4001", "2026-12-02T08:02");   // Wednesday's T1, not planned

        assertEquals(0, repository.mergeVehicleSightings(est("2026-12-01T07:55")));
        assertNull(instantOf("first_seen_at"));
    }

    @Test
    void sightingsReceivedBeforeSinceAreIgnored() {
        busReport("T1", "2026-12-01", "4001", "2026-12-01T08:02");   // received 8:02:20

        assertEquals(0, repository.mergeVehicleSightings(est("2026-12-01T08:05")));
        assertNull(instantOf("last_seen_at"));
    }

    @Test
    void missingBusTimestampUsesTheReceivedTime() {
        insertBusReport("T1", "2026-12-01", "4001", null, est("2026-12-01T08:04"));

        repository.mergeVehicleSightings(est("2026-12-01T07:55"));

        assertEquals(est("2026-12-01T08:04"), instantOf("last_seen_at"));
    }

    // NEXT STOPS

    @Test
    void highestNextStopIsSaved() {
        tripUpdate("T1", "4001", 1, "2026-12-01T08:01");
        tripUpdate("T1", "4001", 2, "2026-12-01T08:05");

        assertEquals(1, repository.mergeNextStops(est("2026-12-01T07:55")));
        assertEquals(2, intOf("last_seen_stop_sequence"));
    }

    @Test
    void nextStopNeverGoesBackwards() {
        tripUpdate("T1", "4001", 2, "2026-12-01T08:05");
        repository.mergeNextStops(est("2026-12-01T07:55"));

        jdbcTemplate.execute("TRUNCATE trip_update_observations");
        tripUpdate("T1", "4001", 1, "2026-12-01T08:06");             // a lagging feed

        assertEquals(0, repository.mergeNextStops(est("2026-12-01T07:55")));
        assertEquals(2, intOf("last_seen_stop_sequence"));
    }

    @Test
    void tripUpdateWithoutABusIsIgnored() {
        tripUpdate("T1", null, 3, "2026-12-01T07:50");                // planned, no bus assigned yet

        assertEquals(0, repository.mergeNextStops(est("2026-12-01T07:45")));
        assertNull(intOf("last_seen_stop_sequence"));
    }

    // ADDED TRIPS (a NEW trip ID that replaces a planned trip)

    @Test
    void addedTripAtThePlannedStartCountsAsASighting() {
        addedTripReport("-1104212182", "2026-12-01", 28800, "4696", "2026-12-01T08:02");   // 28800 = 8:00 a.m.

        assertEquals(1, repository.mergeAddedTripSightings(est("2026-12-01T07:55"), OTTAWA));
        assertEquals(est("2026-12-01T08:02"), instantOf("last_seen_at"));
        assertEquals("4696", textOf("last_vehicle_id"));
    }

    @Test
    void addedTripAtAnotherStartTimeIsIgnored() {
        addedTripReport("-1", "2026-12-01", 29100, "4696", "2026-12-01T08:07");           // 8:05 a.m.

        assertEquals(0, repository.mergeAddedTripSightings(est("2026-12-01T07:55"), OTTAWA));
        assertNull(instantOf("last_seen_at"));
    }

    @Test
    void addedTripIsIgnoredWhenTwoPlannedTripsShareTheStart() {
        tripStatuses.insertScheduled(DEC_1, feedVersionId(),
                List.of(new PlannedTrip("T3", "11", "11", "To A", 1, 28800, 29400, 3, 45.42, -75.68)));   // 8:00 the other way
        addedTripReport("-1", "2026-12-01", 28800, "4696", "2026-12-01T08:02");

        assertEquals(0, repository.mergeAddedTripSightings(est("2026-12-01T07:55"), OTTAWA));
    }

    @Test
    void addedTripDoesNotTakeOverATripAnotherBusIsRunning() {
        busReport("T1", "2026-12-01", "4001", "2026-12-01T08:01");                         // T1 under its own ID
        repository.mergeVehicleSightings(est("2026-12-01T07:55"));
        addedTripReport("-1", "2026-12-01", 28800, "4696", "2026-12-01T08:02");

        assertEquals(0, repository.mergeAddedTripSightings(est("2026-12-01T07:55"), OTTAWA));
        assertEquals("4001", textOf("last_vehicle_id"));
    }

    @Test
    void addedTripPastMidnightMatchesByServiceDay() {
        tripStatuses.insertScheduled(DEC_1, feedVersionId(),
                List.of(new PlannedTrip("T2", "11", "11", "To C", 0, 89400, 91800, 3, 45.42, -75.68)));   // 24:50:00
        addedTripReport("-5", "2026-12-01", 89400, "4697", "2026-12-02T00:52");             // Wed 12:52 a.m.

        assertEquals(1, repository.mergeAddedTripSightings(est("2026-12-02T00:45"), OTTAWA));
        assertEquals("4697", jdbcTemplate.queryForObject(
                "SELECT last_vehicle_id FROM trip_statuses WHERE trip_id = 'T2'", String.class));
    }

    @Test
    void addedTripMatchesTheOnlyFreeTripWhenAnotherBusRunsItsTwin() {
        tripStatuses.insertScheduled(DEC_1, feedVersionId(),
                List.of(new PlannedTrip("T3", "11", "11", "To A", 1, 28800, 29400, 3, 45.42, -75.68)));   // 8:00 the other way
        busReport("T3", "2026-12-01", "4814", "2026-12-01T08:01");                          // T3 under its own ID
        repository.mergeVehicleSightings(est("2026-12-01T07:55"));
        addedTripReport("-1648991245", "2026-12-01", 28800, "2227", "2026-12-01T08:02");

        assertEquals(1, repository.mergeAddedTripSightings(est("2026-12-01T07:55"), OTTAWA));
        assertEquals("2227", textOf("last_vehicle_id"));                                     // T1 got bus 2227
        assertEquals("4814", lastVehicleOf("T3"));                                           // T3 untouched
    }

    @Test
    void addedTripIsMatchedOnceTheTwinsBusShowsUp() {
        tripStatuses.insertScheduled(DEC_1, feedVersionId(),
                List.of(new PlannedTrip("T3", "11", "11", "To A", 1, 28800, 29400, 3, 45.42, -75.68)));
        addedTripReport("-1648991245", "2026-12-01", 28800, "2227", "2026-12-01T08:02");
        assertEquals(0, repository.mergeAddedTripSightings(est("2026-12-01T07:55"), OTTAWA));   // both free: can't tell

        busReport("T3", "2026-12-01", "4814", "2026-12-01T08:03");                          // the twin's bus appears
        repository.mergeVehicleSightings(est("2026-12-01T07:55"));
        addedTripReport("-1648991245", "2026-12-01", 28800, "2227", "2026-12-01T08:04");

        assertEquals(1, repository.mergeAddedTripSightings(est("2026-12-01T07:55"), OTTAWA));
        assertEquals("2227", textOf("last_vehicle_id"));
    }

    // HELPERS

    // A bus reports trip T1 at this time; we receive it 20 s later
    private void busReport(String tripId, String serviceDate, String busId, String time) {
        insertBusReport(tripId, serviceDate, busId, est(time), est(time).plusSeconds(20));
    }

    private void insertBusReport(String tripId, String serviceDate, String busId, Instant busTime, Instant receivedAt) {
        jdbcTemplate.update("""
                INSERT INTO vehicle_observations (received_at, vehicle_timestamp, vehicle_id, trip_id, start_date)
                VALUES (?, ?, ?, ?, ?)""",
                utc(receivedAt), utc(busTime), busId, tripId, LocalDate.parse(serviceDate));
    }

    private void tripUpdate(String tripId, String busId, Integer nextStop, String receivedTime) {
        jdbcTemplate.update("""
                INSERT INTO trip_update_observations (received_at, trip_id, start_date, vehicle_id, next_stop_sequence)
                VALUES (?, ?, ?, ?, ?)""",
                utc(est(receivedTime)), tripId, DEC_1.date(), busId, nextStop);
    }

    // T1's value in one column of trip_statuses
    private Instant instantOf(String column) {
        OffsetDateTime value = jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM trip_statuses WHERE trip_id = 'T1'", OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private String textOf(String column) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM trip_statuses WHERE trip_id = 'T1'", String.class);
    }

    private String lastVehicleOf(String tripId) {
        return jdbcTemplate.queryForObject(
                "SELECT last_vehicle_id FROM trip_statuses WHERE trip_id = ?", String.class, tripId);
    }

    private Integer intOf(String column) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM trip_statuses WHERE trip_id = 'T1'", Integer.class);
    }

    // "2026-12-01T08:02" in Ottawa winter time (EST)
    private static Instant est(String localTime) {
        return OffsetDateTime.parse(localTime + "-05:00").toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    // A bus reports an added (NEW) trip on route 11 with this start time; received 20 s later
    private void addedTripReport(String tripId, String serviceDate, int startTimeSeconds, String busId, String time) {
        jdbcTemplate.update("""
                INSERT INTO vehicle_observations (received_at, vehicle_timestamp, vehicle_id, trip_id, route_id,
                                                  start_date, start_time_seconds, schedule_relationship)
                VALUES (?, ?, ?, ?, '11', ?, ?, 'NEW')""",
                utc(est(time).plusSeconds(20)), utc(est(time)), busId, tripId,
                LocalDate.parse(serviceDate), startTimeSeconds);
    }

    private long feedVersionId() {
        return jdbcTemplate.queryForObject("SELECT id FROM feed_versions WHERE status = 'ACTIVE'", Long.class);
    }
}