package com.hirokombe.ghostbus.gtfs.importer;

import com.hirokombe.ghostbus.gtfs.GtfsCsvReader;
import com.hirokombe.ghostbus.gtfs.GtfsRow;
import com.hirokombe.ghostbus.gtfs.model.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

@Component
public class GtfsScheduleImporter {

    private static final Logger log = LoggerFactory.getLogger(GtfsScheduleImporter.class);

    private final GtfsScheduleWriter writer;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transaction;
    private final FeedVersionRepository feedVersions;
    private final GtfsCsvReader reader = new GtfsCsvReader();

    public GtfsScheduleImporter(GtfsScheduleWriter writer,
                                JdbcTemplate jdbcTemplate,
                                PlatformTransactionManager transactionManager,
                                FeedVersionRepository feedVersions) {
        this.writer = writer;
        this.jdbcTemplate = jdbcTemplate;
        this.transaction = new TransactionTemplate(transactionManager);
        this.feedVersions = feedVersions;
    }

    /**
     * Replaces the schedule with the GTFS files in {@code directory} and records the attempt in feed_versions.
     * Returns the new feed version's id. If the load fails, the previous schedule stays ACTIVE,
     * this version is marked FAILED, and the exception is rethrown.
     */
    public long importFrom(Path directory, String sourceUrl, String zipSha256) {
        // Outside a transaction this commits on its own, so the row survives a failed load
        long id = feedVersions.insertLoading(sourceUrl, zipSha256);
        long start = System.nanoTime();
        try {
            // Also saved on its own, so a failed load still shows which version failed
            readFeedInfo(directory).ifPresent(feedInfo -> feedVersions.setFeedInfo(id, feedInfo));
            transaction.executeWithoutResult(status -> {
                loadSchedule(directory);
                // Same transaction as the load: the new schedule and its ACTIVE mark commit together
                feedVersions.markActive(id);
            });
        } catch (RuntimeException e) {
            feedVersions.markFailed(id, NestedExceptionUtils.getMostSpecificCause(e).toString());
            throw e;
        }
        log.info("Feed version {} imported in {} ms", id, millisSince(start));
        return id;
    }

    private void loadSchedule(Path directory) {
        // Empty every schedule table at once; tables that reference each other must be in the same statement
        long truncateStart = System.nanoTime();
        jdbcTemplate.execute("""
            TRUNCATE stop_times, trips, routes, agency, stops,
                     calendar_dates, calendar, services, shapes, shape_definitions
            """);
        log.info("Truncate: {} ms", millisSince(truncateStart));

        readFile(directory, "agency.txt", row -> writer.insertAgency(GtfsAgency.from(row)));
        readFile(directory, "routes.txt", row -> writer.insertRoute(GtfsRoute.from(row)));
        readFile(directory, "stops.txt", row -> writer.insertStop(GtfsStop.from(row)));

        // Small files: keep their rows in memory to build services
        List<GtfsCalendar> calendars = new ArrayList<>();
        readFile(directory, "calendar.txt", row -> calendars.add(GtfsCalendar.from(row)));
        List<GtfsCalendarDate> calendarDates = new ArrayList<>();
        readFile(directory, "calendar_dates.txt", row -> calendarDates.add(GtfsCalendarDate.from(row)));

        // Parents first: calendar and calendar_dates reference services
        writer.insertServices(calendars, calendarDates);
        for (GtfsCalendar calendar : calendars) {
            writer.insertCalendar(calendar);
        }
        for (GtfsCalendarDate calendarDate : calendarDates) {
            writer.insertCalendarDate(calendarDate);
        }

        // shapes.txt is too big to keep in memory: first pass collects only the IDs
        Set<String> shapeIds = new LinkedHashSet<>();
        readFile(directory, "shapes.txt", row -> shapeIds.add(row.required("shape_id")));
        for (String shapeId : shapeIds) {
            writer.insertShapeDefinition(shapeId);
        }

        // Second pass: insert the points, 1,000 per batch
        List<GtfsShape> shapeBatch = new ArrayList<>();
        long shapesStart = System.nanoTime();
        readFile(directory, "shapes.txt", row -> {
            shapeBatch.add(GtfsShape.from(row));
            if (shapeBatch.size() == 1_000) {
                writer.insertShapes(shapeBatch);
                shapeBatch.clear();
            }
        });
        if (!shapeBatch.isEmpty()) {
            // The last batch is usually not full
            writer.insertShapes(shapeBatch);
        }
        log.info("Shapes: {} ms", millisSince(shapesStart));

        // trips reference routes, services and shape_definitions, all loaded above
        List<GtfsTrip> tripBatch = new ArrayList<>();
        long tripsStart = System.nanoTime();
        readFile(directory, "trips.txt", row -> {
            tripBatch.add(GtfsTrip.from(row));
            if (tripBatch.size() == 1_000) {
                writer.insertTrips(tripBatch);
                tripBatch.clear();
            }
        });
        if (!tripBatch.isEmpty()) {
            writer.insertTrips(tripBatch);
        }
        log.info("Trips: {} ms", millisSince(tripsStart));

        // stop_times with COPY, 10,000 rows per COPY command
        List<GtfsStopTime> stopTimeBatch = new ArrayList<>();
        AtomicLong stopTimes = new AtomicLong();
        long stopTimesStart = System.nanoTime();
        readFile(directory, "stop_times.txt", row -> {
            stopTimeBatch.add(GtfsStopTime.from(row));
            if (stopTimeBatch.size() == 10_000) {
                stopTimes.addAndGet(writer.copyStopTimes(stopTimeBatch));
                stopTimeBatch.clear();
            }
        });
        if (!stopTimeBatch.isEmpty()) {
            stopTimes.addAndGet(writer.copyStopTimes(stopTimeBatch));
        }
        log.info("Stop times (COPY): {} rows in {} ms", stopTimes.get(), millisSince(stopTimesStart));
    }

    private Optional<GtfsFeedInfo> readFeedInfo(Path directory) {
        // feed_info.txt is optional in GTFS
        if (!Files.exists(directory.resolve("feed_info.txt"))) {
            return Optional.empty();
        }
        List<GtfsFeedInfo> rows = new ArrayList<>();
        readFile(directory, "feed_info.txt", row -> rows.add(GtfsFeedInfo.from(row)));
        if (rows.size() != 1) {
            throw new IllegalArgumentException("feed_info.txt must have exactly one data row, found " + rows.size());
        }
        return Optional.of(rows.getFirst());
    }

    private void readFile(Path directory, String fileName, Consumer<GtfsRow> handler) {
        try (InputStream in = Files.newInputStream(directory.resolve(fileName))) {
            reader.read(fileName, in, handler);
        } catch (IOException e) {
            throw new UncheckedIOException("Error opening " + fileName, e);
        }
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}