package com.hirokombe.ghostbus.gtfs.importer;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.time.OffsetDateTime;

import static org.junit.jupiter.api.Assertions.*;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class FeedVersionRepositoryTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");

    @Autowired
    private FeedVersionRepository feedVersions;

    @Autowired
    private GtfsScheduleImporter importer;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void startWithAnEmptyLogbook() {
        // CASCADE also empties trip_statuses
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");
    }

    @Test
    void nothingImportedMeansNoActiveVersion() {
        assertTrue(feedVersions.findActive().isEmpty());
    }

    @Test
    void findsTheActiveVersionAndWhenItBecameActive() {
        long id = importer.importFrom(TINY_FEED, "test", "hash-1");

        ActiveFeedVersion active = feedVersions.findActive().orElseThrow();

        assertEquals(id, active.id());
        assertEquals(importFinishedAt(id), active.activatedAt());
    }

    @Test
    void newerImportIsTheActiveOne() {
        long first = importer.importFrom(TINY_FEED, "test", "hash-1");
        long second = importer.importFrom(TINY_FEED, "test", "hash-2");

        ActiveFeedVersion active = feedVersions.findActive().orElseThrow();

        assertEquals(second, active.id());
        assertTrue(active.activatedAt().isAfter(importFinishedAt(first)));
    }

    private java.time.Instant importFinishedAt(long id) {
        return jdbcTemplate.queryForObject(
                        "SELECT import_finished_at FROM feed_versions WHERE id = ?", OffsetDateTime.class, id)
                .toInstant();
    }
}