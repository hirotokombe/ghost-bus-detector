package com.hirokombe.ghostbus.gtfs.importer;

import com.hirokombe.ghostbus.gtfs.model.GtfsFeedInfo;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.Optional;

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

    private static final String SET_FEED_INFO = """
            UPDATE feed_versions
            SET publisher_version = ?, feed_start_date = ?, feed_end_date = ?
            WHERE id = ?
            """;

    private static final String FIND_ACTIVE_SHA256 =
            "SELECT zip_sha256 FROM feed_versions WHERE status = 'ACTIVE'";

    private static final String FAIL_INTERRUPTED = """
            UPDATE feed_versions
            SET status = 'FAILED', import_finished_at = clock_timestamp(),
                error_message = 'Interrupted: the app stopped during the import'
            WHERE status = 'LOADING'
            """;

    private static final String FIND_ACTIVE_ID =
            "SELECT id FROM feed_versions WHERE status = 'ACTIVE'";

    private static final String FIND_ACTIVE =
            "SELECT id, import_finished_at FROM feed_versions WHERE status = 'ACTIVE'";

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

    public void setFeedInfo(long id, GtfsFeedInfo feedInfo) {
        jdbcTemplate.update(SET_FEED_INFO,
                feedInfo.feedVersion(),
                feedInfo.feedStartDate(),
                feedInfo.feedEndDate(),
                id);
    }

    public Optional<String> findActiveZipSha256() {
        return jdbcTemplate.queryForList(FIND_ACTIVE_SHA256, String.class).stream().findFirst();
    }

    public int failInterruptedImports() {
        return jdbcTemplate.update(FAIL_INTERRUPTED);
    }

    public Optional<Long> findActiveId() {
        return jdbcTemplate.queryForList(FIND_ACTIVE_ID, Long.class).stream().findFirst();
    }

    public Optional<ActiveFeedVersion> findActive() {
        return jdbcTemplate.query(FIND_ACTIVE, (rs, rowNum) -> new ActiveFeedVersion(
                        rs.getLong("id"),
                        rs.getObject("import_finished_at", OffsetDateTime.class).toInstant()
                ))
                .stream().findFirst();
    }
}