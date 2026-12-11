-- Where the trip's last stop is, copied at planning like last_stop_sequence,
-- so arrival checks need no schedule tables. NULL on rows planned before this migration.
ALTER TABLE trip_statuses
    ADD COLUMN last_stop_lat DOUBLE PRECISION,
    ADD COLUMN last_stop_lon DOUBLE PRECISION;