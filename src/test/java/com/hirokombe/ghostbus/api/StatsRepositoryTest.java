package com.hirokombe.ghostbus.api;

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
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static com.hirokombe.ghostbus.engine.TripStatus.GHOST;
import static com.hirokombe.ghostbus.engine.TripStatus.SCHEDULED;
import static org.junit.jupiter.api.Assertions.*;

// Tiny feed on Tue Dec 1: T1 and T2, both route 11, planned as SCHEDULED
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class StatsRepositoryTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");
    private static final ServiceDay DEC_1 = new ServiceDay(LocalDate.of(2026, 12, 1), ZoneId.of("America/Toronto"));
    private static final PlannedTrip T1 = new PlannedTrip("T1", "11", "11", "To C", 0, 28800, 29400, 3, 45.42, -75.68);
    private static final PlannedTrip T2 = new PlannedTrip("T2", "11", "11", "To C", 0, 89400, 91800, 3, 45.42, -75.68);

    @Autowired private GtfsScheduleImporter importer;
    @Autowired private TripStatusRepository tripStatuses;
    @Autowired private StatsRepository repository;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void planT1AndT2() {
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");   // also empties trip_statuses
        long feedVersionId = importer.importFrom(TINY_FEED, "test", "hash-1");
        tripStatuses.insertScheduled(DEC_1, feedVersionId, List.of(T1, T2));
    }

    @Test
    void tripsWithTheSameStatusAreCountedTogether() {
        assertEquals(List.of(new StatusCount("11", SCHEDULED, 2)),
                repository.countByRouteAndStatus(DEC_1.date()));
    }

    @Test
    void eachStatusGetsItsOwnRow() {
        jdbcTemplate.update("UPDATE trip_statuses SET status = 'GHOST' WHERE trip_id = 'T1'");

        assertEquals(List.of(new StatusCount("11", GHOST, 1), new StatusCount("11", SCHEDULED, 1)),
                repository.countByRouteAndStatus(DEC_1.date()));
    }

    @Test
    void otherServiceDatesAreLeftOut() {
        assertTrue(repository.countByRouteAndStatus(LocalDate.of(2026, 12, 2)).isEmpty());
    }
}