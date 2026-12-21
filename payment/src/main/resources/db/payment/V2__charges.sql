CREATE TABLE charges (
    order_id uuid PRIMARY KEY,
    status text NOT NULL CHECK (status IN ('SUCCEEDED','FAILED','CANCELLED','REFUNDED')),
    delivery_due timestamptz,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    CHECK (status <> 'CANCELLED' OR delivery_due IS NULL)
);
CREATE INDEX due_webhooks ON charges (delivery_due) WHERE delivery_due IS NOT NULL;
