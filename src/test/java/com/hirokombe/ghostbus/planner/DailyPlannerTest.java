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
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class DailyPlannerTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");
    private static final ZoneId OTTAWA = ZoneId.of("America/Toronto");
    private static final LocalDate DEC_1 = LocalDate.of(2026, 12, 1);    // Tue: WK runs, T1 at 8:00 a.m.
    private static final LocalDate DEC_25 = LocalDate.of(2026, 12, 25);  // Fri: WK removed, no trips

    @Autowired
    private GtfsScheduleImporter importer;

    @Autowired
    private DailyPlanner planner;

    @Autowired
    private TripStatusRepository tripStatuses;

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

    // PLANNING A DAY

    @Test
    void plansTheWeekdayTripOnANormalWeekday() {   // example R10: first plan of a day gets every trip
        assertEquals(1, planner.planDay(DEC_1));

        assertEquals(List.of("T1"), savedTripIds());
    }

    @Test
    void plansNothingOnARemovedDay() {
        assertEquals(0, planner.planDay(DEC_25));

        assertEquals(List.of(), savedTripIds());
    }

    @Test
    void plansTheAddedOnlyTripOnItsDate() {
        assertEquals(1, planner.planDay(LocalDate.of(2026, 12, 26)));  // Sat: HOL added

        assertEquals(List.of("T2"), savedTripIds());
    }

    @Test
    void plansNothingWhenNoScheduleIsLoaded() {
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");   // no ACTIVE row left

        assertEquals(0, planner.planDay(DEC_1));
    }

    // MID-DAY SCHEDULE CHANGE

    @Test
    void oldTripGoneFromTheNewScheduleIsReplacedByTheNewTrips() {   // examples R1, R9
        switchOverAt("2026-12-01T07:00");
        saveOld(DEC_1, "10000010", "22:48", "SCHEDULED");

        assertEquals(1, planner.planDay(DEC_1));

        assertEquals(List.of("T1"), savedTripIds());
        assertEquals(activeVersion, versionOf("T1"));
    }

    @Test
    void newTripThatStartedBeforeTheSwitchOverIsNotAdded() {   // example R8
        switchOverAt("2026-12-01T14:00");
        saveOld(DEC_1, "10000010", "22:48", "SCHEDULED");

        assertEquals(0, planner.planDay(DEC_1));

        assertEquals(List.of(), savedTripIds());
    }

    @Test
    void unseenTripInBothSchedulesGetsTheNewTimes() {   // example R7
        switchOverAt("2026-12-01T07:00");
        saveOld(DEC_1, "T1", "07:58", "SCHEDULED");   // the old schedule had T1 at 7:58

        planner.planDay(DEC_1);

        assertEquals(activeVersion, versionOf("T1"));
        assertEquals(OffsetDateTime.parse("2026-12-01T08:00-05:00").toInstant(), startOf("T1"));
    }

    @Test
    void tripTheFeedReportedKeepsItsOldRow() {   // example R4
        switchOverAt("2026-12-01T07:00");
        saveOld(DEC_1, "T1", "08:00", "TRACKED");

        planner.planDay(DEC_1);

        assertEquals(oldVersion, versionOf("T1"));
        assertEquals("TRACKED", statusOf("T1"));
    }

    @Test
    void planningAgainChangesNothing() {   // example R11
        switchOverAt("2026-12-01T07:00");
        saveOld(DEC_1, "10000010", "22:48", "SCHEDULED");
        planner.planDay(DEC_1);

        planner.planDay(DEC_1);

        assertEquals(List.of("T1"), savedTripIds());
        assertEquals(activeVersion, versionOf("T1"));
    }

    @Test
    void newScheduleWithNoTripsThatDayKeepsTheOldPlan() {   // example R12
        switchOverAt("2026-12-25T14:00");
        saveOld(DEC_25, "10000010", "22:48", "SCHEDULED");

        assertEquals(0, planner.planDay(DEC_25));

        assertEquals(List.of("10000010"), savedTripIds());
    }

    // Pretends the active schedule became active at this Ottawa time, e.g. "2026-12-01T14:00"
    private void switchOverAt(String ottawaTime) {
        jdbcTemplate.update("UPDATE feed_versions SET import_finished_at = ? WHERE id = ?",
                OffsetDateTime.parse(ottawaTime + "-05:00"), activeVersion);
    }

    // Saves a 10-minute trip planned from the old schedule, with the status the state engine gave it
    private void saveOld(LocalDate date, String tripId, String startTime, String status) {
        int start = LocalTime.parse(startTime).toSecondOfDay();
        PlannedTrip trip = new PlannedTrip(tripId, "11", "11", "To C", 0, start, start + 600, 3, null, null);
        tripStatuses.insertScheduled(new ServiceDay(date, OTTAWA), oldVersion, List.of(trip));
        jdbcTemplate.update("UPDATE trip_statuses SET status = ? WHERE service_date = ? AND trip_id = ?",
                status, date, tripId);
    }

    private List<String> savedTripIds() {
        return jdbcTemplate.queryForList("SELECT trip_id FROM trip_statuses ORDER BY trip_id", String.class);
    }

    private long versionOf(String tripId) {
        return jdbcTemplate.queryForObject(
                "SELECT feed_version_id FROM trip_statuses WHERE trip_id = ?", Long.class, tripId);
    }

    private String statusOf(String tripId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM trip_statuses WHERE trip_id = ?", String.class, tripId);
    }

    private Instant startOf(String tripId) {
        return jdbcTemplate.queryForObject(
                        "SELECT scheduled_start FROM trip_statuses WHERE trip_id = ?", OffsetDateTime.class, tripId)
                .toInstant();
    }
}