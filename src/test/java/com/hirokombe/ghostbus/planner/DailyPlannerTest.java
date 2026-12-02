package com.hirokombe.ghostbus.planner;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import com.hirokombe.ghostbus.gtfs.importer.GtfsScheduleImporter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false"})
class DailyPlannerTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");

    @Autowired
    private GtfsScheduleImporter importer;

    @Autowired
    private DailyPlanner planner;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void loadTheTinyFeed() {
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");
        importer.importFrom(TINY_FEED, "test", "hash-1");
    }

    @Test
    void plansTheWeekdayTripOnANormalWeekday() {
        assertEquals(1, planner.planDay(LocalDate.of(2026, 12, 1)));   // Tue: WK runs

        assertEquals(List.of("T1"), savedTripIds());
    }

    @Test
    void plansNothingOnARemovedDay() {
        assertEquals(0, planner.planDay(LocalDate.of(2026, 12, 25)));  // Fri: WK removed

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

        assertEquals(0, planner.planDay(LocalDate.of(2026, 12, 1)));
    }

    private List<String> savedTripIds() {
        return jdbcTemplate.queryForList("SELECT trip_id FROM trip_statuses ORDER BY trip_id", String.class);
    }
}