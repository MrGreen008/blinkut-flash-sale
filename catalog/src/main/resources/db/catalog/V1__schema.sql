CREATE TABLE products (
    store_id text NOT NULL,
    product_id text NOT NULL,
    available integer NOT NULL CHECK (available >= 0),
    version bigint NOT NULL,
    PRIMARY KEY (store_id, product_id)
);
