package com.hirokombe.ghostbus.planner;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import com.hirokombe.ghostbus.gtfs.calendar.ServiceDay;
import com.hirokombe.ghostbus.gtfs.importer.GtfsScheduleImporter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class TripStatusRepositoryTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");
    private static final ZoneId OTTAWA = ZoneId.of("America/Toronto");
    private static final ServiceDay DEC_1 = new ServiceDay(LocalDate.of(2026, 12, 1), OTTAWA);
    private static final ServiceDay DEC_2 = new ServiceDay(LocalDate.of(2026, 12, 2), OTTAWA);

    // Both trips end at stop C (45.42, -75.68)
    private static final PlannedTrip T1 = new PlannedTrip("T1", "11", "11", "To C", 0, 28800, 29400, 3, 45.42, -75.68);
    private static final PlannedTrip T2 = new PlannedTrip("T2", "11", "11", "To C", 0, 89400, 91800, 3, 45.42, -75.68);

    // The new schedule became active at 2:00 p.m. on Dec 1
    private static final Instant SWITCH_OVER = OffsetDateTime.parse("2026-12-01T14:00-05:00").toInstant();

    @Autowired
    private GtfsScheduleImporter importer;

    @Autowired
    private TripStatusRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long oldVersion;      // SUPERSEDED
    private long activeVersion;   // ACTIVE

    @BeforeEach
    void loadTheTinyFeedTwice() {
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");
        oldVersion = importer.importFrom(TINY_FEED, "test", "hash-1");
        activeVersion = importer.importFrom(TINY_FEED, "test", "hash-2");
    }

    // SAVING PLANNED TRIPS

    @Test
    void savesOneScheduledRowPerTripWithRealTimes() {
        repository.insertScheduled(DEC_1, activeVersion, List.of(T1, T2));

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
        repository.insertScheduled(DEC_1, activeVersion, List.of(T1, T2));
        repository.insertScheduled(DEC_1, activeVersion, List.of(T1, T2));

        assertEquals(2, countRows());
    }

    @Test
    void runningAgainDoesNotResetAStatus() {
        repository.insertScheduled(DEC_1, activeVersion, List.of(T1));
        jdbcTemplate.update("UPDATE trip_statuses SET status = 'TRACKED' WHERE trip_id = 'T1'");

        repository.insertScheduled(DEC_1, activeVersion, List.of(T1));

        assertEquals("TRACKED", statusOf("T1"));
    }

    @Test
    void savesTheLastStopsLocation() {
        repository.insertScheduled(DEC_1, activeVersion, List.of(T1));

        Map<String, Object> row = lastStopOf("T1");
        assertEquals(45.42, row.get("last_stop_lat"));
        assertEquals(-75.68, row.get("last_stop_lon"));
    }

    @Test
    void savesNoLocationWhenTheStopHasNone() {
        PlannedTrip noLocation = new PlannedTrip("T1", "11", "11", "To C", 0, 28800, 29400, 3, null, null);

        repository.insertScheduled(DEC_1, activeVersion, List.of(noLocation));

        Map<String, Object> row = lastStopOf("T1");
        assertNull(row.get("last_stop_lat"));
        assertNull(row.get("last_stop_lon"));
    }

    // MID-DAY SCHEDULE CHANGE

    @Test
    void findsRowsFromAnOlderVersion() {
        save(DEC_1, oldVersion, "10000010", "22:48", "SCHEDULED");

        assertTrue(repository.hasRowsFromOtherVersions(DEC_1.date(), activeVersion));
    }

    @Test
    void rowsOnlyFromTheActiveVersionAreNotOlder() {
        save(DEC_1, activeVersion, "H", "22:50", "SCHEDULED");

        assertFalse(repository.hasRowsFromOtherVersions(DEC_1.date(), activeVersion));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SCHEDULED", "DUE", "MISSING", "GHOST"})
    void removesOldGuessesAfterTheSwitchOver(String status) {   // examples R1, R5
        save(DEC_1, oldVersion, "10000010", "22:48", status);

        int removed = repository.removeUnseenFromOtherVersions(DEC_1.date(), activeVersion, SWITCH_OVER);

        assertEquals(1, removed);
        assertEquals(0, countRows());
    }

    @Test
    void removesAnOldTripStartingExactlyAtTheSwitchOver() {   // example R6
        save(DEC_1, oldVersion, "E", "14:00", "SCHEDULED");

        assertEquals(1, repository.removeUnseenFromOtherVersions(DEC_1.date(), activeVersion, SWITCH_OVER));
    }

    @Test
    void keepsOldRowsThatStartedBeforeTheSwitchOver() {   // examples R2, R3
        save(DEC_1, oldVersion, "A", "08:00", "COMPLETED");
        save(DEC_1, oldVersion, "B", "13:30", "MISSING");

        assertEquals(0, repository.removeUnseenFromOtherVersions(DEC_1.date(), activeVersion, SWITCH_OVER));
        assertEquals(2, countRows());
    }

    @ParameterizedTest
    @ValueSource(strings = {"TRACKED", "VANISHED", "COMPLETED", "CANCELLED"})
    void keepsOldRowsTheFeedReported(String status) {   // example R4
        save(DEC_1, oldVersion, "C", "14:05", status);

        assertEquals(0, repository.removeUnseenFromOtherVersions(DEC_1.date(), activeVersion, SWITCH_OVER));
        assertEquals(status, statusOf("C"));
    }

    @Test
    void keepsRowsFromTheActiveVersion() {
        save(DEC_1, activeVersion, "H", "22:50", "SCHEDULED");

        assertEquals(0, repository.removeUnseenFromOtherVersions(DEC_1.date(), activeVersion, SWITCH_OVER));
    }

    @Test
    void onlyTouchesTheGivenServiceDate() {
        save(DEC_2, oldVersion, "10000010", "22:48", "SCHEDULED");

        assertEquals(0, repository.removeUnseenFromOtherVersions(DEC_1.date(), activeVersion, SWITCH_OVER));
    }

    // Saves one trip lasting 10 minutes, then sets its status as if the state engine had changed it
    private void save(ServiceDay day, long version, String tripId, String startTime, String status) {
        int start = LocalTime.parse(startTime).toSecondOfDay();
        PlannedTrip trip = new PlannedTrip(tripId, "11", "11", "To C", 0, start, start + 600, 3, null, null);
        repository.insertScheduled(day, version, List.of(trip));
        jdbcTemplate.update("UPDATE trip_statuses SET status = ? WHERE service_date = ? AND trip_id = ?",
                status, day.date(), tripId);
    }

    private long countRows() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM trip_statuses", Long.class);
    }

    private String statusOf(String tripId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM trip_statuses WHERE trip_id = ?", String.class, tripId);
    }

    private Map<String, Object> lastStopOf(String tripId) {
        return jdbcTemplate.queryForMap(
                "SELECT last_stop_lat, last_stop_lon FROM trip_statuses WHERE trip_id = ?", tripId);
    }
}