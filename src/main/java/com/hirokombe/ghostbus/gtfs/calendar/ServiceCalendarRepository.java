package com.hirokombe.ghostbus.gtfs.calendar;

import com.hirokombe.ghostbus.gtfs.model.GtfsCalendar;
import com.hirokombe.ghostbus.gtfs.model.GtfsCalendarDate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;

@Repository
public class ServiceCalendarRepository {

    private static final String SELECT_CALENDAR = """
            SELECT service_id, monday, tuesday, wednesday, thursday, friday, saturday, sunday,
                   start_date, end_date
            FROM calendar
            """;

    private static final String SELECT_CALENDAR_DATES =
            "SELECT service_id, date, exception_type FROM calendar_dates";

    private final JdbcTemplate jdbcTemplate;

    public ServiceCalendarRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // Reads the loaded schedule's calendar and calendar_dates
    public ServiceCalendar load() {
        List<GtfsCalendar> calendars = jdbcTemplate.query(SELECT_CALENDAR,
                (rs, rowNum) -> new GtfsCalendar(
                        rs.getString("service_id"),
                        rs.getBoolean("monday"),
                        rs.getBoolean("tuesday"),
                        rs.getBoolean("wednesday"),
                        rs.getBoolean("thursday"),
                        rs.getBoolean("friday"),
                        rs.getBoolean("saturday"),
                        rs.getBoolean("sunday"),
                        rs.getObject("start_date", LocalDate.class),
                        rs.getObject("end_date", LocalDate.class)));

        List<GtfsCalendarDate> calendarDates = jdbcTemplate.query(SELECT_CALENDAR_DATES,
                (rs, rowNum) -> new GtfsCalendarDate(
                        rs.getString("service_id"),
                        rs.getObject("date", LocalDate.class),
                        rs.getInt("exception_type")));

        return new ServiceCalendar(calendars, calendarDates);
    }
}