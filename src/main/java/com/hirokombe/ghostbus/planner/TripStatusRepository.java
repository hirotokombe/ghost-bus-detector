package com.hirokombe.ghostbus.planner;

import com.hirokombe.ghostbus.gtfs.calendar.ServiceDay;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

@Repository
public class TripStatusRepository {

    // status, created_at and the other timestamps use the table's defaults (SCHEDULED, now())
    private static final String INSERT_SCHEDULED = """
            INSERT INTO trip_statuses (service_date, trip_id, feed_version_id, route_id, route_short_name,
                                       trip_headsign, direction_id, scheduled_start, scheduled_end,
                                       last_stop_sequence, last_stop_lat, last_stop_lon)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (service_date, trip_id) DO NOTHING
            """;

    private static final String HAS_ROWS_FROM_OTHER_VERSIONS = """
        SELECT EXISTS (
            SELECT 1 FROM trip_statuses
            WHERE service_date = ? AND feed_version_id <> ?
        )
        """;

    // Rows from an older schedule that start at or after the switch-over and the feed never reported
    private static final String REMOVE_UNSEEN_FROM_OTHER_VERSIONS = """
        DELETE FROM trip_statuses
        WHERE service_date = ?
          AND feed_version_id <> ?
          AND scheduled_start >= ?
          AND status IN ('SCHEDULED', 'DUE', 'MISSING', 'GHOST')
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
                    trip.lastStopSequence(),
                    trip.lastStopLat(),
                    trip.lastStopLon()
            });
        }
        jdbcTemplate.batchUpdate(INSERT_SCHEDULED, rows);
    }

    // True if this day has rows planned from a schedule other than the active one
    public boolean hasRowsFromOtherVersions(LocalDate date, long activeVersionId) {
        return jdbcTemplate.queryForObject(HAS_ROWS_FROM_OTHER_VERSIONS, Boolean.class, date, activeVersionId);
    }

    // Removes older-schedule rows that start at or after the switch-over and were never seen; returns how many
    public int removeUnseenFromOtherVersions(LocalDate date, long activeVersionId, Instant switchOver) {
        return jdbcTemplate.update(REMOVE_UNSEEN_FROM_OTHER_VERSIONS,
                date, activeVersionId, switchOver.atOffset(ZoneOffset.UTC));
    }
}