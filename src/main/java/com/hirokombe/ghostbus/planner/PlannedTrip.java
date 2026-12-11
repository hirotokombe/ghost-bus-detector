package com.hirokombe.ghostbus.planner;

public record PlannedTrip(String tripId,
                          String routeId,
                          String routeShortName,
                          String tripHeadsign,
                          Integer directionId,
                          int firstDepartureSeconds,
                          int lastArrivalSeconds,
                          int lastStopSequence,
                          Double lastStopLat,    // null if the stop has no location
                          Double lastStopLon) {
}