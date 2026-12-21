package dev.blinkut.payment;

import java.util.List;
import dev.blinkut.common.Correlation;
import dev.blinkut.common.AfterCommit;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.LoggerFactory;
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
    private final MeterRegistry metrics;
    private static final org.slf4j.Logger log = LoggerFactory.getLogger(Charges.class);

    Charges(JdbcTemplate db, MeterRegistry metrics, @Value("${FAILURE_PERCENT:0}") int failurePercent,
            @Value("${PAYMENT_DELAY_MS:1000}") int delayMs) {
        if (failurePercent < 0 || failurePercent > 100 || delayMs < 0) {
            throw new IllegalArgumentException("Invalid mock payment configuration");
        }
        this.db = db;
        this.metrics = metrics;
        for (String outcome : List.of("SUCCEEDED", "FAILED", "CANCELLED", "REFUNDED")) metrics.counter("blinkut.charge.outcomes", "outcome", outcome);
        this.failurePercent = failurePercent;
        this.delayMs = delayMs;
    }

    @Transactional
    public void charge(UUID order) {
        String decision = ThreadLocalRandom.current().nextInt(100) < failurePercent ? "FAILED" : "SUCCEEDED";
        int created = db.update("""
                INSERT INTO charges(order_id, status, delivery_due, correlation_id)
                VALUES (?, ?, clock_timestamp()+? * interval '1 millisecond',?)
                ON CONFLICT (order_id) DO NOTHING
                """, order, decision, delayMs, Correlation.current());
        if (created == 1) event(order, 1);
    }

    @Transactional
    public void cancel(UUID order) {
        // Leave a tombstone if a timed-out charge request is still in flight.
        int inserted = db.update("""
                INSERT INTO charges(order_id,status,correlation_id) VALUES (?,'CANCELLED',?)
                ON CONFLICT (order_id) DO NOTHING
                """, order, Correlation.current());
        if (inserted == 1) {
            event(order, 1);
        } else if (db.update("UPDATE charges SET status='REFUNDED' WHERE order_id=? AND status='SUCCEEDED'", order) == 1) {
            event(order, 2);
        }
    }

    private void event(UUID order, int version) {
        db.update("""
                INSERT INTO outbox(aggregate_key, version, event_type, correlation_id, payload)
                SELECT order_id::text, ?, 'CHARGE_'||status, correlation_id, jsonb_build_object('order_id',order_id,'status',status)
                FROM charges WHERE order_id=?
                """, version, order);
        String status = db.queryForObject("SELECT status FROM charges WHERE order_id=?", String.class, order);
        AfterCommit.run(() -> {
            metrics.counter("blinkut.charge.outcomes", "outcome", status).increment();
            log.atInfo().addKeyValue("operation", "mock_charge").addKeyValue("order_id", order)
                    .addKeyValue("outcome", status).log("Mock charge state committed");
        });
    }

    record Callback(UUID order_id, String status, UUID correlation) {}

    List<Callback> claim() {
        // The callback describes the original decision even if a refund overtook delivery.
        return db.query("""
                WITH due AS (
                    SELECT order_id FROM charges WHERE delivery_due<=now()
                    ORDER BY delivery_due LIMIT 20 FOR UPDATE SKIP LOCKED
                )
                UPDATE charges c SET delivery_due=clock_timestamp()+interval '5 seconds', attempts=attempts+1
                FROM due WHERE c.order_id=due.order_id
                RETURNING c.order_id, CASE WHEN status='REFUNDED' THEN 'SUCCEEDED' ELSE status END, correlation_id
                """, (rs, row) -> new Callback(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class)));
    }

    void delivered(UUID order) {
        db.update("UPDATE charges SET delivery_due=NULL WHERE order_id=?", order);
    }
}
