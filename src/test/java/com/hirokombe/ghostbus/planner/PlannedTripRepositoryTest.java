package com.hirokombe.ghostbus.planner;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import com.hirokombe.ghostbus.gtfs.importer.GtfsScheduleImporter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class PlannedTripRepositoryTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");

    // The two trips in the tiny feed, as the repository should return them
    private static final PlannedTrip T1 = new PlannedTrip("T1", "11", "11", "To C", 0, 28800, 29400, 3, 45.42, -75.68);
    private static final PlannedTrip T2 = new PlannedTrip("T2", "11", "11", "To C", 0, 89400, 91800, 3, 45.42, -75.68);

    @Autowired
    private GtfsScheduleImporter importer;

    @Autowired
    private PlannedTripRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void loadTheTinyFeed() {
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");
        importer.importFrom(TINY_FEED, "test", "hash-1");
    }

    @Test
    void findsATripWithItsTimesAndLastStop() {
        assertEquals(List.of(T1), repository.findByServiceIds(Set.of("WK")));
    }

    @Test
    void keepsTimesPastMidnightAsSeconds() {
        assertEquals(List.of(T2), repository.findByServiceIds(Set.of("HOL")));
    }

    @Test
    void returnsTripsOfAllGivenServicesInStartOrder() {
        assertEquals(List.of(T1, T2), repository.findByServiceIds(Set.of("WK", "HOL")));
    }

    @Test
    void returnsNoTripsForNoServices() {
        assertEquals(List.of(), repository.findByServiceIds(Set.of()));
    }

    @Test
    void leavesOutTrainTrips() {
        // A Line 4 train on the same service as T1 (route_type 0 = light rail)
        jdbcTemplate.update("INSERT INTO routes (route_id, agency_id, route_short_name, route_type) "
                + "VALUES ('4-354', '1', '4', 0)");
        jdbcTemplate.update("INSERT INTO trips (trip_id, route_id, service_id, trip_headsign) "
                + "VALUES ('TR1', '4-354', 'WK', 'Airport')");
        jdbcTemplate.update("INSERT INTO stop_times (trip_id, stop_sequence, stop_id, arrival_time_seconds, departure_time_seconds) "
                + "VALUES ('TR1', 1, 'A1', 28800, 28800), ('TR1', 2, 'C', 29400, 29400)");

        assertEquals(List.of(T1), repository.findByServiceIds(Set.of("WK")));   // the bus only
    }
}