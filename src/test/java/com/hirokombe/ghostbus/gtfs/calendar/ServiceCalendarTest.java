package com.hirokombe.ghostbus.gtfs.calendar;

import com.hirokombe.ghostbus.gtfs.model.GtfsCalendar;
import com.hirokombe.ghostbus.gtfs.model.GtfsCalendarDate;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static java.time.DayOfWeek.FRIDAY;
import static java.time.DayOfWeek.MONDAY;
import static java.time.DayOfWeek.SATURDAY;
import static java.time.DayOfWeek.SUNDAY;
import static java.time.DayOfWeek.THURSDAY;
import static java.time.DayOfWeek.TUESDAY;
import static java.time.DayOfWeek.WEDNESDAY;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ServiceCalendarTest {
    private static final DayOfWeek[] WEEKDAYS = {MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY};

    private final ServiceCalendar calendar = new ServiceCalendar(
            List.of(
                    weekly("2", nov(27), dec(19), MONDAY),
                    weekly("7", nov(27), dec(19), MONDAY),
                    weekly("16", nov(27), dec(19), MONDAY),
                    weekly("5", nov(27), dec(19), SUNDAY),
                    weekly("6", nov(27), dec(19), SUNDAY),
                    weekly("SEPT26-TCFDMth-Weekday-01", nov(27), dec(17), WEEKDAYS),
                    weekly("SEPT26-TCFDFri-Weekday-02", nov(27), dec(18), WEEKDAYS),
                    weekly("SEPT26-TRILLTP-Weekday-01", nov(27), dec(18), WEEKDAYS),
                    weekly("SEPT26-TCFDSun-Sunday-01", nov(27), dec(13), SUNDAY),
                    weekly("SEPT26-TRILSUN-Sunday-02", nov(27), dec(13), SUNDAY)),
            List.of(
                    removed("5", nov(29)),
                    added("5", dec(6)),
                    added("5", dec(13)),
                    removed("6", dec(6)),
                    removed("6", dec(13)),
                    removed("SEPT26-TCFDSun-Sunday-01", nov(29)),
                    added("SEPT26-CFDSU-Sunday-03", nov(29)),
                    added("2", nov(30)),
                    removed("7", nov(30)),
                    removed("16", nov(30)),
                    removed("SEPT26-TCFDMth-Weekday-01", nov(30)),
                    removed("SEPT26-TCFDFri-Weekday-02", nov(30)),
                    added("SEPT26-CFDMTh-Weekday-03", nov(30)))
    );

    @Test
    void removedServicesDoNotRunAndAddedOnlyServiceDoes() {
        Set<String> result = calendar.activeServiceIds(nov(29));
        assertEquals(Set.of("6", "SEPT26-TRILSUN-Sunday-02", "SEPT26-CFDSU-Sunday-03"), result);
    }

    @Test
    void redundantAddedRowIsHarmless() {
        Set<String> result = calendar.activeServiceIds(nov(30));
        assertEquals(Set.of("2", "SEPT26-TRILLTP-Weekday-01", "SEPT26-CFDMTh-Weekday-03"), result);
    }

    @Test
    void lastDayOfRangeIncluded() {
        Set<String> result = calendar.activeServiceIds(dec(13));
        assertEquals(Set.of("5", "SEPT26-TCFDSun-Sunday-01", "SEPT26-TRILSUN-Sunday-02"), result);
    }

    @Test
    void dateBeforeEveryRangeHasNoServices() {
        Set<String> result = calendar.activeServiceIds(nov(26));
        assertEquals(Set.of(), result);
    }

    @Test
    void dateInsideFeedButAfterEveryRangeHasNoServices() {
        Set<String> result = calendar.activeServiceIds(dec(20));
        assertEquals(Set.of(), result);
    }

    private static LocalDate nov(int day) {
        return LocalDate.of(2026, 11, day);
    }

    private static LocalDate dec(int day) {
        return LocalDate.of(2026, 12, day);
    }

    private static GtfsCalendar weekly(String serviceId, LocalDate start, LocalDate end, DayOfWeek... days) {
        Set<DayOfWeek> on = Set.of(days);
        return new GtfsCalendar(serviceId,
                on.contains(MONDAY), on.contains(TUESDAY), on.contains(WEDNESDAY), on.contains(THURSDAY),
                on.contains(FRIDAY), on.contains(SATURDAY), on.contains(SUNDAY),
                start, end);
    }

    private static GtfsCalendarDate added(String serviceId, LocalDate date) {
        return new GtfsCalendarDate(serviceId, date, 1);
    }

    private static GtfsCalendarDate removed(String serviceId, LocalDate date) {
        return new GtfsCalendarDate(serviceId, date, 2);
    }
}

