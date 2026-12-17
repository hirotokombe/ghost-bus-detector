package com.hirokombe.ghostbus.gtfs.calendar;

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
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class ServiceCalendarRepositoryTest {

    private static final Path TINY_FEED = Path.of("src/test/resources/gtfs/tiny");

    @Autowired
    private GtfsScheduleImporter importer;

    @Autowired
    private ServiceCalendarRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void loadTheTinyFeed() {
        jdbcTemplate.execute("TRUNCATE feed_versions RESTART IDENTITY CASCADE");
        importer.importFrom(TINY_FEED, "test", "hash-1");
    }

    @Test
    void weekdayServiceRunsOnANormalWeekday() {
        ServiceCalendar calendar = repository.load();

        assertEquals(Set.of("WK"), calendar.activeServiceIds(LocalDate.of(2026, 12, 1)));
    }

    @Test
    void removedDateHasNoService() {
        ServiceCalendar calendar = repository.load();

        assertEquals(Set.of(), calendar.activeServiceIds(LocalDate.of(2026, 12, 25)));
    }

    @Test
    void addedOnlyServiceRunsOnItsDate() {
        ServiceCalendar calendar = repository.load();

        assertEquals(Set.of("HOL"), calendar.activeServiceIds(LocalDate.of(2026, 12, 26)));
    }
}