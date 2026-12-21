-- Run in the inventory database after k6. Filter with psql -v store_id=... .
-- stock_conservation uses the latest seed, active holds and post-seed confirmed quantities.
SELECT store_id, product_id, seeded, available, active, confirmed,
       seeded - (available+active+confirmed) AS difference,
       greatest(0, active+confirmed-seeded) AS oversold_units
FROM stock_conservation
WHERE store_id=:'store_id'
ORDER BY product_id;
