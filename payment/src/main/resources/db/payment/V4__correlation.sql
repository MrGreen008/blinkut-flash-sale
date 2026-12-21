ALTER TABLE charges ADD COLUMN correlation_id uuid NOT NULL DEFAULT gen_random_uuid();
UPDATE charges c SET correlation_id=e.correlation_id FROM outbox e
WHERE e.aggregate_key=c.order_id::text AND e.version=1;
