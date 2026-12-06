package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.engine.TripStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

// The newest position of every bus, for the API
@Repository
public class LiveVehicleRepository {

    // Every bus in the newest saved vehicle feed (the received_at index makes MAX quick);
    // LEFT JOIN because added trips have no trip_statuses row
    private static final String FIND_NEWEST = """
            SELECT v.vehicle_id, v.trip_id, COALESCE(ts.route_short_name, v.route_id) AS route,
                   ts.trip_headsign, ts.status, v.latitude, v.longitude, v.bearing, v.speed_mps,
                   v.vehicle_timestamp, v.received_at
            FROM vehicle_observations v
            LEFT JOIN trip_statuses ts ON ts.service_date = v.start_date AND ts.trip_id = v.trip_id
            WHERE v.received_at = (SELECT MAX(received_at) FROM vehicle_observations)
              AND v.latitude IS NOT NULL AND v.longitude IS NOT NULL
            ORDER BY v.vehicle_id
            """;

    private final JdbcTemplate jdbcTemplate;

    public LiveVehicleRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<LiveVehicle> findNewest() {
        return jdbcTemplate.query(FIND_NEWEST, this::toLiveVehicle);
    }

    private LiveVehicle toLiveVehicle(ResultSet rs, int rowNum) throws SQLException {
        String status = rs.getString("status");
        return new LiveVehicle(
                rs.getString("vehicle_id"),
                rs.getString("trip_id"),
                rs.getString("route"),
                rs.getString("trip_headsign"),
                status == null ? null : TripStatus.valueOf(status),   // null = added trip
                rs.getDouble("latitude"),
                rs.getDouble("longitude"),
                rs.getObject("bearing", Float.class),
                rs.getObject("speed_mps", Float.class),
                instant(rs, "vehicle_timestamp"),
                instant(rs, "received_at"));
    }

    // TIMESTAMPTZ column -> Instant; NULL stays null
    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}