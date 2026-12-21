package dev.blinkut.inventory;

import static org.springframework.http.HttpStatus.*;

import java.util.List;
import dev.blinkut.common.Correlation;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class Inventory {
    private final JdbcTemplate db;
    private final int ttl;

    Inventory(JdbcTemplate db, @Value("${RESERVATION_TTL_SECONDS:120}") int ttl) {
        if (ttl < 1) throw new IllegalArgumentException("TTL must be positive");
        this.db = db;
        this.ttl = ttl;
    }

    @Transactional
    public void seed(String store, String product, int stock) {
        // Lock the product before checking holds so a concurrent reserve cannot slip between steps.
        db.update("""
                INSERT INTO stock(store_id, product_id, seeded, available) VALUES (?,?,?,?)
                ON CONFLICT (store_id, product_id) DO UPDATE
                SET available=excluded.available, seeded=excluded.seeded, version=stock.version+1
                """, store, product, stock, stock);
        if (db.queryForObject("""
                SELECT EXISTS(SELECT FROM reservations WHERE store_id=? AND product_id=? AND status='ACTIVE')
                """, Boolean.class, store, product)) {
            throw new ResponseStatusException(CONFLICT, "Outstanding reservations");
        }
        event(store, product, null, "STOCK_SEEDED");
    }

    @Transactional
    public UUID reserve(UUID owner, String store, String product, int qty, String key) {
        if (qty <= 0) throw new ResponseStatusException(BAD_REQUEST);
        if (key != null) {
            if (key.isBlank() || key.length() > 128) throw new ResponseStatusException(BAD_REQUEST);
            // Serialize only retries of the same owner/key, including the first insert.
            db.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", Object.class, owner + key);
            var prior = db.query("""
                    SELECT id, store_id, product_id, qty FROM reservations WHERE owner_id=? AND request_key=?
                    """, (rs, row) -> {
                if (!store.equals(rs.getString(2)) || !product.equals(rs.getString(3)) || qty != rs.getInt(4)) {
                    throw new ResponseStatusException(CONFLICT);
                }
                return rs.getObject(1, UUID.class);
            }, owner, key);
            if (!prior.isEmpty()) return prior.get(0);
        }
        int changed = db.update("""
                UPDATE stock SET available=available-?, version=version+1
                WHERE store_id=? AND product_id=? AND available>=?
                """, qty, store, product, qty);
        if (changed == 0) throw new ResponseStatusException(CONFLICT, "Sold out");
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO reservations(id, owner_id, store_id, product_id, qty, status, expires_at, request_key, correlation_id)
                VALUES (?,?,?,?,?,'ACTIVE',clock_timestamp()+make_interval(secs => ?),?,?)
                """, id, owner, store, product, qty, ttl, key, Correlation.current());
        event(store, product, id, "RESERVED");
        return id;
    }

    public enum Action { CHECK, CONFIRM, RELEASE }
    public enum Status { ACTIVE, CONFIRMED, RELEASED, EXPIRED }
    private record Hold(String store, String product, int qty, Status status) {}

    @Transactional
    public Status transition(UUID id, UUID owner, Action action) {
        Hold hold = db.query("""
                SELECT store_id, product_id, qty, status FROM reservations
                WHERE id=? AND owner_id=? FOR UPDATE
                """, (rs, row) -> new Hold(rs.getString(1), rs.getString(2), rs.getInt(3),
                Status.valueOf(rs.getString(4))), id, owner).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        if (hold.status() != Status.ACTIVE) return hold.status();

        // Read the clock after obtaining the row lock. Even a delayed sweeper cannot extend a hold.
        Status target = switch (action) {
            case CHECK -> Status.ACTIVE;
            case CONFIRM -> Status.CONFIRMED;
            case RELEASE -> Status.RELEASED;
        };
        Status result = Status.valueOf(db.queryForObject("""
                UPDATE reservations SET status=CASE WHEN expires_at<=clock_timestamp() THEN 'EXPIRED' ELSE ? END
                WHERE id=? AND status='ACTIVE' RETURNING status
                """, String.class, target.name(), id));
        if (result == Status.ACTIVE) return result;
        int returned = result == Status.CONFIRMED ? 0 : hold.qty();
        db.update("""
                UPDATE stock SET available=available+?, version=version+1 WHERE store_id=? AND product_id=?
                """, returned, hold.store(), hold.product());
        event(hold.store(), hold.product(), id, result.name());
        return result;
    }

    record Due(UUID id, UUID owner, UUID correlation) {}

    List<Due> due() {
        return db.query("""
                SELECT id, owner_id, correlation_id FROM reservations WHERE status='ACTIVE' AND expires_at<=now()
                ORDER BY expires_at LIMIT 200
                """, (rs, row) -> new Due(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class)));
    }

    private void event(String store, String product, UUID id, String type) {
        db.update("""
                INSERT INTO outbox(aggregate_key, version, event_type, correlation_id, payload)
                SELECT jsonb_build_array(store_id, product_id)::text, version, ?, ?,
                    jsonb_build_object('store_id',store_id,'product_id',product_id,
                                       'available',available,'reservation_id',?::uuid)
                FROM stock WHERE store_id=? AND product_id=?
                """, type, Correlation.current(), id, store, product);
    }
}
