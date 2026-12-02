package com.hirokombe.ghostbus.planner;

import com.hirokombe.ghostbus.gtfs.calendar.ServiceDay;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

@Repository
public class TripStatusRepository {

    // status, created_at and the other timestamps use the table's defaults (SCHEDULED, now())
    private static final String INSERT_SCHEDULED = """
            INSERT INTO trip_statuses (service_date, trip_id, feed_version_id, route_id, route_short_name,
                                       trip_headsign, direction_id, scheduled_start, scheduled_end,
                                       last_stop_sequence)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (service_date, trip_id) DO NOTHING
            """;

    private final JdbcTemplate jdbcTemplate;

    public TripStatusRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // Saves one SCHEDULED row per trip; trips already saved for that day are left as they are
    public void insertScheduled(ServiceDay day, long feedVersionId, List<PlannedTrip> trips) {
        List<Object[]> rows = new ArrayList<>();
        for (PlannedTrip trip : trips) {
            rows.add(new Object[] {
                    day.date(),
                    trip.tripId(),
                    feedVersionId,
                    trip.routeId(),
                    trip.routeShortName(),
                    trip.tripHeadsign(),
                    trip.directionId(),
                    day.at(trip.firstDepartureSeconds()).atOffset(ZoneOffset.UTC),
                    day.at(trip.lastArrivalSeconds()).atOffset(ZoneOffset.UTC),
                    trip.lastStopSequence()
            });
        }
        jdbcTemplate.batchUpdate(INSERT_SCHEDULED, rows);
    }
}