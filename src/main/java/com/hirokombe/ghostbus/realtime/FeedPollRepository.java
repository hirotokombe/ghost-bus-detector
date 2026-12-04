package com.hirokombe.ghostbus.realtime;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}