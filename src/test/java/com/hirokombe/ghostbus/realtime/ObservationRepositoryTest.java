package com.hirokombe.ghostbus.realtime;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false"})
class ObservationRepositoryTest {

    // When the poll that downloaded the saved snapshot finished
    private static final Instant RECEIVED_AT = Instant.parse("2026-12-04T17:36:52Z");

    @Autowired
    private ObservationRepository repository;

    @Autowired
    private GtfsRealtimeDecoder decoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void emptyTheObservationTables() {
        jdbcTemplate.execute("TRUNCATE vehicle_observations, trip_update_observations");
    }

    // VEHICLES

    @Test
    void savesEveryVehicleOfTheSnapshot() throws IOException {
        repository.insertVehicles(RECEIVED_AT, vehicles());

        assertEquals(328, count("vehicle_observations"));
    }

    @Test
    void savedBusReadsBackExactly() throws IOException {
        repository.insertVehicles(RECEIVED_AT, vehicles());

        assertEquals("4097060", busColumn("trip_id", String.class));
        assertEquals("48", busColumn("route_id", String.class));
        assertEquals(LocalDate.of(2026, 12, 4), busColumn("start_date", LocalDate.class));
        assertEquals(44400, busColumn("start_time_seconds", Integer.class));      // 12:20:00
        assertEquals(45.3985, busColumn("latitude", Double.class), 0.0001);
        assertNull(busColumn("current_stop_sequence", Integer.class));            // OC Transpo doesn't send it
        assertEquals(RECEIVED_AT, busColumn("received_at", OffsetDateTime.class).toInstant());
        assertEquals(Instant.parse("2026-12-04T17:35:37Z"),
                busColumn("vehicle_timestamp", OffsetDateTime.class).toInstant());
    }

    @Test
    void allRowsOfOnePollShareItsReceivedAt() throws IOException {
        repository.insertVehicles(RECEIVED_AT, vehicles());

        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT received_at) FROM vehicle_observations", Long.class));
    }

    @Test
    void anEmptyFeedSavesNothing() {
        repository.insertVehicles(RECEIVED_AT, List.of());

        assertEquals(0, count("vehicle_observations"));
    }

    // TRIP UPDATES

    @Test
    void savesEveryTripUpdateIncludingCancellations() throws IOException {
        repository.insertTripUpdates(RECEIVED_AT, tripUpdates());

        assertEquals(582, count("trip_update_observations"));
        assertEquals(43, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trip_update_observations WHERE schedule_relationship = 'CANCELED'", Long.class));
    }

    @Test
    void cancelledTripIsSavedWithoutABus() throws IOException {
        repository.insertTripUpdates(RECEIVED_AT, tripUpdates());

        assertEquals(29700, jdbcTemplate.queryForObject(
                "SELECT start_time_seconds FROM trip_update_observations WHERE trip_id = '5588060'", Integer.class));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT vehicle_id FROM trip_update_observations WHERE trip_id = '5588060'", String.class));
    }

    @Test
    void nextStopIsSaved() throws IOException {
        repository.insertTripUpdates(RECEIVED_AT, tripUpdates());

        assertEquals(33, jdbcTemplate.queryForObject(
                "SELECT next_stop_sequence FROM trip_update_observations WHERE trip_id = '6706060'", Integer.class));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT next_stop_sequence FROM trip_update_observations WHERE trip_id = '5588060'", Integer.class));
        assertEquals(539, jdbcTemplate.queryForObject(
                "SELECT COUNT(next_stop_sequence) FROM trip_update_observations", Long.class));
    }

    private List<VehicleObservation> vehicles() throws IOException {
        return decoder.decodeVehiclePositions(read("vehicle-positions.pb")).observations();
    }

    private List<TripUpdateObservation> tripUpdates() throws IOException {
        return decoder.decodeTripUpdates(read("trip-updates.pb")).observations();
    }

    // One column of bus 2548's row, as the given Java type
    private <T> T busColumn(String column, Class<T> type) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM vehicle_observations WHERE vehicle_id = '2548'", type);
    }

    private long count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private static byte[] read(String fileName) throws IOException {
        try (InputStream in = ObservationRepositoryTest.class.getResourceAsStream("/gtfsrt/" + fileName)) {
            return in.readAllBytes();
        }
    }
}