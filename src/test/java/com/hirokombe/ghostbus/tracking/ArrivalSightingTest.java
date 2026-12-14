package com.hirokombe.ghostbus.tracking;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

// Four real ghosts of Dec 8–9 (fixtures/stale-trip-id, DEPLOYMENT.md section 5), all never seen under their own ID:
// route 45 9:00 p.m. (bus 4838 reached the last stop under its previous trip's ID) and route 34 9:08 p.m.
// (bus 4657 still on its route 39 trip) ran; route 39 6:40 p.m. (bus 6681 never reported) and
// route 8 10:19 p.m. (bus 4764 parked at the last stop) didn't
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false",
        "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class ArrivalSightingTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures/stale-trip-id");
    private static final LocalDate DEC_8 = LocalDate.of(2026, 12, 8);
    private static final Instant FIRST_RUN = Instant.parse("2026-12-08T12:00:00Z");   // before every trip's window
    private static final Instant NOW = Instant.parse("2026-12-10T06:00:00Z");         // after every trip's window
    private static final ArrivalLimits LIMITS = new ArrivalLimits(Duration.ofMinutes(15), 0.3, 1.0);

    private static final String ROUTE_45 = "14274040";   // Wed Dec 9, 9:00 → 9:05 p.m., last stop 4
    private static final String ROUTE_34 = "26740110";   // Tue Dec 8, 9:08 → 9:36 p.m., last stop 38
    private static final String ROUTE_39 = "8277040";    // Wed Dec 9, 6:40 → 7:02 p.m.
    private static final String ROUTE_8 = "19257040";    // Wed Dec 9, 10:19 → 10:26 p.m.

    @Autowired private SightingRepository repository;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void loadTheFixtures() throws IOException {
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");   // also empties trip_statuses
        jdbcTemplate.execute("TRUNCATE vehicle_observations, trip_update_observations");
        long feedVersionId = jdbcTemplate.queryForObject("""
                INSERT INTO feed_versions (source_url, zip_sha256, status)
                VALUES ('fixtures', 'stale-trip-id', 'ACTIVE')
                RETURNING id""", Long.class);

        for (String[] t : rows("fixture-trips.csv")) {
            jdbcTemplate.update("""
                    INSERT INTO trip_statuses (service_date, trip_id, feed_version_id, route_id, route_short_name,
                                               scheduled_start, scheduled_end, last_stop_sequence, status,
                                               last_stop_lat, last_stop_lon)
                    VALUES (CAST(? AS DATE), ?, ?, ?, ?, CAST(? AS TIMESTAMPTZ), CAST(? AS TIMESTAMPTZ), ?, 'GHOST', ?, ?)""",
                    t[0], t[1], feedVersionId, t[2], t[3], t[4], t[5],
                    Integer.parseInt(t[6]), Double.parseDouble(t[9]), Double.parseDouble(t[10]));
        }
        for (String[] u : rows("fixture-trip-updates.csv")) {
            jdbcTemplate.update("""
                    INSERT INTO trip_update_observations (received_at, trip_id, route_id, start_date,
                                                          start_time_seconds, schedule_relationship, vehicle_id)
                    VALUES (CAST(? AS TIMESTAMPTZ), ?, ?, CAST(? AS DATE), ?, ?, ?)""",
                    u[0], u[1], u[2], u[3], Integer.parseInt(u[4]), u[5], u[6]);
        }
        for (String[] v : rows("fixture-vehicles.csv")) {
            jdbcTemplate.update("""
                    INSERT INTO vehicle_observations (received_at, vehicle_timestamp, vehicle_id, trip_id, route_id,
                                                      start_date, latitude, longitude)
                    VALUES (CAST(? AS TIMESTAMPTZ), CAST(? AS TIMESTAMPTZ), ?, ?, ?, CAST(? AS DATE), ?, ?)""",
                    v[0], v[1], v[2], v[3], v[4], v[5], Double.parseDouble(v[6]), Double.parseDouble(v[7]));
        }
    }

    // WHAT RAN AND WHAT DIDN'T

    @Test
    void staleIdTripCountsAsSeenWhenItsBusReachedTheLastStop() {
        repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS);

        // 9:04:51 p.m.: the first position within 0.3 km (0.17 km), after the 9:02:30 halfway point
        assertEquals(Instant.parse("2026-12-10T02:04:51Z"), instantOf(ROUTE_45, "first_seen_at"));
        assertEquals(Instant.parse("2026-12-10T02:04:51Z"), instantOf(ROUTE_45, "last_seen_at"));
        assertEquals("4838", textOf(ROUTE_45, "last_vehicle_id"));
        assertEquals(4, intOf(ROUTE_45, "last_seen_stop_sequence"));   // at the last stop, so the rules complete it
    }

    @Test
    void aBusStillReportingAnotherRoutesTripCounts() {
        repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS);

        // 9:43:58 p.m.: 8 minutes after the scheduled end, while reporting route 39's trip 6014110
        assertEquals(Instant.parse("2026-12-09T02:43:58Z"), instantOf(ROUTE_34, "first_seen_at"));
        assertEquals("4657", textOf(ROUTE_34, "last_vehicle_id"));
        assertEquals(38, intOf(ROUTE_34, "last_seen_stop_sequence"));
    }

    @Test
    void aNamedBusThatNeverReportedLeavesTheTripUnseen() {
        repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS);

        assertNull(instantOf(ROUTE_39, "first_seen_at"));
    }

    @Test
    void aBusParkedAtTheLastStopLeavesTheTripUnseen() {
        repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS);

        assertNull(instantOf(ROUTE_8, "first_seen_at"));   // 0.01 km away, but never 1 km away before
    }

    @Test
    void returnsHowManyTripsWereSeenAndRunningAgainChangesNothing() {
        assertEquals(2, repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS));
        assertEquals(0, repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS));
    }

    // WHICH TRIPS ARE LOOKED AT

    @Test
    void aTripAlreadySeenUnderItsOwnIdIsLeftAlone() {
        jdbcTemplate.update("""
                UPDATE trip_statuses SET first_seen_at = ?, last_seen_at = ?, last_vehicle_id = '9999'
                WHERE trip_id = ?""", utc("2026-12-10T02:01:00Z"), utc("2026-12-10T02:01:00Z"), ROUTE_45);

        repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS);

        assertEquals("9999", textOf(ROUTE_45, "last_vehicle_id"));
        assertEquals(Instant.parse("2026-12-10T02:01:00Z"), instantOf(ROUTE_45, "first_seen_at"));
    }

    @Test
    void aTripWhoseWindowClosedBeforeTheRunsWindowIsSkipped() {
        // Route 45's window closed at 9:20 p.m. (end 9:05 + 15 min); a run reading from 9:21 p.m. no longer looks
        Instant since = Instant.parse("2026-12-10T02:21:00Z");

        assertEquals(0, repository.mergeArrivalSightings(DEC_8, since, NOW, LIMITS));
        assertNull(instantOf(ROUTE_45, "first_seen_at"));
    }

    @Test
    void aTripPlannedBeforeItsLastStopWasCopiedIsSkipped() {
        jdbcTemplate.update("UPDATE trip_statuses SET last_stop_lat = NULL, last_stop_lon = NULL WHERE trip_id = ?",
                ROUTE_45);

        repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS);

        assertNull(instantOf(ROUTE_45, "first_seen_at"));
    }

    @Test
    void earlierServiceDatesAreSkipped() {
        assertEquals(1, repository.mergeArrivalSightings(LocalDate.of(2026, 12, 9), FIRST_RUN, NOW, LIMITS));

        assertNull(instantOf(ROUTE_34, "first_seen_at"));   // Tuesday's trip
        assertEquals("4838", textOf(ROUTE_45, "last_vehicle_id"));
    }

    @Test
    void aTripIsCheckedOnlyOnceItsHalfwayPointHasPassed() {
        // 9:02 p.m.: route 45 (9:00 → 9:05 p.m.) reaches its halfway point at 9:02:30
        Instant now = Instant.parse("2026-12-10T02:02:00Z");

        assertEquals(1, repository.mergeArrivalSightings(DEC_8, FIRST_RUN, now, LIMITS));   // Tuesday's route 34

        assertNull(instantOf(ROUTE_45, "first_seen_at"));
    }

    @Test
    void aBusNamedOnlyBeforeTheStartDoesNotCount() {
        // Keep only the 8:15 p.m. trip update, 45 minutes before the 9:00 p.m. start
        jdbcTemplate.update("""
                DELETE FROM trip_update_observations
                WHERE trip_id = ? AND received_at >= (SELECT scheduled_start FROM trip_statuses WHERE trip_id = ?)""",
                ROUTE_45, ROUTE_45);

        repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS);

        assertNull(instantOf(ROUTE_45, "first_seen_at"));
    }

    @Test
    void aCancelledTripIsSkipped() {
        jdbcTemplate.update("UPDATE trip_statuses SET status = 'CANCELLED' WHERE trip_id = ?", ROUTE_45);

        assertEquals(1, repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS));   // route 34 only

        assertNull(instantOf(ROUTE_45, "first_seen_at"));
    }

    // WHAT THE BUS WAS REPORTING

    @Test
    void aBusFinishingAnotherTripThatEndsAtTheSameStopDoesNotCount() {
        // Like route 12 on Dec 12: the trip bus 4838 reported (23131040) also ends at route 45's last stop
        finishedTrip("2026-12-09", "23131040", 45.402927, -75.649523);

        assertEquals(1, repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS));   // route 34 only

        assertNull(instantOf(ROUTE_45, "first_seen_at"));
    }

    @Test
    void aBusWhoseReportedTripEndedElsewhereStillCounts() {
        // Like route 75 on Dec 12: 23131040 ended where bus 4838 started, 1.58 km from route 45's last stop
        finishedTrip("2026-12-09", "23131040", 45.412167, -75.664818);

        assertEquals(2, repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS));

        assertEquals("4838", textOf(ROUTE_45, "last_vehicle_id"));
    }

    @Test
    void aBusBackAtTheOtherTripsEndAfterLeavingItStillCounts() {
        // Like route 56 on Dec 13: bus 4838 already stood at 23131040's end at 8:50 p.m. reporting it, was
        // 1.58 km away at 9:00, then came back for route 45. The other trip was over; this is a later trip.
        finishedTrip("2026-12-09", "23131040", 45.402927, -75.649523);
        bus4838At("2026-12-10 01:50:00+00", "23131040", 45.402927, -75.649523);

        assertEquals(2, repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS));

        assertEquals("4838", textOf(ROUTE_45, "last_vehicle_id"));
    }

    @Test
    void anEarlierVisitUnderAnotherTripIdDoesNotCount() {
        finishedTrip("2026-12-09", "23131040", 45.402927, -75.649523);
        bus4838At("2026-12-10 01:50:00+00", "22222222", 45.402927, -75.649523);

        assertEquals(1, repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, LIMITS));   // route 34 only

        assertNull(instantOf(ROUTE_45, "first_seen_at"));
    }

    // THE LIMITS

    @Test
    void aSmallerRadiusFindsTheBusLaterAndCloser() {
        repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW, new ArrivalLimits(Duration.ofMinutes(15), 0.1, 1.0));

        // 9:05:37 p.m., 0.00 km, instead of 9:04:51 p.m. at 0.17 km
        assertEquals(Instant.parse("2026-12-10T02:05:37Z"), instantOf(ROUTE_45, "first_seen_at"));
    }

    @Test
    void aBusThatCameFromCloserThanTheMinimumDoesNotCount() {
        // Bus 4838 was at most 1.58 km away before arriving; bus 4657 6.98 km
        assertEquals(1, repository.mergeArrivalSightings(DEC_8, FIRST_RUN, NOW,
                new ArrivalLimits(Duration.ofMinutes(15), 0.3, 2.0)));

        assertNull(instantOf(ROUTE_45, "first_seen_at"));
        assertEquals("4657", textOf(ROUTE_34, "last_vehicle_id"));
    }

    // HELPERS

    // A trip the bus finished before (8:20 → 8:55 p.m. Dec 9), ending at the given place
    private void finishedTrip(String serviceDate, String tripId, double lastStopLat, double lastStopLon) {
        jdbcTemplate.update("""
                INSERT INTO trip_statuses (service_date, trip_id, feed_version_id, route_id, route_short_name,
                                           scheduled_start, scheduled_end, last_stop_sequence, status,
                                           first_seen_at, last_seen_at, last_stop_lat, last_stop_lon)
                SELECT CAST(? AS DATE), ?, id, '45', '45',
                       TIMESTAMPTZ '2026-12-10 01:20:00+00', TIMESTAMPTZ '2026-12-10 01:55:00+00', 9, 'COMPLETED',
                       TIMESTAMPTZ '2026-12-10 01:20:00+00', TIMESTAMPTZ '2026-12-10 01:55:00+00', ?, ?
                FROM feed_versions""", serviceDate, tripId, lastStopLat, lastStopLon);
    }

    // One extra position of bus 4838 (route 45, Dec 9 service)
    private void bus4838At(String receivedAt, String tripId, double lat, double lon) {
        jdbcTemplate.update("""
                INSERT INTO vehicle_observations (received_at, vehicle_timestamp, vehicle_id, trip_id, route_id,
                                                  start_date, latitude, longitude)
                VALUES (CAST(? AS TIMESTAMPTZ), CAST(? AS TIMESTAMPTZ), '4838', ?, '45', DATE '2026-12-09', ?, ?)""",
                receivedAt, receivedAt, tripId, lat, lon);
    }

    // The CSV's rows without its header; no value contains a comma
    private static List<String[]> rows(String fileName) throws IOException {
        return Files.readAllLines(FIXTURES.resolve(fileName)).stream()
                .skip(1)
                .filter(line -> !line.isBlank())
                .map(line -> line.split(",", -1))
                .toList();
    }

    private Instant instantOf(String tripId, String column) {
        OffsetDateTime value = jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM trip_statuses WHERE trip_id = ?", OffsetDateTime.class, tripId);
        return value == null ? null : value.toInstant();
    }

    private String textOf(String tripId, String column) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM trip_statuses WHERE trip_id = ?", String.class, tripId);
    }

    private Integer intOf(String tripId, String column) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM trip_statuses WHERE trip_id = ?", Integer.class, tripId);
    }

    private static OffsetDateTime utc(String instant) {
        return Instant.parse(instant).atOffset(ZoneOffset.UTC);
    }
}