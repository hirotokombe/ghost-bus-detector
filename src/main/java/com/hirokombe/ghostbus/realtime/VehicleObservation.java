package com.hirokombe.ghostbus.realtime;

import java.time.Instant;
import java.time.LocalDate;

// One vehicle from the vehicle-positions feed; null = the feed didn't send it
public record VehicleObservation(
        Instant vehicleTimestamp,      // when the bus reported this position
        String vehicleId,              // e.g. "2548"
        String tripId,                 // e.g. "4097060"
        String routeId,                // e.g. "48"
        LocalDate startDate,           // service day, from "20261204"
        Integer startTimeSeconds,      // from "12:20:00" -> 44400, like stop_times
        String scheduleRelationship,   // "SCHEDULED", "NEW", ...
        Double latitude,
        Double longitude,
        Float bearing,                 // degrees, 0 = north
        Float speedMps,                // metres per second
        Integer currentStopSequence,   // OC Transpo doesn't send it (Dec 2026)
        String stopId) {
}