package com.hirokombe.ghostbus.gtfs.importer;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class GtfsScheduleImporterTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");

    @Autowired
    private GtfsScheduleImporter importer;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void startWithAnEmptyLogbook() {
        // Each test starts from a clean feed_versions table (CASCADE also empties trip_statuses)
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");
    }

    @Test
    void importsEveryTableOfATinyFeed() {
        long id = importer.importFrom(TINY_FEED, "test", "hash-1");

        assertEquals(1, count("agency"));
        assertEquals(1, count("routes"));
        assertEquals(4, count("stops"));             // platform before its station still loads
        assertEquals(2, count("services"));          // WK from calendar, HOL only from calendar_dates
        assertEquals(1, count("calendar"));
        assertEquals(2, count("calendar_dates"));
        assertEquals(1, count("shape_definitions"));
        assertEquals(3, count("shapes"));
        assertEquals(2, count("trips"));
        assertEquals(6, count("stop_times"));
        assertEquals("ACTIVE", status(id));
        assertEquals("TEST-1", jdbcTemplate.queryForObject(
                "SELECT publisher_version FROM feed_versions WHERE id = ?", String.class, id));
    }

    @Test
    void storesTimesPastMidnightAsSeconds() {
        importer.importFrom(TINY_FEED, "test", "hash-1");

        Integer arrival = jdbcTemplate.queryForObject(
                "SELECT arrival_time_seconds FROM stop_times WHERE trip_id = 'T2' AND stop_sequence = 3",
                Integer.class);
        assertEquals(91800, arrival);   // 25:30:00
    }

    @Test
    void newerImportSupersedesTheActiveOne() {
        long first = importer.importFrom(TINY_FEED, "test", "hash-1");
        long second = importer.importFrom(TINY_FEED, "test", "hash-2");

        assertEquals("SUPERSEDED", status(first));
        assertEquals("ACTIVE", status(second));
    }

    @Test
    void failedImportKeepsThePreviousSchedule(@TempDir Path brokenFeed) throws IOException {
        long good = importer.importFrom(TINY_FEED, "test", "hash-1");
        copyTinyFeedWithATripOnAMissingRoute(brokenFeed);

        assertThrows(RuntimeException.class, () -> importer.importFrom(brokenFeed, "test", "hash-2"));

        assertEquals(2, count("trips"));          // the TRUNCATE was rolled back too
        assertEquals(6, count("stop_times"));
        assertEquals("ACTIVE", status(good));
        String error = jdbcTemplate.queryForObject(
                "SELECT error_message FROM feed_versions WHERE status = 'FAILED'", String.class);
        assertTrue(error.contains("trips_route_id_fkey"), error);
    }

    private void copyTinyFeedWithATripOnAMissingRoute(Path target) throws IOException {
        List<Path> files;
        try (var stream = Files.list(TINY_FEED)) {
            files = stream.toList();
        }
        for (Path file : files) {
            Files.copy(file, target.resolve(file.getFileName().toString()));
        }
        // Route 99 doesn't exist, so inserting this trip breaks trips_route_id_fkey
        Files.writeString(target.resolve("trips.txt"), """
                route_id,service_id,trip_id
                99,WK,T1
                """);
    }

    private long count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private String status(long id) {
        return jdbcTemplate.queryForObject("SELECT status FROM feed_versions WHERE id = ?", String.class, id);
    }
}