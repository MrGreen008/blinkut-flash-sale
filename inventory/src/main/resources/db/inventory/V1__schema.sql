CREATE TABLE outbox (
    event_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    aggregate_key text NOT NULL,
    version bigint NOT NULL CHECK (version > 0),
    event_type text NOT NULL,
    payload jsonb NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    published_at timestamptz,
    UNIQUE (aggregate_key, version)
);
CREATE INDEX unpublished ON outbox (occurred_at) WHERE published_at IS NULL;
