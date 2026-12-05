package com.hirokombe.ghostbus.tracking;

import com.hirokombe.ghostbus.engine.TripFacts;

import java.time.LocalDate;

// A trip_statuses row the runner still has to decide: its key plus what the rules need
public record UnfinishedTrip(LocalDate serviceDate,
                             String tripId,
                             TripFacts facts) {
}