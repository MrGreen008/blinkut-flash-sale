ALTER TABLE reservations ADD COLUMN correlation_id uuid NOT NULL DEFAULT gen_random_uuid();

CREATE INDEX outbox_seed_versions ON outbox(aggregate_key,version) WHERE event_type='STOCK_SEEDED';
CREATE INDEX outbox_confirmed_versions ON outbox(aggregate_key,version) WHERE event_type='CONFIRMED';

CREATE VIEW stock_conservation AS
SELECT s.store_id, s.product_id, s.seeded, s.available,
       COALESCE((SELECT sum(r.qty) FROM reservations r WHERE r.store_id=s.store_id
                 AND r.product_id=s.product_id AND r.status='ACTIVE'), 0) AS active,
       COALESCE((SELECT sum(r.qty) FROM outbox o JOIN reservations r ON r.id=(o.payload->>'reservation_id')::uuid
                 WHERE o.aggregate_key=jsonb_build_array(s.store_id,s.product_id)::text AND o.event_type='CONFIRMED'
                 AND o.version > COALESCE((SELECT max(seed.version) FROM outbox seed
                     WHERE seed.aggregate_key=o.aggregate_key AND seed.event_type='STOCK_SEEDED'), 0)), 0) AS confirmed
FROM stock s;
