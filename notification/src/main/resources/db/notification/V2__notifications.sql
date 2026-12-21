CREATE TABLE notifications (
    order_id uuid PRIMARY KEY,
    event_id uuid NOT NULL UNIQUE REFERENCES processed_events(event_id),
    correlation_id uuid NOT NULL,
    status text NOT NULL CHECK(status IN ('CONFIRMED','FAILED')),
    delivered_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
