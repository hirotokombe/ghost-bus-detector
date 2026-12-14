package com.hirokombe.ghostbus.tracking;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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

    // A bus on an added trip (no planned trip ID) counts as a sighting of the planned trip with the same route,
    // service day and start time: only if exactly one such trip is free (no other bus is running it)
    private static final String MERGE_ADDED_TRIP_SIGHTINGS = """
            UPDATE trip_statuses ts
            SET first_seen_at   = LEAST(ts.first_seen_at, s.first_seen),
                last_seen_at    = s.last_seen,
                last_vehicle_id = s.last_vehicle,
                updated_at      = now()
            FROM (SELECT v.start_date,
                         v.route_id,
                         ((v.start_date + TIME '12:00') AT TIME ZONE ?) - INTERVAL '12 hours'
                             + v.start_time_seconds * INTERVAL '1 second' AS scheduled_start,
                         MIN(COALESCE(v.vehicle_timestamp, v.received_at)) AS first_seen,
                         MAX(COALESCE(v.vehicle_timestamp, v.received_at)) AS last_seen,
                         (ARRAY_AGG(v.vehicle_id ORDER BY COALESCE(v.vehicle_timestamp, v.received_at) DESC))[1]
                             AS last_vehicle
                  FROM vehicle_observations v
                  WHERE v.received_at >= ?
                    AND v.schedule_relationship IN ('NEW', 'ADDED')
                    AND v.route_id IS NOT NULL
                    AND v.start_date IS NOT NULL
                    AND v.start_time_seconds IS NOT NULL
                  GROUP BY v.start_date, v.route_id, v.start_time_seconds) s
            WHERE ts.service_date = s.start_date
              AND ts.route_id = s.route_id
              AND ts.scheduled_start = s.scheduled_start
              AND (ts.first_seen_at IS NULL OR ts.last_vehicle_id = s.last_vehicle)
              AND (ts.last_seen_at IS NULL OR s.last_seen > ts.last_seen_at)
              AND (SELECT COUNT(*)
                   FROM trip_statuses same
                   WHERE same.service_date = ts.service_date
                     AND same.route_id = ts.route_id
                     AND same.scheduled_start = ts.scheduled_start
                     AND (same.first_seen_at IS NULL OR same.last_vehicle_id = s.last_vehicle)) = 1
            """;

    // A trip never seen under its own ID counts as seen when the bus OC Transpo named for it (between its start and
    // end + after_end) came within radius_km of its last stop from its halfway point on, having been at least
    // min_km_away before. The bus kept reporting its previous trip's ID. One bus per trip: the first to arrive.
    // Cancelled trips are skipped, and so is a position whose reported trip also ends within radius_km of this
    // last stop: that bus is finishing the other trip, not this one (route 12, Dec 12, DEPLOYMENT.md section 5).
    // Unless the bus, still reporting that trip, had already been at its end and then min_km_away from it: the
    // other trip was over, and this is a later trip back to the same stop (route 56 shuttle, Dec 13).
    // Only trips past their halfway point are checked, and the raw tables are read only from the earliest such
    // trip's start to now, so the received_at indexes are used instead of reading whole tables.
    private static final String MERGE_ARRIVAL_SIGHTINGS = """
            WITH params AS (
                SELECT CAST(? AS DATE)             AS from_date,
                       CAST(? AS TIMESTAMPTZ)      AS since,
                       CAST(? AS TIMESTAMPTZ)      AS now_at,
                       ? * INTERVAL '1 second'     AS after_end,
                       CAST(? AS DOUBLE PRECISION) AS radius_km,
                       CAST(? AS DOUBLE PRECISION) AS min_km_away
            ),
            due AS (
                SELECT ts.service_date, ts.trip_id, ts.scheduled_start, ts.scheduled_end,
                       ts.scheduled_start + (ts.scheduled_end - ts.scheduled_start) / 2 AS halfway,
                       ts.scheduled_end + p.after_end AS window_end,
                       ts.last_stop_lat, ts.last_stop_lon
                FROM trip_statuses ts
                CROSS JOIN params p
                WHERE ts.service_date >= p.from_date
                  AND ts.first_seen_at IS NULL
                  AND ts.status <> 'CANCELLED'
                  AND ts.last_stop_lat IS NOT NULL
                  AND ts.last_stop_lon IS NOT NULL
                  AND ts.scheduled_end + p.after_end >= p.since
                  AND ts.scheduled_start + (ts.scheduled_end - ts.scheduled_start) / 2 <= p.now_at
            ),
            candidates AS (
                SELECT DISTINCT d.service_date, d.trip_id, d.scheduled_start, d.halfway, d.window_end,
                                d.last_stop_lat, d.last_stop_lon, u.vehicle_id
                FROM due d
                JOIN trip_update_observations u
                  ON u.start_date = d.service_date
                 AND u.trip_id = d.trip_id
                 AND u.vehicle_id IS NOT NULL
                 AND u.received_at BETWEEN d.scheduled_start AND d.window_end
                WHERE u.received_at BETWEEN (SELECT MIN(scheduled_start) FROM due) AND (SELECT now_at FROM params)
            ),
            positions AS (
                SELECT c.service_date, c.trip_id, c.vehicle_id,
                       COALESCE(v.vehicle_timestamp, v.received_at) AS seen_at,
                       v.trip_id AS reported_trip_id, v.start_date AS reported_start_date,
                       SQRT(POWER((v.latitude - c.last_stop_lat) * 111.2, 2)
                          + POWER((v.longitude - c.last_stop_lon) * 111.2 * COS(RADIANS(c.last_stop_lat)), 2)) AS km
                FROM candidates c
                JOIN vehicle_observations v
                  ON v.vehicle_id = c.vehicle_id
                 AND v.received_at BETWEEN c.scheduled_start AND c.window_end
                 AND v.latitude IS NOT NULL
                 AND v.longitude IS NOT NULL
                WHERE v.received_at BETWEEN (SELECT MIN(scheduled_start) FROM candidates) AND (SELECT now_at FROM params)
            ),
            arrivals AS (
                SELECT c.service_date, c.trip_id, c.vehicle_id, MIN(pos.seen_at) AS arrived_at
                FROM candidates c
                CROSS JOIN params p
                JOIN positions pos
                  ON pos.service_date = c.service_date AND pos.trip_id = c.trip_id AND pos.vehicle_id = c.vehicle_id
                WHERE pos.km <= p.radius_km
                  AND pos.seen_at >= c.halfway
                  AND NOT EXISTS (
                      SELECT 1
                      FROM trip_statuses other
                      WHERE other.service_date = pos.reported_start_date
                        AND other.trip_id = pos.reported_trip_id
                        AND SQRT(POWER((other.last_stop_lat - c.last_stop_lat) * 111.2, 2)
                               + POWER((other.last_stop_lon - c.last_stop_lon) * 111.2
                                       * COS(RADIANS(c.last_stop_lat)), 2)) <= p.radius_km
                        AND NOT EXISTS (
                            SELECT 1
                            FROM vehicle_observations earlier
                            JOIN vehicle_observations away
                              ON away.vehicle_id = earlier.vehicle_id
                             AND away.received_at BETWEEN earlier.received_at AND pos.seen_at
                            WHERE earlier.vehicle_id = pos.vehicle_id
                              AND earlier.trip_id = pos.reported_trip_id
                              AND earlier.received_at BETWEEN other.scheduled_start AND pos.seen_at
                              AND SQRT(POWER((earlier.latitude - other.last_stop_lat) * 111.2, 2)
                                     + POWER((earlier.longitude - other.last_stop_lon) * 111.2
                                             * COS(RADIANS(other.last_stop_lat)), 2)) <= p.radius_km
                              AND SQRT(POWER((away.latitude - other.last_stop_lat) * 111.2, 2)
                                     + POWER((away.longitude - other.last_stop_lon) * 111.2
                                             * COS(RADIANS(other.last_stop_lat)), 2)) >= p.min_km_away))
                GROUP BY c.service_date, c.trip_id, c.vehicle_id
            ),
            came_from AS (
                SELECT a.service_date, a.trip_id, a.vehicle_id, a.arrived_at
                FROM arrivals a
                CROSS JOIN params p
                JOIN positions pos
                  ON pos.service_date = a.service_date AND pos.trip_id = a.trip_id AND pos.vehicle_id = a.vehicle_id
                 AND pos.seen_at < a.arrived_at
                GROUP BY a.service_date, a.trip_id, a.vehicle_id, a.arrived_at, p.min_km_away
                HAVING MAX(pos.km) >= p.min_km_away
            ),
            first_arrival AS (
                SELECT DISTINCT ON (service_date, trip_id) service_date, trip_id, vehicle_id, arrived_at
                FROM came_from
                ORDER BY service_date, trip_id, arrived_at
            )
            UPDATE trip_statuses ts
            SET first_seen_at           = f.arrived_at,
                last_seen_at            = f.arrived_at,
                last_vehicle_id         = f.vehicle_id,
                last_seen_stop_sequence = ts.last_stop_sequence,
                updated_at              = now()
            FROM first_arrival f
            WHERE ts.service_date = f.service_date
              AND ts.trip_id = f.trip_id
              AND ts.first_seen_at IS NULL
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

    // Returns how many planned trips got a sighting from an added trip
    public int mergeAddedTripSightings(Instant since, ZoneId zone) {
        return jdbcTemplate.update(MERGE_ADDED_TRIP_SIGHTINGS, zone.getId(), since.atOffset(ZoneOffset.UTC));
    }

    // Returns how many never-seen trips counted as seen because the bus named for them reached their last stop
    public int mergeArrivalSightings(LocalDate fromDate, Instant since, Instant now, ArrivalLimits limits) {
        return jdbcTemplate.update(MERGE_ARRIVAL_SIGHTINGS,
                fromDate,
                since.atOffset(ZoneOffset.UTC),
                now.atOffset(ZoneOffset.UTC),
                limits.afterEnd().toSeconds(),
                limits.radiusKm(),
                limits.minKmAway());
    }
}