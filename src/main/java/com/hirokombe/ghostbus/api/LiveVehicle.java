package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.engine.TripStatus;

import java.time.Instant;

// One bus from the newest vehicle feed, with its trip's status
public record LiveVehicle(
        String vehicleId,
        String tripId,
        String route,            // route_short_name, or the feed's route_id for added trips
        String headsign,         // null for added trips
        TripStatus status,       // null for added trips (not in trip_statuses)
        double latitude,
        double longitude,
        Float bearing,           // degrees, 0 = north; null if not sent
        Float speedMps,
        Instant reportedAt,      // the bus's own timestamp; null if not sent
        Instant receivedAt) {    // when the app saved this feed
}