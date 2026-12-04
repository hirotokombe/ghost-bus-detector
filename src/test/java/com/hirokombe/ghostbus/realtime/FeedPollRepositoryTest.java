package com.hirokombe.ghostbus.realtime;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;

import static com.hirokombe.ghostbus.realtime.FeedType.TRIP_UPDATES;
import static com.hirokombe.ghostbus.realtime.FeedType.VEHICLE_POSITIONS;
import static org.junit.jupiter.api.Assertions.*;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false"})
class FeedPollRepositoryTest {

    @Autowired
    private FeedPollRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void emptyTheLogbook() {
        jdbcTemplate.execute("TRUNCATE feed_polls RESTART IDENTITY");
    }

    @Test
    void savesASuccessfulPoll() {
        repository.insert(FeedPoll.succeeded(VEHICLE_POSITIONS, at("19:27:48"), at("19:26:58"), 364));

        assertEquals("VEHICLE_POSITIONS", column("feed_type", String.class));
        assertEquals(at("19:27:48"), column("polled_at", OffsetDateTime.class).toInstant());
        assertTrue(column("success", Boolean.class));
        assertEquals(200, column("http_status", Integer.class));
        assertEquals(at("19:26:58"), column("feed_timestamp", OffsetDateTime.class).toInstant());
        assertEquals(364, column("entity_count", Integer.class));
        assertNull(column("error_message", String.class));
    }

    @Test
    void savesARejectedPoll() {
        repository.insert(FeedPoll.failed(VEHICLE_POSITIONS, at("19:29:20"), 401, "HTTP 401"));

        assertFalse(column("success", Boolean.class));
        assertEquals(401, column("http_status", Integer.class));
        assertEquals("HTTP 401", column("error_message", String.class));
        assertNull(column("feed_timestamp", OffsetDateTime.class));
        assertNull(column("entity_count", Integer.class));
    }

    @Test
    void savesAPollThatGotNoAnswer() {
        repository.insert(FeedPoll.failed(TRIP_UPDATES, at("19:29:20"), null, "Error downloading https://..."));

        assertNull(column("http_status", Integer.class));   // nothing answered, so no status
    }

    @Test
    void latestFeedTimestampIgnoresFailuresAndTheOtherFeed() {
        repository.insert(FeedPoll.succeeded(VEHICLE_POSITIONS, at("19:27:48"), at("19:26:58"), 364));
        repository.insert(FeedPoll.succeeded(VEHICLE_POSITIONS, at("19:28:49"), at("19:27:58"), 368));
        repository.insert(FeedPoll.succeeded(TRIP_UPDATES, at("19:28:50"), at("19:28:20"), 736));
        repository.insert(FeedPoll.failed(VEHICLE_POSITIONS, at("19:29:20"), 500, "HTTP 500"));

        assertEquals(Optional.of(at("19:27:58")), repository.latestFeedTimestamp(VEHICLE_POSITIONS));
        assertEquals(Optional.of(at("19:28:20")), repository.latestFeedTimestamp(TRIP_UPDATES));
    }

    @Test
    void noPollsYetMeansNoFeedTimestamp() {
        assertEquals(Optional.empty(), repository.latestFeedTimestamp(VEHICLE_POSITIONS));
    }

    private static Instant at(String utcTime) {
        return Instant.parse("2026-12-04T" + utcTime + "Z");
    }

    // One column of the only row in feed_polls
    private <T> T column(String column, Class<T> type) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM feed_polls", type);
    }
}