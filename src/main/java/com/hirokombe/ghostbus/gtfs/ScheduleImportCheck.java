package com.hirokombe.ghostbus.gtfs;

import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@Component
@Profile("import-check")
public class ScheduleImportCheck implements CommandLineRunner {

    private static final Path FEED_DIRECTORY = Path.of("data/gtfs/GTFSExport");
    // FAILURE TEST: comment out the line above and use this one, then switch back
    // private static final Path FEED_DIRECTORY = Path.of("data/gtfs/does-not-exist");

    private static final String SOURCE_URL = FEED_DIRECTORY.toAbsolutePath().toUri().toString();
    // Placeholder: a folder has no zip to hash; the real hash comes with the download
    private static final String ZIP_SHA256 = "local-folder";

    private static final String TRIP_ID = "10000010";

    // Fixed names, never user input, so joining them into the SQL is safe
    private static final List<String> TABLES = List.of(
            "agency", "routes", "stops", "services", "calendar", "calendar_dates",
            "shape_definitions", "shapes", "trips", "stop_times");

    private static final String FIRST_AND_LAST_STOP = """
            SELECT stop_sequence, stop_id, arrival_time_seconds, departure_time_seconds,
                   pickup_type, drop_off_type, shape_dist_traveled
            FROM stop_times
            WHERE trip_id = ?
              AND stop_sequence IN (
                  (SELECT MIN(stop_sequence) FROM stop_times WHERE trip_id = ?),
                  (SELECT MAX(stop_sequence) FROM stop_times WHERE trip_id = ?))
            ORDER BY stop_sequence
            """;

    private static final String FEED_VERSIONS = """
            SELECT id, status, publisher_version, feed_start_date, feed_end_date,
                   import_started_at, import_finished_at, error_message
            FROM feed_versions
            ORDER BY id
            """;

    private final GtfsScheduleImporter importer;
    private final JdbcTemplate jdbcTemplate;

    public ScheduleImportCheck(GtfsScheduleImporter importer, JdbcTemplate jdbcTemplate) {
        this.importer = importer;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(String... args) {
        long start = System.nanoTime();
        try {
            long id = importer.importFrom(FEED_DIRECTORY, SOURCE_URL, ZIP_SHA256);
            System.out.println("Committed: feed version " + id);
        } catch (RuntimeException e) {
            System.out.println("Rolled back: " + e.getMessage());
            e.printStackTrace();
        }
        long millis = (System.nanoTime() - start) / 1_000_000;
        System.out.println("Total time: " + millis + " ms");

        for (String table : TABLES) {
            Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
            System.out.println(table + ": " + count);
        }

        List<Map<String, Object>> rows =
                jdbcTemplate.queryForList(FIRST_AND_LAST_STOP, TRIP_ID, TRIP_ID, TRIP_ID);
        System.out.println("Trip " + TRIP_ID + " first and last stop_times rows:");
        rows.forEach(System.out::println);

        System.out.println("feed_versions:");
        jdbcTemplate.queryForList(FEED_VERSIONS).forEach(System.out::println);
    }
}