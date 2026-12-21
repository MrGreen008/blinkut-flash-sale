CREATE TABLE store_generations (
    store_id text PRIMARY KEY,
    generation uuid NOT NULL DEFAULT gen_random_uuid()
);
INSERT INTO store_generations(store_id) SELECT DISTINCT store_id FROM products;
