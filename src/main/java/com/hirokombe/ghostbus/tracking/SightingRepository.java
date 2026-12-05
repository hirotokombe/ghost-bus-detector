package com.hirokombe.ghostbus.tracking;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.ZoneOffset;

// Copies what the live feeds showed into trip_statuses. Safe to repeat: rows already copied change nothing.
@Repository
public class SightingRepository {

    // Per trip: first and last time a bus reported it, and the bus of the newest report.
    // Only trips with a newer sighting than the one already saved are changed.
    private static final String MERGE_VEHICLE_SIGHTINGS = """
            UPDATE trip_statuses ts
            SET first_seen_at   = LEAST(ts.first_seen_at, s.first_seen),
                last_seen_at    = s.last_seen,
                last_vehicle_id = s.last_vehicle,
                updated_at      = now()
            FROM (SELECT start_date,
                         trip_id,
                         MIN(COALESCE(vehicle_timestamp, received_at)) AS first_seen,
                         MAX(COALESCE(vehicle_timestamp, received_at)) AS last_seen,
                         (ARRAY_AGG(vehicle_id ORDER BY COALESCE(vehicle_timestamp, received_at) DESC))[1]
                             AS last_vehicle
                  FROM vehicle_observations
                  WHERE received_at >= ?
                    AND trip_id IS NOT NULL
                    AND start_date IS NOT NULL
                  GROUP BY start_date, trip_id) s
            WHERE ts.service_date = s.start_date
              AND ts.trip_id = s.trip_id
              AND (ts.last_seen_at IS NULL OR s.last_seen > ts.last_seen_at)
            """;

    // Per trip: the highest next stop reported while a bus was assigned. Never goes backwards.
    private static final String MERGE_NEXT_STOPS = """
            UPDATE trip_statuses ts
            SET last_seen_stop_sequence = u.next_stop,
                updated_at              = now()
            FROM (SELECT start_date, trip_id, MAX(next_stop_sequence) AS next_stop
                  FROM trip_update_observations
                  WHERE received_at >= ?
                    AND vehicle_id IS NOT NULL
                    AND next_stop_sequence IS NOT NULL
                  GROUP BY start_date, trip_id) u
            WHERE ts.service_date = u.start_date
              AND ts.trip_id = u.trip_id
              AND (ts.last_seen_stop_sequence IS NULL OR u.next_stop > ts.last_seen_stop_sequence)
            """;

    private final JdbcTemplate jdbcTemplate;

    public SightingRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // Returns how many trips got a newer sighting
    public int mergeVehicleSightings(Instant since) {
        return jdbcTemplate.update(MERGE_VEHICLE_SIGHTINGS, since.atOffset(ZoneOffset.UTC));
    }

    // Returns how many trips got further along their route
    public int mergeNextStops(Instant since) {
        return jdbcTemplate.update(MERGE_NEXT_STOPS, since.atOffset(ZoneOffset.UTC));
    }
}