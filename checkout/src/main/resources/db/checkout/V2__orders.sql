CREATE TABLE orders (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL,
    reservation_id uuid NOT NULL UNIQUE,
    request_key varchar(128) NOT NULL CHECK (length(trim(request_key))>0),
    status text NOT NULL CHECK (status IN ('PENDING','CONFIRMING','CANCELLING','CONFIRMED','FAILED')),
    deadline timestamptz NOT NULL,
    next_attempt timestamptz NOT NULL DEFAULT clock_timestamp(),
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
    UNIQUE (owner_id, request_key)
);
CREATE INDEX due_orders ON orders (next_attempt) WHERE status IN ('PENDING','CONFIRMING','CANCELLING');
