package com.hirokombe.ghostbus.gtfs.calendar;

import com.hirokombe.ghostbus.gtfs.model.GtfsCalendar;
import com.hirokombe.ghostbus.gtfs.model.GtfsCalendarDate;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public class ServiceCalendar {
    private static final int ADDED = 1;
    private static final int REMOVED = 2;

    private final List<GtfsCalendar> calendars;
    private final Map<LocalDate, List<GtfsCalendarDate>> calendarDatesByDate;


    public ServiceCalendar(List<GtfsCalendar> calendars, List<GtfsCalendarDate> calendarDates) {
        this.calendars = List.copyOf(calendars);
        this.calendarDatesByDate = calendarDates.stream()
                .collect(Collectors.groupingBy(GtfsCalendarDate::date));
    }

    public Set<String> activeServiceIds(LocalDate date) {
        Set<String> serviceIds = new HashSet<>();
        for (GtfsCalendar calendar : calendars) {
            if (calendar.coversDate(date)) {
                serviceIds.add(calendar.serviceId());
            }
        }

        for (GtfsCalendarDate calendarDate : calendarDatesByDate.getOrDefault(date, List.of())) {
            switch (calendarDate.exceptionType()) {
                case ADDED -> serviceIds.add(calendarDate.serviceId());
                case REMOVED -> serviceIds.remove(calendarDate.serviceId());
                default -> throw new IllegalStateException("Unknown exception_type " + calendarDate.exceptionType()
                        + " for service " + calendarDate.serviceId() + " on " + date);
            }
        }

        return Set.copyOf(serviceIds);
    }
}
