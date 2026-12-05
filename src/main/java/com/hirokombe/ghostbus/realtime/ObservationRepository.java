package com.hirokombe.ghostbus.realtime;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

// Saves what one poll saw. Every row of one poll gets the same received_at (= feed_polls.polled_at).
@Repository
public class ObservationRepository {

    private static final String INSERT_VEHICLE = """
            INSERT INTO vehicle_observations (received_at, vehicle_timestamp, vehicle_id, trip_id, route_id,
                                              start_date, start_time_seconds, schedule_relationship,
                                              latitude, longitude, bearing, speed_mps,
                                              current_stop_sequence, stop_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private static final String INSERT_TRIP_UPDATE = """
            INSERT INTO trip_update_observations (received_at, update_timestamp, trip_id, route_id,
                                                  start_date, start_time_seconds, schedule_relationship,
                                                  vehicle_id, next_stop_sequence)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private final JdbcTemplate jdbcTemplate;

    public ObservationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insertVehicles(Instant receivedAt, List<VehicleObservation> vehicles) {
        List<Object[]> rows = new ArrayList<>();
        for (VehicleObservation vehicle : vehicles) {
            rows.add(new Object[] {
                    utc(receivedAt),
                    utc(vehicle.vehicleTimestamp()),
                    vehicle.vehicleId(),
                    vehicle.tripId(),
                    vehicle.routeId(),
                    vehicle.startDate(),
                    vehicle.startTimeSeconds(),
                    vehicle.scheduleRelationship(),
                    vehicle.latitude(),
                    vehicle.longitude(),
                    vehicle.bearing(),
                    vehicle.speedMps(),
                    vehicle.currentStopSequence(),
                    vehicle.stopId()
            });
        }
        jdbcTemplate.batchUpdate(INSERT_VEHICLE, rows);
    }

    public void insertTripUpdates(Instant receivedAt, List<TripUpdateObservation> tripUpdates) {
        List<Object[]> rows = new ArrayList<>();
        for (TripUpdateObservation tripUpdate : tripUpdates) {
            rows.add(new Object[] {
                    utc(receivedAt),
                    utc(tripUpdate.updateTimestamp()),
                    tripUpdate.tripId(),
                    tripUpdate.routeId(),
                    tripUpdate.startDate(),
                    tripUpdate.startTimeSeconds(),
                    tripUpdate.scheduleRelationship(),
                    tripUpdate.vehicleId(),
                    tripUpdate.nextStopSequence()
            });
        }
        jdbcTemplate.batchUpdate(INSERT_TRIP_UPDATE, rows);
    }

    // The driver can't send an Instant; OffsetDateTime at UTC goes into TIMESTAMPTZ (null stays null)
    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}