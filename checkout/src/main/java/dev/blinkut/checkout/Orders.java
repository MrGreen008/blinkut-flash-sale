package dev.blinkut.checkout;

import static org.springframework.http.HttpStatus.*;

import java.util.List;
import dev.blinkut.common.Correlation;
import dev.blinkut.common.AfterCommit;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.LoggerFactory;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class Orders {
    private final JdbcTemplate db;
    private final int timeout;
    private final MeterRegistry metrics;
    private static final org.slf4j.Logger log = LoggerFactory.getLogger(Orders.class);

    Orders(JdbcTemplate db, MeterRegistry metrics, @Value("${PAYMENT_TIMEOUT_SECONDS:30}") int timeout) {
        if (timeout < 1) throw new IllegalArgumentException("Payment timeout must be positive");
        this.db = db;
        this.timeout = timeout;
        this.metrics = metrics;
        for (String outcome : List.of("SUCCEEDED", "FAILED", "TIMEOUT")) {
            metrics.counter("blinkut.payment.outcomes", "outcome", outcome);
        }
        for (String outcome : List.of("CONFIRMED", "FAILED")) {
            metrics.counter("blinkut.checkout.outcomes", "outcome", outcome);
        }
        metrics.counter("blinkut.saga.retries");
        metrics.counter("blinkut.saga.compensations");
    }

    public enum Status { PENDING, CONFIRMING, CANCELLING, CONFIRMED, FAILED }
    public record Order(UUID id, Status status) {}
    record Work(UUID id, UUID reservation, UUID owner, Status status, boolean timedOut, UUID correlation) {}

    Optional<Order> replay(UUID owner, String key, UUID reservation) {
        return db.query("SELECT id, status, reservation_id FROM orders WHERE owner_id=? AND request_key=?",
                (rs, row) -> {
                    if (!rs.getObject(3, UUID.class).equals(reservation)) throw new ResponseStatusException(CONFLICT);
                    return new Order(rs.getObject(1, UUID.class), Status.valueOf(rs.getString(2)));
                }, owner, key).stream().findFirst();
    }

    Order find(UUID owner, UUID id) {
        return db.query("SELECT status FROM orders WHERE owner_id=? AND id=?",
                (rs, row) -> new Order(id, Status.valueOf(rs.getString(1))), owner, id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    @Transactional
    public Order create(UUID owner, String key, UUID reservation) {
        UUID id = UUID.randomUUID();
        int created = db.update("""
                INSERT INTO orders(id,owner_id,reservation_id,request_key,status,deadline,correlation_id)
                VALUES (?,?,?,?,'PENDING',clock_timestamp()+make_interval(secs => ?),?)
                ON CONFLICT DO NOTHING
                """, id, owner, reservation, key, timeout, Correlation.current());
        if (created == 0) {
            return replay(owner, key, reservation).orElseThrow(() -> new ResponseStatusException(CONFLICT));
        }
        event(id);
        return new Order(id, Status.PENDING);
    }

    @Transactional
    public void payment(UUID id, boolean paid) {
        // Timeout and callback compete for the same PENDING row. Only the winner chooses a branch.
        var changed = db.query("""
                UPDATE orders SET status=CASE WHEN ? AND deadline>clock_timestamp()
                                              THEN 'CONFIRMING' ELSE 'CANCELLING' END,
                                  version=version+1, next_attempt=clock_timestamp()
                WHERE id=? AND status='PENDING'
                RETURNING status, deadline<=clock_timestamp(), correlation_id
                """, (rs, row) -> new PaymentDecision(rs.getString(1), rs.getBoolean(2), rs.getObject(3, UUID.class)),
                paid, id);
        if (!changed.isEmpty()) {
            event(id);
            var decision = changed.get(0);
            String outcome = decision.status().equals("CONFIRMING") ? "SUCCEEDED" : decision.timedOut() ? "TIMEOUT" : "FAILED";
            AfterCommit.run(() -> {
                metrics.counter("blinkut.payment.outcomes", "outcome", outcome).increment();
                if (decision.status().equals("CANCELLING")) metrics.counter("blinkut.saga.compensations").increment();
                try (var scope = Correlation.use(decision.correlation())) {
                    log.atInfo().addKeyValue("operation", "payment_decision")
                            .addKeyValue("order_id", id).addKeyValue("outcome", outcome).log("Payment decision committed");
                }
            });
        } else if (!db.queryForObject("SELECT EXISTS(SELECT FROM orders WHERE id=?)", Boolean.class, id)) {
            throw new ResponseStatusException(NOT_FOUND);
        }
    }

    private record PaymentDecision(String status, boolean timedOut, UUID correlation) {}

    void retry() { metrics.counter("blinkut.saga.retries").increment(); }

    @Transactional
    public void advance(Work work, Status target) {
        int changed = db.update("""
                UPDATE orders SET status=?, version=version+1, next_attempt=clock_timestamp()
                WHERE id=? AND status=?
                """, target.name(), work.id(), work.status().name());
        if (changed == 1) {
            event(work.id());
            AfterCommit.run(() -> {
                if (target == Status.CANCELLING) metrics.counter("blinkut.saga.compensations").increment();
                if (target == Status.CONFIRMED || target == Status.FAILED) {
                    metrics.counter("blinkut.checkout.outcomes", "outcome", target.name()).increment();
                }
                log.atInfo().addKeyValue("operation", "order_transition").addKeyValue("order_id", work.id())
                        .addKeyValue("outcome", target.name()).log("Order status committed");
            });
        }
    }

    private void event(UUID order) {
        db.update("""
                INSERT INTO outbox(aggregate_key, version, event_type, correlation_id, payload)
                SELECT id::text, version, 'ORDER_'||status, correlation_id,
                    jsonb_build_object('id',id,'reservation_id',reservation_id,'owner_id',owner_id,'status',status)
                FROM orders WHERE id=?
                """, order);
    }

    List<Work> claim() {
        // Commit a short retry lease before HTTP. A crashed worker cannot strand the order.
        return db.query("""
                WITH due AS (
                    SELECT id FROM orders
                    WHERE status IN ('PENDING','CONFIRMING','CANCELLING') AND next_attempt<=now()
                    ORDER BY next_attempt LIMIT 20 FOR UPDATE SKIP LOCKED
                )
                UPDATE orders o SET next_attempt=CASE WHEN status='PENDING' AND deadline>now()
                           THEN least(deadline, now()+interval '3 seconds') ELSE now()+interval '3 seconds' END
                FROM due WHERE o.id=due.id
                RETURNING o.id, reservation_id, owner_id, status, deadline<=clock_timestamp(), correlation_id
                """, (rs, row) -> new Work(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), Status.valueOf(rs.getString(4)), rs.getBoolean(5), rs.getObject(6, UUID.class)));
    }

    void sent(UUID order) {
        db.update("UPDATE orders SET next_attempt=deadline WHERE id=? AND status='PENDING'", order);
    }
}
