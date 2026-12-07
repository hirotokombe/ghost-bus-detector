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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false",
        "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class ObservationRetentionTest {

    // The saved snapshot's poll ("old" in these tests) and a later poll used as the cutoff
    private static final Instant OLD_POLL = Instant.parse("2026-12-04T17:36:52Z");
    private static final Instant NEXT_POLL = OLD_POLL.plusSeconds(60);

    @Autowired
    private ObservationRetention retention;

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

    @Test
    void deletesEveryOldRowOfBothTablesInSeveralBatches() throws IOException {
        saveBothFeedsAt(OLD_POLL);
        saveBothFeedsAt(NEXT_POLL);

        assertEquals(new DeletedRows(328, 582), retention.deleteOlderThan(NEXT_POLL, 100));
        assertEquals(328, count("vehicle_observations"));
        assertEquals(582, count("trip_update_observations"));
    }

    @Test
    void stopsWhenTheRowsDivideExactlyIntoBatches() throws IOException {
        repository.insertVehicles(OLD_POLL, vehicles());

        // 328 = 4 x 82: four full batches, then one empty batch ends the loop
        assertEquals(new DeletedRows(328, 0), retention.deleteOlderThan(NEXT_POLL, 82));
        assertEquals(0, count("vehicle_observations"));
    }

    @Test
    void nothingOlderThanTheCutoffDeletesNothing() throws IOException {
        saveBothFeedsAt(NEXT_POLL);

        assertEquals(new DeletedRows(0, 0), retention.deleteOlderThan(NEXT_POLL, 100));
        assertEquals(328, count("vehicle_observations"));
    }

    @Test
    void batchSizeBelowOneIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> retention.deleteOlderThan(NEXT_POLL, 0));
    }

    @Test
    void jobDeletesRowsOlderThanKeepCountedBackFromNow() throws IOException {
        saveBothFeedsAt(OLD_POLL);
        saveBothFeedsAt(NEXT_POLL);
        // "Now" is exactly 7 days after NEXT_POLL, so the cutoff is NEXT_POLL: OLD_POLL goes, NEXT_POLL stays
        Clock now = Clock.fixed(NEXT_POLL.plus(Duration.ofDays(7)), ZoneOffset.UTC);
        ObservationRetentionJob job = new ObservationRetentionJob(retention, now, Duration.ofDays(7), 100);

        job.deleteOldObservations();

        assertEquals(328, count("vehicle_observations"));
        assertEquals(582, count("trip_update_observations"));
    }

    @Test
    void jobRefusesToKeepLessThanADay() {
        Clock now = Clock.fixed(NEXT_POLL, ZoneOffset.UTC);

        assertThrows(IllegalStateException.class,
                () -> new ObservationRetentionJob(retention, now, Duration.ofHours(7), 100));
    }

    private void saveBothFeedsAt(Instant receivedAt) throws IOException {
        repository.insertVehicles(receivedAt, vehicles());
        repository.insertTripUpdates(receivedAt, tripUpdates());
    }

    private List<VehicleObservation> vehicles() throws IOException {
        return decoder.decodeVehiclePositions(read("vehicle-positions.pb")).observations();
    }

    private List<TripUpdateObservation> tripUpdates() throws IOException {
        return decoder.decodeTripUpdates(read("trip-updates.pb")).observations();
    }

    private long count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private static byte[] read(String fileName) throws IOException {
        try (InputStream in = ObservationRetentionTest.class.getResourceAsStream("/gtfsrt/" + fileName)) {
            return in.readAllBytes();
        }
    }
}