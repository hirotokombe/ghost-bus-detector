package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.engine.TripStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;

// Trip counts for the API, read from trip_statuses
@Repository
public class StatsRepository {

    // route_short_name can be empty in GTFS, so fall back to route_id
    private static final String COUNT_BY_ROUTE_AND_STATUS = """
            SELECT COALESCE(route_short_name, route_id) AS route, status, COUNT(*) AS trips
            FROM trip_statuses
            WHERE service_date = ?
            GROUP BY COALESCE(route_short_name, route_id), status
            ORDER BY route, status
            """;

    private final JdbcTemplate jdbcTemplate;

    public StatsRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // One row per route and status that has at least one trip on this service date
    public List<StatusCount> countByRouteAndStatus(LocalDate date) {
        return jdbcTemplate.query(COUNT_BY_ROUTE_AND_STATUS, (rs, rowNum) -> new StatusCount(
                rs.getString("route"),
                TripStatus.valueOf(rs.getString("status")),
                rs.getInt("trips")
        ), date);
    }
}