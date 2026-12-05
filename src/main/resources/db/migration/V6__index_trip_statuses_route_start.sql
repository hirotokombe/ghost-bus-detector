-- Matching added trips to planned ones: same service day, route and scheduled start
CREATE INDEX idx_trip_statuses_route_start
    ON trip_statuses (service_date, route_id, scheduled_start);