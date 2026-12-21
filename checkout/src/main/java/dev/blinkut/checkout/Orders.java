package dev.blinkut.checkout;

import static org.springframework.http.HttpStatus.*;

import java.util.List;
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

    Orders(JdbcTemplate db, @Value("${PAYMENT_TIMEOUT_SECONDS:30}") int timeout) {
        if (timeout < 1) throw new IllegalArgumentException("Payment timeout must be positive");
        this.db = db;
        this.timeout = timeout;
    }

    public enum Status { PENDING, CONFIRMING, CANCELLING, CONFIRMED, FAILED }
    public record Order(UUID id, Status status) {}
    record Work(UUID id, UUID reservation, UUID owner, Status status, boolean timedOut) {}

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
                INSERT INTO orders(id,owner_id,reservation_id,request_key,status,deadline)
                VALUES (?,?,?,?,'PENDING',clock_timestamp()+make_interval(secs => ?))
                ON CONFLICT DO NOTHING
                """, id, owner, reservation, key, timeout);
        if (created == 0) {
            return replay(owner, key, reservation).orElseThrow(() -> new ResponseStatusException(CONFLICT));
        }
        event(id);
        return new Order(id, Status.PENDING);
    }

    @Transactional
    public void payment(UUID id, boolean paid) {
        // Timeout and callback compete for the same PENDING row. Only the winner chooses a branch.
        int changed = db.update("""
                UPDATE orders SET status=CASE WHEN ? AND deadline>clock_timestamp()
                                              THEN 'CONFIRMING' ELSE 'CANCELLING' END,
                                  version=version+1, next_attempt=clock_timestamp()
                WHERE id=? AND status='PENDING'
                """, paid, id);
        if (changed == 1) {
            event(id);
        } else if (!db.queryForObject("SELECT EXISTS(SELECT FROM orders WHERE id=?)", Boolean.class, id)) {
            throw new ResponseStatusException(NOT_FOUND);
        }
    }

    @Transactional
    public void advance(Work work, Status target) {
        int changed = db.update("""
                UPDATE orders SET status=?, version=version+1, next_attempt=clock_timestamp()
                WHERE id=? AND status=?
                """, target.name(), work.id(), work.status().name());
        if (changed == 1) event(work.id());
    }

    private void event(UUID order) {
        db.update("""
                INSERT INTO outbox(aggregate_key, version, event_type, payload)
                SELECT id::text, version, 'ORDER_'||status,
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
                RETURNING o.id, reservation_id, owner_id, status, deadline<=clock_timestamp()
                """, (rs, row) -> new Work(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), Status.valueOf(rs.getString(4)), rs.getBoolean(5)));
    }

    void sent(UUID order) {
        db.update("UPDATE orders SET next_attempt=deadline WHERE id=? AND status='PENDING'", order);
    }
}
