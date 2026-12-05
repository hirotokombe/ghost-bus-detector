package com.hirokombe.ghostbus.realtime;

import java.time.Instant;
import java.time.LocalDate;

// One trip from the trip-updates feed; null = the feed didn't send it
public record TripUpdateObservation(
        Instant updateTimestamp,       // when OC Transpo last updated this trip
        String tripId,                 // e.g. "5588060"
        String routeId,                // e.g. "785"
        LocalDate startDate,           // service day, from "20261204"
        Integer startTimeSeconds,      // from "08:15:00" -> 29700
        String scheduleRelationship,   // "SCHEDULED", "CANCELED", "NEW", ...
        String vehicleId,              // null when no bus is assigned (e.g. cancelled trips)
        Integer nextStopSequence) {    // first stop prediction, e.g. 33; null if none
}