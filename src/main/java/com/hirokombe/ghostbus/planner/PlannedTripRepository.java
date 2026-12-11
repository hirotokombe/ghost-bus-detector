package com.hirokombe.ghostbus.planner;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Set;

@Repository
public class PlannedTripRepository {

    private static final String FIND_BY_SERVICE_IDS = """
            WITH planned AS (
                SELECT t.trip_id,
                       t.route_id,
                       r.route_short_name,
                       t.trip_headsign,
                       t.direction_id,
                       MIN(st.departure_time_seconds) AS first_departure,
                       MAX(st.arrival_time_seconds)   AS last_arrival,
                       MAX(st.stop_sequence)          AS last_stop_sequence
                FROM trips t
                JOIN routes r      ON r.route_id = t.route_id
                JOIN stop_times st ON st.trip_id = t.trip_id
                WHERE t.service_id IN (:serviceIds)
                  AND r.route_type = 3
                GROUP BY t.trip_id, t.route_id, r.route_short_name, t.trip_headsign, t.direction_id
            )
            SELECT p.trip_id,
                   p.route_id,
                   p.route_short_name,
                   p.trip_headsign,
                   p.direction_id,
                   p.first_departure,
                   p.last_arrival,
                   p.last_stop_sequence,
                   last_stop.stop_lat AS last_stop_lat,
                   last_stop.stop_lon AS last_stop_lon
            FROM planned p
            JOIN stop_times last_st ON last_st.trip_id = p.trip_id
                                   AND last_st.stop_sequence = p.last_stop_sequence
            JOIN stops last_stop    ON last_stop.stop_id = last_st.stop_id
            ORDER BY p.first_departure, p.trip_id
            """;

    private final NamedParameterJdbcTemplate namedJdbc;

    public PlannedTripRepository(NamedParameterJdbcTemplate namedJdbc) {
        this.namedJdbc = namedJdbc;
    }

    public List<PlannedTrip> findByServiceIds(Set<String> serviceIds) {
        if (serviceIds.isEmpty()) {
            return List.of();
        }

        return namedJdbc.query(
                FIND_BY_SERVICE_IDS,
                Map.of("serviceIds", serviceIds),
                (rs, rowNum) -> new PlannedTrip(
                        rs.getString("trip_id"),
                        rs.getString("route_id"),
                        rs.getString("route_short_name"),
                        rs.getString("trip_headsign"),
                        rs.getObject("direction_id", Integer.class),
                        rs.getInt("first_departure"),
                        rs.getInt("last_arrival"),
                        rs.getInt("last_stop_sequence"),
                        rs.getObject("last_stop_lat", Double.class),
                        rs.getObject("last_stop_lon", Double.class)));
    }
}
