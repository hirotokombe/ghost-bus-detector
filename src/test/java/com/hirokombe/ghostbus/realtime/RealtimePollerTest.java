package com.hirokombe.ghostbus.realtime;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class RealtimePollerTest {

    private static final String VP_URL = "https://example.test/VehiclePositions";
    private static final String TU_URL = "https://example.test/TripUpdates";
    private static final Instant FIRST_POLL = Instant.parse("2026-12-04T19:27:48Z");
    private static final Instant SECOND_POLL = Instant.parse("2026-12-04T19:28:19Z");

    @Autowired private GtfsRealtimeDecoder decoder;
    @Autowired private ObservationRepository observations;
    @Autowired private FeedPollRepository polls;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbcTemplate;

    private final RealtimeFeedClient client = mock(RealtimeFeedClient.class);   // a fake OC Transpo
    private RealtimePoller poller;

    @BeforeEach
    void startEmpty() {
        jdbcTemplate.execute("TRUNCATE feed_polls, vehicle_observations, trip_update_observations RESTART IDENTITY");
        poller = new RealtimePoller(client, decoder, observations, polls, transactionManager, VP_URL, TU_URL);
    }

    @Test
    void savesTheVehiclesAndRecordsThePoll() throws IOException {
        when(client.fetch(VP_URL)).thenReturn(new FeedResponse(200, read("vehicle-positions.pb")));

        poller.pollVehiclePositions(FIRST_POLL);

        assertEquals(328, count("vehicle_observations"));
        assertEquals(1, count("feed_polls"));
        assertEquals(328, jdbcTemplate.queryForObject(
                "SELECT entity_count FROM feed_polls WHERE success", Integer.class));
        // every row is linked to its poll by time
        assertEquals(328, jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM vehicle_observations v
                JOIN feed_polls p ON v.received_at = p.polled_at""", Long.class));
    }

    @Test
    void theSameFeedTwiceIsSavedOnceButRecordedTwice() throws IOException {
        when(client.fetch(VP_URL)).thenReturn(new FeedResponse(200, read("vehicle-positions.pb")));

        poller.pollVehiclePositions(FIRST_POLL);
        poller.pollVehiclePositions(SECOND_POLL);   // OC Transpo hasn't rebuilt the feed yet

        assertEquals(328, count("vehicle_observations"));   // not 656
        assertEquals(2, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM feed_polls WHERE success", Long.class));
    }

    @Test
    void anErrorStatusIsRecordedAndNothingIsSaved() {
        when(client.fetch(VP_URL)).thenReturn(new FeedResponse(401, new byte[0]));

        poller.pollVehiclePositions(FIRST_POLL);

        assertEquals(0, count("vehicle_observations"));
        assertFalse(onlyPoll("success", Boolean.class));
        assertEquals(401, onlyPoll("http_status", Integer.class));
        assertEquals("HTTP 401", onlyPoll("error_message", String.class));
    }

    @Test
    void aTimeoutIsRecordedWithoutAStatus() {
        when(client.fetch(VP_URL)).thenThrow(
                new UncheckedIOException("Error downloading " + VP_URL, new IOException("timed out")));

        poller.pollVehiclePositions(FIRST_POLL);   // must not throw

        assertFalse(onlyPoll("success", Boolean.class));
        assertNull(onlyPoll("http_status", Integer.class));
        assertTrue(onlyPoll("error_message", String.class).contains("Error downloading"));
    }

    @Test
    void bytesThatAreNotAFeedAreRecordedAsAFailure() {
        when(client.fetch(VP_URL)).thenReturn(new FeedResponse(200, "not a feed".getBytes(StandardCharsets.UTF_8)));

        poller.pollVehiclePositions(FIRST_POLL);

        assertEquals(0, count("vehicle_observations"));
        assertTrue(onlyPoll("error_message", String.class).contains("Not a GTFS-Realtime feed"));
    }

    @Test
    void savesTheTripUpdatesAndRecordsThePoll() throws IOException {
        when(client.fetch(TU_URL)).thenReturn(new FeedResponse(200, read("trip-updates.pb")));

        poller.pollTripUpdates(FIRST_POLL);

        assertEquals(582, count("trip_update_observations"));
        assertEquals("TRIP_UPDATES", onlyPoll("feed_type", String.class));
        assertEquals(582, onlyPoll("entity_count", Integer.class));
    }

    private long count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    // One column of the only feed_polls row
    private <T> T onlyPoll(String column, Class<T> type) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM feed_polls", type);
    }

    private static byte[] read(String fileName) throws IOException {
        try (InputStream in = RealtimePollerTest.class.getResourceAsStream("/gtfsrt/" + fileName)) {
            return in.readAllBytes();
        }
    }
}