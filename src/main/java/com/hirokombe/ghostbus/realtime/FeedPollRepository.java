package com.hirokombe.ghostbus.realtime;

import com.hirokombe.ghostbus.engine.FeedSighting;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

// The poller's logbook: one feed_polls row per download attempt, including failed ones
@Repository
public class FeedPollRepository {

    private static final String INSERT_POLL = """
            INSERT INTO feed_polls (feed_type, polled_at, success, http_status,
                                    feed_timestamp, entity_count, error_message)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """;

    // Newest successful poll of one feed type that has a feed timestamp (uses the feed_type, polled_at index)
    private static final String LATEST_FEED_TIMESTAMP = """
            SELECT feed_timestamp FROM feed_polls
            WHERE feed_type = ? AND success AND feed_timestamp IS NOT NULL
            ORDER BY polled_at DESC
            LIMIT 1
            """;

    // Each new feed timestamp of one feed type, with when it was first downloaded, oldest first
    private static final String SIGHTINGS_SINCE = """
            SELECT feed_timestamp, MIN(polled_at) AS first_seen_at
            FROM feed_polls
            WHERE feed_type = ? AND success AND feed_timestamp IS NOT NULL AND polled_at >= ?
            GROUP BY feed_timestamp
            ORDER BY first_seen_at
            """;

    // Newest successful poll of one feed type (uses the feed_type, polled_at index)
    private static final String LATEST_SUCCESS = """
            SELECT polled_at, feed_timestamp, entity_count
            FROM feed_polls
            WHERE feed_type = ? AND success AND feed_timestamp IS NOT NULL
            ORDER BY polled_at DESC
            LIMIT 1
            """;

    private final JdbcTemplate jdbcTemplate;

    public FeedPollRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(FeedPoll poll) {
        jdbcTemplate.update(INSERT_POLL,
                poll.feedType().name(),
                utc(poll.polledAt()),
                poll.success(),
                poll.httpStatus(),
                utc(poll.feedTimestamp()),
                poll.entityCount(),
                poll.errorMessage());
    }

    public Optional<Instant> latestFeedTimestamp(FeedType feedType) {
        return jdbcTemplate.queryForList(LATEST_FEED_TIMESTAMP, OffsetDateTime.class, feedType.name())
                .stream()
                .findFirst()
                .map(OffsetDateTime::toInstant);
    }

    public Optional<FeedPoll> latestSuccess(FeedType feedType) {
        return jdbcTemplate.query(LATEST_SUCCESS, (rs, rowNum) -> FeedPoll.succeeded(
                        feedType,
                        rs.getObject("polled_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("feed_timestamp", OffsetDateTime.class).toInstant(),
                        rs.getInt("entity_count")
                ), feedType.name())
                .stream()
                .findFirst();
    }

    public List<FeedSighting> sightingsSince(FeedType feedType, Instant since) {
        return jdbcTemplate.query(SIGHTINGS_SINCE, (rs, rowNum) -> new FeedSighting(
                        rs.getObject("feed_timestamp", OffsetDateTime.class).toInstant(),
                        rs.getObject("first_seen_at", OffsetDateTime.class).toInstant()
                ),
                feedType.name(), utc(since));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

}