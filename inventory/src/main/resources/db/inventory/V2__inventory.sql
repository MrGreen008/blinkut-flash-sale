CREATE TABLE stock (
    store_id text NOT NULL,
    product_id text NOT NULL,
    seeded integer NOT NULL CHECK (seeded >= 0),
    available integer NOT NULL CHECK (available BETWEEN 0 AND seeded),
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
    PRIMARY KEY (store_id, product_id)
);

CREATE TABLE reservations (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL,
    store_id text NOT NULL,
    product_id text NOT NULL,
    qty integer NOT NULL CHECK (qty > 0),
    status text NOT NULL CHECK (status IN ('ACTIVE','CONFIRMED','RELEASED','EXPIRED')),
    expires_at timestamptz NOT NULL,
    request_key text,
    UNIQUE (owner_id, request_key),
    FOREIGN KEY (store_id, product_id) REFERENCES stock
);
CREATE INDEX due_reservations ON reservations (expires_at) WHERE status='ACTIVE';
CREATE INDEX active_by_product ON reservations (store_id, product_id) WHERE status='ACTIVE';
