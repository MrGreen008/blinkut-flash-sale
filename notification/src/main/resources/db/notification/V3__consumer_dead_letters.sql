CREATE TABLE consumer_dead_letters (
    consumer_group text NOT NULL,
    source_topic text NOT NULL,
    source_partition integer NOT NULL,
    source_offset bigint NOT NULL,
    original_key text,
    original_value text,
    event_id text,
    failure_type text NOT NULL,
    attempts integer NOT NULL CHECK (attempts BETWEEN 1 AND 3),
    first_failed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    last_failed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    replay_value text,
    resolved_at timestamptz,
    PRIMARY KEY (consumer_group, source_topic, source_partition, source_offset)
);
