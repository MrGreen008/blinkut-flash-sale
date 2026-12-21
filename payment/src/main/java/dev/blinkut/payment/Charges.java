package dev.blinkut.payment;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Charges {
    private final JdbcTemplate db;
    private final int failurePercent;
    private final int delayMs;

    Charges(JdbcTemplate db, @Value("${FAILURE_PERCENT:0}") int failurePercent,
            @Value("${PAYMENT_DELAY_MS:1000}") int delayMs) {
        if (failurePercent < 0 || failurePercent > 100 || delayMs < 0) {
            throw new IllegalArgumentException("Invalid mock payment configuration");
        }
        this.db = db;
        this.failurePercent = failurePercent;
        this.delayMs = delayMs;
    }

    @Transactional
    public void charge(UUID order) {
        String decision = ThreadLocalRandom.current().nextInt(100) < failurePercent ? "FAILED" : "SUCCEEDED";
        int created = db.update("""
                INSERT INTO charges(order_id, status, delivery_due)
                VALUES (?, ?, clock_timestamp()+? * interval '1 millisecond')
                ON CONFLICT (order_id) DO NOTHING
                """, order, decision, delayMs);
        if (created == 1) event(order, 1);
    }

    @Transactional
    public void cancel(UUID order) {
        // Leave a tombstone if a timed-out charge request is still in flight.
        int inserted = db.update("""
                INSERT INTO charges(order_id,status) VALUES (?,'CANCELLED')
                ON CONFLICT (order_id) DO NOTHING
                """, order);
        if (inserted == 1) {
            event(order, 1);
        } else if (db.update("UPDATE charges SET status='REFUNDED' WHERE order_id=? AND status='SUCCEEDED'", order) == 1) {
            event(order, 2);
        }
    }

    private void event(UUID order, int version) {
        db.update("""
                INSERT INTO outbox(aggregate_key, version, event_type, payload)
                SELECT order_id::text, ?, 'CHARGE_'||status, jsonb_build_object('order_id',order_id,'status',status)
                FROM charges WHERE order_id=?
                """, version, order);
    }

    record Callback(UUID order_id, String status) {}

    List<Callback> claim() {
        // The callback describes the original decision even if a refund overtook delivery.
        return db.query("""
                WITH due AS (
                    SELECT order_id FROM charges WHERE delivery_due<=now()
                    ORDER BY delivery_due LIMIT 20 FOR UPDATE SKIP LOCKED
                )
                UPDATE charges c SET delivery_due=clock_timestamp()+interval '5 seconds', attempts=attempts+1
                FROM due WHERE c.order_id=due.order_id
                RETURNING c.order_id, CASE WHEN status='REFUNDED' THEN 'SUCCEEDED' ELSE status END
                """, (rs, row) -> new Callback(rs.getObject(1, UUID.class), rs.getString(2)));
    }

    void delivered(UUID order) {
        db.update("UPDATE charges SET delivery_due=NULL WHERE order_id=?", order);
    }
}
