package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import com.hirokombe.ghostbus.api.TripListResponse.Trip;
import com.hirokombe.ghostbus.engine.TripStatus;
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

import static com.hirokombe.ghostbus.engine.TripStatus.GHOST;
import static org.junit.jupiter.api.Assertions.*;

// Tiny feed on Tue Dec 1: T1 8:00 → 8:10 a.m., T2 12:50 → 1:30 a.m. (Wed), both route 11, last stop 3
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class TripSearchRepositoryTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");
    private static final ServiceDay DEC_1 = new ServiceDay(LocalDate.of(2026, 12, 1), ZoneId.of("America/Toronto"));
    private static final PlannedTrip T1 = new PlannedTrip("T1", "11", "11", "To C", 0, 28800, 29400, 3, 45.42, -75.68);
    private static final PlannedTrip T2 = new PlannedTrip("T2", "11", "11", "To C", 0, 89400, 91800, 3, 45.42, -75.68);

    @Autowired private GtfsScheduleImporter importer;
    @Autowired private TripStatusRepository tripStatuses;
    @Autowired private TripSearchRepository repository;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void planT1AndT2() {
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");   // also empties trip_statuses
        long feedVersionId = importer.importFrom(TINY_FEED, "test", "hash-1");
        tripStatuses.insertScheduled(DEC_1, feedVersionId, List.of(T1, T2));
    }

    @Test
    void noFiltersGiveTheWholeDayInStartOrder() {
        assertEquals(List.of("T1", "T2"), tripIds(repository.find(DEC_1.date(), null, null)));
    }

    @Test
    void everyColumnComesBack() {
        jdbcTemplate.update("""
                UPDATE trip_statuses
                SET status = 'TRACKED', status_changed_at = ?, first_seen_at = ?, last_seen_at = ?,
                    last_vehicle_id = '4001', last_seen_stop_sequence = 2
                WHERE trip_id = 'T1'""",
                utc(est("2026-12-01T08:01")), utc(est("2026-12-01T08:01")), utc(est("2026-12-01T08:05")));

        assertEquals(new Trip("T1", "11", "To C",
                        est("2026-12-01T08:00"), est("2026-12-01T08:10"),
                        TripStatus.TRACKED, est("2026-12-01T08:01"),
                        est("2026-12-01T08:01"), est("2026-12-01T08:05"), "4001", 2, 3),
                repository.find(DEC_1.date(), null, null).get(0));
    }

    @Test
    void aTripNeverSeenHasNoSightings() {
        Trip t2 = repository.find(DEC_1.date(), null, null).get(1);

        assertEquals(TripStatus.SCHEDULED, t2.status());
        assertNull(t2.firstSeenAt());
        assertNull(t2.lastSeenAt());
        assertNull(t2.vehicleId());
        assertNull(t2.lastSeenStop());   // not 0
        assertEquals(3, t2.lastStop());
    }

    @Test
    void filterByStatus() {
        setStatus("T1", GHOST);

        assertEquals(List.of("T1"), tripIds(repository.find(DEC_1.date(), null, GHOST)));
    }

    @Test
    void filterByRoute() {
        assertEquals(List.of("T1", "T2"), tripIds(repository.find(DEC_1.date(), "11", null)));
        assertTrue(repository.find(DEC_1.date(), "39", null).isEmpty());
    }

    @Test
    void bothFiltersTogether() {
        setStatus("T1", GHOST);

        assertEquals(List.of("T1"), tripIds(repository.find(DEC_1.date(), "11", GHOST)));
        assertTrue(repository.find(DEC_1.date(), "39", GHOST).isEmpty());
    }

    @Test
    void otherServiceDatesAreLeftOut() {
        assertTrue(repository.find(LocalDate.of(2026, 12, 2), null, null).isEmpty());
    }

    private void setStatus(String tripId, TripStatus status) {
        jdbcTemplate.update("UPDATE trip_statuses SET status = ? WHERE trip_id = ?", status.name(), tripId);
    }

    private static List<String> tripIds(List<Trip> trips) {
        return trips.stream().map(Trip::tripId).toList();
    }

    // "2026-12-01T08:00" in Ottawa winter time (EST)
    private static Instant est(String localTime) {
        return OffsetDateTime.parse(localTime + "-05:00").toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}