package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.api.TripListResponse.Trip;
import com.hirokombe.ghostbus.engine.TripStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

// Trips for the API, read from trip_statuses
@Repository
public class TripSearchRepository {

    // A filter left out (null) matches every row; CAST tells PostgreSQL the type of a parameter that may be NULL
    private static final String FIND = """
            SELECT trip_id, route_short_name, trip_headsign, scheduled_start, scheduled_end,
                   status, status_changed_at, first_seen_at, last_seen_at, last_vehicle_id,
                   last_seen_stop_sequence, last_stop_sequence
            FROM trip_statuses
            WHERE service_date = :date
              AND (CAST(:route AS TEXT) IS NULL OR route_short_name = :route)
              AND (CAST(:status AS TEXT) IS NULL OR status = :status)
            ORDER BY scheduled_start, trip_id
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public TripSearchRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // One service day's trips, optionally only one route and/or one status, in start order
    public List<Trip> find(LocalDate date, String route, TripStatus status) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("date", date)
                .addValue("route", route)
                .addValue("status", status == null ? null : status.name());
        return jdbc.query(FIND, params, this::toTrip);
    }

    private Trip toTrip(ResultSet rs, int rowNum) throws SQLException {
        return new Trip(
                rs.getString("trip_id"),
                rs.getString("route_short_name"),
                rs.getString("trip_headsign"),
                instant(rs, "scheduled_start"),
                instant(rs, "scheduled_end"),
                TripStatus.valueOf(rs.getString("status")),
                instant(rs, "status_changed_at"),
                instant(rs, "first_seen_at"),
                instant(rs, "last_seen_at"),
                rs.getString("last_vehicle_id"),
                rs.getObject("last_seen_stop_sequence", Integer.class),
                rs.getObject("last_stop_sequence", Integer.class));
    }

    // TIMESTAMPTZ column -> Instant; NULL stays null
    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}