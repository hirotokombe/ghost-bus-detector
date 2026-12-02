package com.hirokombe.ghostbus.planner;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import com.hirokombe.ghostbus.gtfs.calendar.ServiceDay;
import com.hirokombe.ghostbus.gtfs.importer.GtfsScheduleImporter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false"})
class TripStatusRepositoryTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");
    private static final ServiceDay DEC_1 = new ServiceDay(LocalDate.of(2026, 12, 1), ZoneId.of("America/Toronto"));

    private static final PlannedTrip T1 = new PlannedTrip("T1", "11", "11", "To C", 0, 28800, 29400, 3);
    private static final PlannedTrip T2 = new PlannedTrip("T2", "11", "11", "To C", 0, 89400, 91800, 3);

    @Autowired
    private GtfsScheduleImporter importer;

    @Autowired
    private TripStatusRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long feedVersionId;

    @BeforeEach
    void loadTheTinyFeed() {
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");
        feedVersionId = importer.importFrom(TINY_FEED, "test", "hash-1");
    }

    @Test
    void savesOneScheduledRowPerTripWithRealTimes() {
        repository.insertScheduled(DEC_1, feedVersionId, List.of(T1, T2));

        assertEquals(2, countRows());
        assertEquals("SCHEDULED", statusOf("T2"));
        // 24:50:00 on Tue Dec 1 is 12:50 a.m. on Wed Dec 2
        assertEquals(OffsetDateTime.parse("2026-12-02T00:50-05:00").toInstant(),
                jdbcTemplate.queryForObject(
                        "SELECT scheduled_start FROM trip_statuses WHERE trip_id = 'T2'",
                        OffsetDateTime.class).toInstant());
    }

    @Test
    void runningTwiceAddsNoCopies() {
        repository.insertScheduled(DEC_1, feedVersionId, List.of(T1, T2));
        repository.insertScheduled(DEC_1, feedVersionId, List.of(T1, T2));

        assertEquals(2, countRows());
    }

    @Test
    void runningAgainDoesNotResetAStatus() {
        repository.insertScheduled(DEC_1, feedVersionId, List.of(T1));
        jdbcTemplate.update("UPDATE trip_statuses SET status = 'TRACKED' WHERE trip_id = 'T1'");

        repository.insertScheduled(DEC_1, feedVersionId, List.of(T1));

        assertEquals("TRACKED", statusOf("T1"));
    }

    private long countRows() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM trip_statuses", Long.class);
    }

    private String statusOf(String tripId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM trip_statuses WHERE trip_id = ?", String.class, tripId);
    }
}