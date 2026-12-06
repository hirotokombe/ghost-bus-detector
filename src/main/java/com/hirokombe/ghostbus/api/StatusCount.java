package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.engine.TripStatus;

// One row of "trips per route and status", e.g. route 25, GHOST, 2
public record StatusCount(String route,
                          TripStatus status,
                          int trips) {
}