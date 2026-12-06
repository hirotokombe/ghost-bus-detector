package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.engine.TripStatus;

import java.time.Instant;
import java.util.List;

// The JSON of GET /api/vehicles/live: a GeoJSON FeatureCollection that Leaflet can draw as is
public record LiveVehiclesResponse(
        String type,                 // always "FeatureCollection"
        Instant receivedAt,          // when the newest feed was saved; null if none yet
        List<Feature> features) {

    public record Feature(String type, Point geometry, Properties properties) {
    }

    // GeoJSON order: longitude first, then latitude
    public record Point(String type, List<Double> coordinates) {
    }

    public record Properties(
            String vehicleId,
            String route,
            String tripId,
            String headsign,
            TripStatus status,       // null for added trips
            Float bearing,
            Float speedMps,
            Instant reportedAt) {
    }

    static LiveVehiclesResponse from(List<LiveVehicle> buses) {
        List<Feature> features = buses.stream()
                .map(LiveVehiclesResponse::toFeature)
                .toList();
        Instant receivedAt = buses.isEmpty() ? null : buses.get(0).receivedAt();   // one feed, one time
        return new LiveVehiclesResponse("FeatureCollection", receivedAt, features);
    }

    private static Feature toFeature(LiveVehicle bus) {
        Point point = new Point("Point", List.of(bus.longitude(), bus.latitude()));
        Properties properties = new Properties(bus.vehicleId(), bus.route(), bus.tripId(), bus.headsign(),
                bus.status(), bus.bearing(), bus.speedMps(), bus.reportedAt());
        return new Feature("Feature", point, properties);
    }
}