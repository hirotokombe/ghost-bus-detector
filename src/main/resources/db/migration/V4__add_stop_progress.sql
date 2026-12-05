-- Vehicle positions never send current_stop_sequence, so progress comes from the trip-updates feed:
-- the stop_sequence of a trip's first stop prediction (the stop the bus is at or heading to).
ALTER TABLE trip_update_observations
    ADD COLUMN next_stop_sequence INTEGER;

-- Highest next stop the feed reported for this trip; compared with last_stop_sequence by the rules.
ALTER TABLE trip_statuses
    ADD COLUMN last_seen_stop_sequence INTEGER;