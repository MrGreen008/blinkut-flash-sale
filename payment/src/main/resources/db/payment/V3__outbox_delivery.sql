ALTER TABLE outbox ADD COLUMN schema_version integer NOT NULL DEFAULT 1 CHECK (schema_version > 0);
ALTER TABLE outbox ADD COLUMN correlation_id uuid NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE outbox ADD COLUMN attempts integer NOT NULL DEFAULT 0;
ALTER TABLE outbox ADD COLUMN next_attempt timestamptz NOT NULL DEFAULT now();
ALTER TABLE outbox ADD COLUMN last_error text;
CREATE INDEX outbox_pending_versions ON outbox (aggregate_key, version) WHERE published_at IS NULL;
