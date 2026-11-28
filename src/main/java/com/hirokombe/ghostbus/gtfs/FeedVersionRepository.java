package com.hirokombe.ghostbus.gtfs;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class FeedVersionRepository {

    private static final String INSERT_LOADING = """
            INSERT INTO feed_versions (source_url, zip_sha256, status)
            VALUES (?, ?, 'LOADING')
            RETURNING id
            """;

    private static final String SUPERSEDE_ACTIVE =
            "UPDATE feed_versions SET status = 'SUPERSEDED' WHERE status = 'ACTIVE'";

    private static final String MARK_ACTIVE = """
            UPDATE feed_versions
            SET status = 'ACTIVE', import_finished_at = clock_timestamp()
            WHERE id = ?
            """;

    private static final String MARK_FAILED = """
            UPDATE feed_versions
            SET status = 'FAILED', import_finished_at = clock_timestamp(), error_message = ?
            WHERE id = ?
            """;

    private final JdbcTemplate jdbcTemplate;

    public FeedVersionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long insertLoading(String sourceUrl, String zipSha256) {
        return jdbcTemplate.queryForObject(INSERT_LOADING, Long.class, sourceUrl, zipSha256);
    }

    public void markActive(long id) {
        jdbcTemplate.update(SUPERSEDE_ACTIVE);
        int updated = jdbcTemplate.update(MARK_ACTIVE, id);
        if (updated != 1) {
            throw new IllegalStateException("Feed version " + id + " not found");
        }
    }

    public void markFailed(long id, String errorMessage) {
        jdbcTemplate.update(MARK_FAILED, errorMessage, id);
    }
}