package com.hirokombe.ghostbus.planner;

import com.hirokombe.ghostbus.gtfs.calendar.ServiceCalendarRepository;
import com.hirokombe.ghostbus.gtfs.calendar.ServiceDay;
import com.hirokombe.ghostbus.gtfs.importer.ActiveFeedVersion;
import com.hirokombe.ghostbus.gtfs.importer.FeedVersionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Service
public class DailyPlanner {

    private static final Logger log = LoggerFactory.getLogger(DailyPlanner.class);

    private final ServiceCalendarRepository calendars;
    private final PlannedTripRepository plannedTrips;
    private final TripStatusRepository tripStatuses;
    private final FeedVersionRepository feedVersions;
    private final ZoneId zone;

    public DailyPlanner(ServiceCalendarRepository calendars,
                        PlannedTripRepository plannedTrips,
                        TripStatusRepository tripStatuses,
                        FeedVersionRepository feedVersions,
                        @Value("${ghostbus.time-zone}") String timeZone) {
        this.calendars = calendars;
        this.plannedTrips = plannedTrips;
        this.tripStatuses = tripStatuses;
        this.feedVersions = feedVersions;
        this.zone = ZoneId.of(timeZone);
    }

    // Saves a SCHEDULED trip_statuses row for every trip planned on this service date; returns the trip count.
    // If the day was planned from an older schedule, only trips from the switch-over on are replaced.
    @Transactional
    public int planDay(LocalDate date) {
        long start = System.nanoTime();
        Optional<ActiveFeedVersion> active = feedVersions.findActive();
        if (active.isEmpty()) {
            log.warn("No schedule loaded; nothing to plan for {}", date);
            return 0;
        }
        long activeId = active.get().id();
        Instant switchOver = active.get().activatedAt();
        ServiceDay day = new ServiceDay(date, zone);

        Set<String> services = calendars.load().activeServiceIds(date);
        List<PlannedTrip> trips = plannedTrips.findByServiceIds(services);

        if (tripStatuses.hasRowsFromOtherVersions(date, activeId)) {
            if (trips.isEmpty()) {
                log.warn("The active schedule has no trips on {}; keeping the earlier plan", date);
                return 0;
            }
            trips = trips.stream()
                    .filter(trip -> !day.at(trip.firstDepartureSeconds()).isBefore(switchOver))
                    .toList();
            int removed = tripStatuses.removeUnseenFromOtherVersions(date, activeId, switchOver);
            if (removed > 0) {
                log.info("Schedule changed at {}: removed {} unseen trips for {}", switchOver, removed, date);
            }
        }

        tripStatuses.insertScheduled(day, activeId, trips);

        log.info("Planned {} trips on {} services for {} in {} ms",
                trips.size(), services.size(), date, (System.nanoTime() - start) / 1_000_000);
        return trips.size();
    }
}