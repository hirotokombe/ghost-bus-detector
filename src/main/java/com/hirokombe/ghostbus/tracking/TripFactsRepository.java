package com.hirokombe.ghostbus.tracking;

import com.hirokombe.ghostbus.engine.TripFacts;
import com.hirokombe.ghostbus.engine.TripStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

// Reads the trips the runner still has to decide, with everything the rules need
@Repository
public class TripFactsRepository {

    // Newest trip update per trip in the window decides "cancelled"; no trip update means not cancelled
    private static final String FIND_UNFINISHED = """
            SELECT ts.service_date, ts.trip_id, ts.status, ts.scheduled_start, ts.scheduled_end,
                   ts.last_stop_sequence, ts.first_seen_at, ts.last_seen_at, ts.last_seen_stop_sequence,
                   COALESCE(tu.schedule_relationship = 'CANCELED', FALSE) AS cancelled,
                   (SELECT MIN(other.first_seen_at)
                    FROM trip_statuses other
                    WHERE other.last_vehicle_id = ts.last_vehicle_id
                      AND other.trip_id <> ts.trip_id
                      AND other.last_seen_at > ts.last_seen_at) AS bus_next_seen_at
            FROM trip_statuses ts
            LEFT JOIN (SELECT DISTINCT ON (start_date, trip_id) start_date, trip_id, schedule_relationship
                       FROM trip_update_observations
                       WHERE received_at >= ?
                       ORDER BY start_date, trip_id, received_at DESC) tu
                   ON tu.start_date = ts.service_date AND tu.trip_id = ts.trip_id
            WHERE ts.service_date >= ?
              AND ts.status NOT IN ('CANCELLED', 'COMPLETED')
            ORDER BY ts.scheduled_start, ts.trip_id
            """;

    private static final String SAVE_STATUS = """
            UPDATE trip_statuses
            SET status = ?, status_changed_at = ?, updated_at = now()
            WHERE service_date = ? AND trip_id = ?
            """;

    private final JdbcTemplate jdbcTemplate;

    public TripFactsRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // Trips from fromDate on that aren't CANCELLED or COMPLETED, in start order
    public List<UnfinishedTrip> findUnfinished(LocalDate fromDate, Instant cancelledSince) {
        return jdbcTemplate.query(FIND_UNFINISHED, this::toUnfinishedTrip,
                cancelledSince.atOffset(ZoneOffset.UTC), fromDate);   // same order as the two "?"
    }

    private UnfinishedTrip toUnfinishedTrip(ResultSet rs, int rowNum) throws SQLException {
        TripFacts facts = new TripFacts(
                TripStatus.valueOf(rs.getString("status")),               // "TRACKED" -> TripStatus.TRACKED
                instant(rs, "scheduled_start"),
                instant(rs, "scheduled_end"),
                rs.getObject("last_stop_sequence", Integer.class),         // NULL stays null (getInt would give 0)
                instant(rs, "first_seen_at"),                              // new
                instant(rs, "last_seen_at"),                               // null = never seen
                rs.getObject("last_seen_stop_sequence", Integer.class),    // null = stop unknown
                rs.getBoolean("cancelled"),
                instant(rs, "bus_next_seen_at"));
        return new UnfinishedTrip(rs.getObject("service_date", LocalDate.class), rs.getString("trip_id"), facts);
    }

    // TIMESTAMPTZ column -> Instant; NULL stays null
    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    // One UPDATE per changed trip, sent as one batch; every change gets the run's time
    public void saveStatuses(List<StatusChange> changes, Instant changedAt) {
        List<Object[]> rows = new ArrayList<>();
        for (StatusChange change : changes) {
            rows.add(new Object[] {
                    change.status().name(),
                    changedAt.atOffset(ZoneOffset.UTC),
                    change.serviceDate(),
                    change.tripId()
            });
        }
        jdbcTemplate.batchUpdate(SAVE_STATUS, rows);
    }
}