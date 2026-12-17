package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

// Tiny feed on Tue Dec 1: T1 (route 11, "To C") planned; buses reported in two feeds 30 s apart
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class LiveVehicleRepositoryTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");
    private static final ServiceDay DEC_1 = new ServiceDay(LocalDate.of(2026, 12, 1), ZoneId.of("America/Toronto"));
    private static final PlannedTrip T1 = new PlannedTrip("T1", "11", "11", "To C", 0, 28800, 29400, 3, 45.42, -75.68);
    private static final Instant OLDER_FEED = Instant.parse("2026-12-01T13:02:00Z");
    private static final Instant NEWEST_FEED = Instant.parse("2026-12-01T13:02:30Z");

    @Autowired private GtfsScheduleImporter importer;
    @Autowired private TripStatusRepository tripStatuses;
    @Autowired private LiveVehicleRepository repository;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void planT1() {
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");   // also empties trip_statuses
        jdbcTemplate.execute("TRUNCATE vehicle_observations");
        long feedVersionId = importer.importFrom(TINY_FEED, "test", "hash-1");
        tripStatuses.insertScheduled(DEC_1, feedVersionId, List.of(T1));
    }

    @Test
    void onlyTheNewestFeedCounts() {
        vehicle(OLDER_FEED, "4001", "T1", "11", 45.40, -75.70);
        vehicle(OLDER_FEED, "4002", "T1", "11", 45.41, -75.71);   // gone from the newest feed
        vehicle(NEWEST_FEED, "4001", "T1", "11", 45.42, -75.69);

        List<LiveVehicle> buses = repository.findNewest();

        assertEquals(1, buses.size());
        assertEquals("4001", buses.get(0).vehicleId());
        assertEquals(45.42, buses.get(0).latitude());
        assertEquals(NEWEST_FEED, buses.get(0).receivedAt());
    }

    @Test
    void aPlannedTripBringsItsStatusAndHeadsign() {
        jdbcTemplate.update("UPDATE trip_statuses SET status = 'TRACKED' WHERE trip_id = 'T1'");
        vehicle(NEWEST_FEED, "4001", "T1", "11", 45.42, -75.69);

        LiveVehicle bus = repository.findNewest().get(0);

        assertEquals(TripStatus.TRACKED, bus.status());
        assertEquals("To C", bus.headsign());
        assertEquals("11", bus.route());
    }

    @Test
    void anAddedTripHasNoStatusButKeepsItsRoute() {
        vehicle(NEWEST_FEED, "4696", "-1104212182", "163", 45.30, -75.90);   // like route 163 on Dec 5

        LiveVehicle bus = repository.findNewest().get(0);

        assertNull(bus.status());
        assertNull(bus.headsign());
        assertEquals("163", bus.route());   // from the feed, since there's no planned row
    }

    private void vehicle(Instant receivedAt, String vehicleId, String tripId, String routeId, double lat, double lon) {
        jdbcTemplate.update("""
                INSERT INTO vehicle_observations
                    (received_at, vehicle_id, trip_id, route_id, start_date, latitude, longitude, bearing)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                receivedAt.atOffset(ZoneOffset.UTC), vehicleId, tripId, routeId, DEC_1.date(), lat, lon, 90.0f);
    }
}