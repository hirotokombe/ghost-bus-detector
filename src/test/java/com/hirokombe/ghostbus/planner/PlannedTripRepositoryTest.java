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
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false"})
class PlannedTripRepositoryTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");

    // The two trips in the tiny feed, as the repository should return them
    private static final PlannedTrip T1 = new PlannedTrip("T1", "11", "11", "To C", 0, 28800, 29400, 3);
    private static final PlannedTrip T2 = new PlannedTrip("T2", "11", "11", "To C", 0, 89400, 91800, 3);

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
}