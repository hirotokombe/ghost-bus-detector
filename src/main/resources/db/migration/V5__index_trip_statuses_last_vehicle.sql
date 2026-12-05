-- Every 30 s the runner asks, for each unfinished trip, "was its bus seen on another trip later?"
CREATE INDEX idx_trip_statuses_last_vehicle
    ON trip_statuses (last_vehicle_id)
    WHERE last_vehicle_id IS NOT NULL;