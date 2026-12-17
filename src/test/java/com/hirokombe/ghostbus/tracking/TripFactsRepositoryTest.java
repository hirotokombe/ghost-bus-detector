package com.hirokombe.ghostbus.tracking;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import com.hirokombe.ghostbus.engine.TripFacts;
import com.hirokombe.ghostbus.engine.TripStatus;
import com.hirokombe.ghostbus.gtfs.calendar.ServiceDay;
import com.hirokombe.ghostbus.gtfs.importer.GtfsScheduleImporter;
import com.hirokombe.ghostbus.planner.PlannedTrip;
import com.hirokombe.ghostbus.planner.TripStatusRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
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

// Tiny feed on Tue Dec 1: T1 8:00 → 8:10 a.m., T2 12:50 → 1:30 a.m. (Wed), both last stop 3
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class TripFactsRepositoryTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");
    private static final ServiceDay DEC_1 = new ServiceDay(LocalDate.of(2026, 12, 1), ZoneId.of("America/Toronto"));
    private static final PlannedTrip T1 = new PlannedTrip("T1", "11", "11", "To C", 0, 28800, 29400, 3, 45.42, -75.68);
    private static final PlannedTrip T2 = new PlannedTrip("T2", "11", "11", "To C", 0, 89400, 91800, 3, 45.42, -75.68);
    private static final Instant SINCE = est("2026-12-01T07:55");   // the runner's window starts here

    @Autowired private GtfsScheduleImporter importer;
    @Autowired private TripStatusRepository tripStatuses;
    @Autowired private TripFactsRepository repository;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void planT1AndT2() {
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");   // also empties trip_statuses
        jdbcTemplate.execute("TRUNCATE trip_update_observations");
        long feedVersionId = importer.importFrom(TINY_FEED, "test", "hash-1");
        tripStatuses.insertScheduled(DEC_1, feedVersionId, List.of(T1, T2));
    }

    // WHICH TRIPS

    @Test
    void plannedTripsComeBackAsFactsInStartOrder() {
        List<UnfinishedTrip> trips = repository.findUnfinished(DEC_1.date(), SINCE);

        assertEquals(List.of("T1", "T2"), tripIds(trips));
        assertEquals(DEC_1.date(), trips.get(0).serviceDate());
        assertEquals(new TripFacts(TripStatus.SCHEDULED,
                        est("2026-12-01T08:00"), est("2026-12-01T08:10"), 3,
                        null, null, null, false),
                trips.get(0).facts());
    }

    @Test
    void sightingsCopiedIntoTheRowAreIncluded() {
        jdbcTemplate.update("""
                UPDATE trip_statuses
                SET status = 'TRACKED', first_seen_at = ?, last_seen_at = ?, last_seen_stop_sequence = 2
                WHERE trip_id = 'T1'""", utc(est("2026-12-01T08:01")), utc(est("2026-12-01T08:03")));

        TripFacts facts = factsOf("T1");

        assertEquals(TripStatus.TRACKED, facts.currentStatus());
        assertEquals(est("2026-12-01T08:01"), facts.firstSeenAt());
        assertEquals(est("2026-12-01T08:03"), facts.lastSeenAt());
        assertEquals(2, facts.lastSeenStopSequence());
    }

    @Test
    void busNextSeenAtIsWhenTheSameBusStartedAnotherTrip() {
        jdbcTemplate.update("""
                UPDATE trip_statuses
                SET status = 'TRACKED', first_seen_at = ?, last_seen_at = ?, last_vehicle_id = '4001'
                WHERE trip_id = 'T1'""", utc(est("2026-12-01T08:01")), utc(est("2026-12-01T08:09")));
        jdbcTemplate.update("""
                UPDATE trip_statuses
                SET status = 'TRACKED', first_seen_at = ?, last_seen_at = ?, last_vehicle_id = '4001'
                WHERE trip_id = 'T2'""", utc(est("2026-12-01T08:10")), utc(est("2026-12-01T08:12")));

        assertEquals(est("2026-12-01T08:10"), factsOf("T1").busNextSeenAt());   // T2's first sighting
        assertNull(factsOf("T2").busNextSeenAt());                              // nothing after T2 yet
    }

    @ParameterizedTest
    @EnumSource(value = TripStatus.class, names = {"CANCELLED", "COMPLETED"}, mode = EnumSource.Mode.EXCLUDE)
    void everyOtherStatusIsStillToDecide(TripStatus status) {
        setStatus("T1", status);

        assertEquals(status, factsOf("T1").currentStatus());
    }

    @ParameterizedTest
    @EnumSource(value = TripStatus.class, names = {"CANCELLED", "COMPLETED"})
    void finalStatusesAreLeftOut(TripStatus status) {
        setStatus("T1", status);

        assertEquals(List.of("T2"), tripIds(repository.findUnfinished(DEC_1.date(), SINCE)));
    }

    @Test
    void earlierServiceDatesAreLeftOut() {
        assertTrue(repository.findUnfinished(LocalDate.of(2026, 12, 2), SINCE).isEmpty());
    }

    // CANCELLATIONS

    @Test
    void newestTripUpdateSaysCancelled() {
        tripUpdate("T1", "2026-12-01", "CANCELED", "2026-12-01T07:58");

        assertTrue(factsOf("T1").cancelled());
        assertFalse(factsOf("T2").cancelled());   // no trip update at all
    }

    @Test
    void cancellationLiftedLaterDoesNotCount() {
        tripUpdate("T1", "2026-12-01", "CANCELED", "2026-12-01T07:58");
        tripUpdate("T1", "2026-12-01", "SCHEDULED", "2026-12-01T07:59");   // newest word wins

        assertFalse(factsOf("T1").cancelled());
    }

    @Test
    void cancellationReceivedBeforeTheWindowDoesNotCount() {
        tripUpdate("T1", "2026-12-01", "CANCELED", "2026-12-01T07:50");   // SINCE is 7:55

        assertFalse(factsOf("T1").cancelled());
    }

    @Test
    void cancellationOfAnotherServiceDateDoesNotCount() {
        tripUpdate("T1", "2026-12-02", "CANCELED", "2026-12-01T07:58");   // Wednesday's T1

        assertFalse(factsOf("T1").cancelled());
    }

    // HELPERS

    private TripFacts factsOf(String tripId) {
        return repository.findUnfinished(DEC_1.date(), SINCE).stream()
                .filter(trip -> trip.tripId().equals(tripId))
                .findFirst()
                .orElseThrow()
                .facts();
    }

    private static List<String> tripIds(List<UnfinishedTrip> trips) {
        return trips.stream().map(UnfinishedTrip::tripId).toList();
    }

    private void setStatus(String tripId, TripStatus status) {
        jdbcTemplate.update("UPDATE trip_statuses SET status = ? WHERE trip_id = ?", status.name(), tripId);
    }

    private void tripUpdate(String tripId, String serviceDate, String relationship, String receivedTime) {
        jdbcTemplate.update("""
                INSERT INTO trip_update_observations (received_at, trip_id, start_date, schedule_relationship)
                VALUES (?, ?, ?, ?)""",
                utc(est(receivedTime)), tripId, LocalDate.parse(serviceDate), relationship);
    }

    // "2026-12-01T08:00" in Ottawa winter time (EST)
    private static Instant est(String localTime) {
        return OffsetDateTime.parse(localTime + "-05:00").toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}