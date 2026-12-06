package com.hirokombe.ghostbus.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;

@RestController
@RequestMapping("/api/stats")
public class StatsController {

    private final StatsRepository stats;
    private final Clock clock;
    private final ZoneId zone;

    public StatsController(StatsRepository stats, Clock clock,
                           @Value("${ghostbus.time-zone}") ZoneId zone) {
        this.stats = stats;
        this.clock = clock;
        this.zone = zone;
    }

    // e.g. /api/stats?date=2026-12-05; without a date, today in Ottawa
    @GetMapping
    public StatsResponse forDay(
            @RequestParam(name = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        LocalDate day = date != null ? date : LocalDate.now(clock.withZone(zone));
        return StatsResponse.from(day, stats.countByRouteAndStatus(day));
    }
}