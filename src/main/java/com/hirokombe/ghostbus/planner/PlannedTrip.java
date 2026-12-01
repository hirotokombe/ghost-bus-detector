package com.hirokombe.ghostbus.planner;

public record PlannedTrip(String tripId,
                          String routeId,
                          String routeShortName,
                          String tripHeadsign,
                          Integer directionId,
                          int firstDepartureSeconds,
                          int lastArrivalSeconds,
                          int lastStopSequence) {
}