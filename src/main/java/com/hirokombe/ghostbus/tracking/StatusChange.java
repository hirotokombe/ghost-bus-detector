package com.hirokombe.ghostbus.tracking;

import com.hirokombe.ghostbus.engine.TripStatus;

import java.time.LocalDate;

// A trip whose status the rules just changed
public record StatusChange(LocalDate serviceDate,
                           String tripId,
                           TripStatus status) {
}