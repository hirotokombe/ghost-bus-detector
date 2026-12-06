package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.engine.TripStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

// The JSON of GET /api/trips: the filters used, how many trips matched, and the trips
public record TripListResponse(
        LocalDate date,            // service date (trips after midnight belong to the day before)
        String route,              // null = every route
        TripStatus status,         // null = every status
        int count,
        List<Trip> trips) {

    // One planned trip and what the app has seen of it
    public record Trip(
            String tripId,
            String route,              // route_short_name, the number on the bus
            String headsign,
            Instant scheduledStart,
            Instant scheduledEnd,
            TripStatus status,
            Instant statusChangedAt,
            Instant firstSeenAt,       // null = never seen
            Instant lastSeenAt,
            String vehicleId,          // last bus that reported this trip
            Integer lastSeenStop,      // highest next stop reported; null = unknown
            Integer lastStop) {        // the trip's final stop sequence
    }
}