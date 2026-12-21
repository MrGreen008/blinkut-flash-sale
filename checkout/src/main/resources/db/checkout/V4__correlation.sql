ALTER TABLE orders ADD COLUMN correlation_id uuid NOT NULL DEFAULT gen_random_uuid();
UPDATE orders o SET correlation_id=e.correlation_id FROM outbox e
WHERE e.aggregate_key=o.id::text AND e.version=1;
