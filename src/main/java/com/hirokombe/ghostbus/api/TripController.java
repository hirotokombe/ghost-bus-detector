package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.api.TripListResponse.Trip;
import com.hirokombe.ghostbus.engine.TripStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

@RestController
@RequestMapping("/api/trips")
public class TripController {

    private final TripSearchRepository trips;
    private final Clock clock;
    private final ZoneId zone;

    public TripController(TripSearchRepository trips, Clock clock,
                          @Value("${ghostbus.time-zone}") ZoneId zone) {
        this.trips = trips;
        this.clock = clock;
        this.zone = zone;
    }

    // e.g. /api/trips?date=2026-12-05&route=39&status=GHOST; every parameter is optional
    @GetMapping
    public TripListResponse list(
            @RequestParam(name = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(name = "route", required = false) String route,
            @RequestParam(name = "status", required = false) TripStatus status) {
        LocalDate day = date != null ? date : LocalDate.now(clock.withZone(zone));   // today in Ottawa
        List<Trip> found = trips.find(day, route, status);
        return new TripListResponse(day, route, status, found.size(), found);
    }
}