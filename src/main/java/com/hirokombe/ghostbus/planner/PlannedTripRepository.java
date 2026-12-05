package com.hirokombe.ghostbus.planner;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Set;

@Repository
public class PlannedTripRepository {

    private static final String FIND_BY_SERVICE_IDS = """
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
              AND r.route_type = 3   -- buses only: the live feeds have no trains, so train trips can't be judged
            GROUP BY t.trip_id, t.route_id, r.route_short_name, t.trip_headsign, t.direction_id
            ORDER BY first_departure, t.trip_id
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
                        rs.getInt("last_stop_sequence")));
    }
}
