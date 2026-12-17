package com.hirokombe.ghostbus.realtime;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;

import static com.hirokombe.ghostbus.realtime.FeedType.TRIP_UPDATES;
import static com.hirokombe.ghostbus.realtime.FeedType.VEHICLE_POSITIONS;
import static org.junit.jupiter.api.Assertions.*;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class FeedHealthServiceTest {

    @Autowired
    private FeedHealthService feedHealth;

    @Autowired
    private FeedPollRepository polls;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void emptyTheLogbook() {
        jdbcTemplate.execute("TRUNCATE feed_polls RESTART IDENTITY");
    }

    @Test
    void healthySinceTheLaterFeedStarted() {
        vehicles("19:58:01", "19:58:41");
        vehicles("19:59:01", "19:59:42");
        tripUpdates("19:57:55", "19:58:42");
        tripUpdates("19:58:23", "19:59:12");

        assertEquals(at("19:58:42"), feedHealth.current(at("20:00:00")).healthySince());
    }

    @Test
    void unhealthyWhenTripUpdatesStopEvenIfBusesStillArrive() {
        vehicles("19:58:01", "19:58:41");
        vehicles("19:59:01", "19:59:42");
        vehicles("20:00:04", "20:00:43");
        vehicles("20:01:31", "20:01:44");
        vehicles("20:02:32", "20:02:45");
        tripUpdates("19:57:55", "19:58:42");   // last trip-updates feed → stale after 20:00:55

        assertNull(feedHealth.current(at("20:03:00")).healthySince());
    }

    @Test
    void unhealthyBeforeAnyPoll() {
        assertNull(feedHealth.current(at("20:00:00")).healthySince());
    }

    private void vehicles(String builtAt, String firstSeenAt) {
        polls.insert(FeedPoll.succeeded(VEHICLE_POSITIONS, at(firstSeenAt), at(builtAt), 400));
    }

    private void tripUpdates(String builtAt, String firstSeenAt) {
        polls.insert(FeedPoll.succeeded(TRIP_UPDATES, at(firstSeenAt), at(builtAt), 850));
    }

    private static Instant at(String utcTime) {
        return Instant.parse("2026-12-04T" + utcTime + "Z");
    }
}