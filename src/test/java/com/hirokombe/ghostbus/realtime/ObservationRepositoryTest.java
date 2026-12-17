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
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class ObservationRepositoryTest {

    // When the poll that downloaded the saved snapshot finished
    private static final Instant RECEIVED_AT = Instant.parse("2026-12-04T17:36:52Z");

    // A later poll; used as the cutoff, so RECEIVED_AT rows are "old" and these are kept
    private static final Instant NEXT_POLL = RECEIVED_AT.plusSeconds(60);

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

    // DELETING OLD ROWS

    @Test
    void deletesVehiclesReceivedBeforeTheCutoffOnly() throws IOException {
        repository.insertVehicles(RECEIVED_AT, vehicles());
        repository.insertVehicles(NEXT_POLL, vehicles());

        assertEquals(328, repository.deleteOldVehicles(NEXT_POLL, 1000));
        assertEquals(0, countReceivedAt("vehicle_observations", RECEIVED_AT));
        assertEquals(328, countReceivedAt("vehicle_observations", NEXT_POLL));
    }

    @Test
    void rowsReceivedExactlyAtTheCutoffAreKept() throws IOException {
        repository.insertVehicles(NEXT_POLL, vehicles());

        assertEquals(0, repository.deleteOldVehicles(NEXT_POLL, 1000));
        assertEquals(328, count("vehicle_observations"));
    }

    @Test
    void oneCallDeletesAtMostOneBatch() throws IOException {
        repository.insertVehicles(RECEIVED_AT, vehicles());

        List<Integer> deleted = new ArrayList<>();
        for (int call = 0; call < 5; call++) {
            deleted.add(repository.deleteOldVehicles(NEXT_POLL, 100));
        }

        assertEquals(List.of(100, 100, 100, 28, 0), deleted);
        assertEquals(0, count("vehicle_observations"));
    }

    @Test
    void deletesTripUpdatesReceivedBeforeTheCutoffOnly() throws IOException {
        repository.insertTripUpdates(RECEIVED_AT, tripUpdates());
        repository.insertTripUpdates(NEXT_POLL, tripUpdates());

        assertEquals(582, repository.deleteOldTripUpdates(NEXT_POLL, 1000));
        assertEquals(0, countReceivedAt("trip_update_observations", RECEIVED_AT));
        assertEquals(582, countReceivedAt("trip_update_observations", NEXT_POLL));
    }

    @Test
    void deletingTripUpdatesLeavesVehiclesAlone() throws IOException {
        repository.insertVehicles(RECEIVED_AT, vehicles());
        repository.insertTripUpdates(RECEIVED_AT, tripUpdates());

        repository.deleteOldTripUpdates(NEXT_POLL, 1000);

        assertEquals(0, count("trip_update_observations"));
        assertEquals(328, count("vehicle_observations"));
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

    // Rows of one table that arrived in the poll at receivedAt
    private long countReceivedAt(String table, Instant receivedAt) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE received_at = ?",
                Long.class, receivedAt.atOffset(ZoneOffset.UTC));
    }
}