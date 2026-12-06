package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.engine.TripStatus;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

// The JSON of GET /api/stats: trips per status for the whole day and for each route
public record StatsResponse(
        LocalDate date,
        Map<TripStatus, Integer> totals,     // every status, 0 if none
        List<RouteStats> routes) {           // most ghosts first, then route number order

    public record RouteStats(
            String route,
            int trips,                       // all statuses together
            Map<TripStatus, Integer> counts) {
    }

    // Short route names first, so "6" comes before "25" and "25" before "110"
    private static final Comparator<String> ROUTE_NUMBER_ORDER =
            Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder());

    // Turns rows like (25, GHOST, 2) into one entry per route with all eight counts
    static StatsResponse from(LocalDate date, List<StatusCount> rows) {
        Map<String, Map<TripStatus, Integer>> byRoute = new TreeMap<>(ROUTE_NUMBER_ORDER);
        Map<TripStatus, Integer> totals = zeroes();
        for (StatusCount row : rows) {
            Map<TripStatus, Integer> routeCounts = byRoute.computeIfAbsent(row.route(), route -> zeroes());
            routeCounts.merge(row.status(), row.trips(), Integer::sum);
            totals.merge(row.status(), row.trips(), Integer::sum);
        }

        List<RouteStats> routes = new ArrayList<>();
        for (Map.Entry<String, Map<TripStatus, Integer>> route : byRoute.entrySet()) {
            int trips = route.getValue().values().stream().mapToInt(Integer::intValue).sum();
            routes.add(new RouteStats(route.getKey(), trips, route.getValue()));
        }
        // Most ghosts first; the sort keeps route number order among equal counts
        routes.sort(Comparator.comparingInt((RouteStats r) -> r.counts().get(TripStatus.GHOST)).reversed());
        return new StatsResponse(date, totals, routes);
    }

    // Every status at 0, in the enum's order
    private static Map<TripStatus, Integer> zeroes() {
        Map<TripStatus, Integer> counts = new EnumMap<>(TripStatus.class);
        for (TripStatus status : TripStatus.values()) {
            counts.put(status, 0);
        }
        return counts;
    }
}