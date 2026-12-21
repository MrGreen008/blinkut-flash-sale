package dev.blinkut.catalog;

import dev.blinkut.common.EventEnvelope;
import java.util.Set;
import java.util.UUID;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Projection {
    private static final Set<String> INVENTORY_TYPES = Set.of("STOCK_SEEDED", "RESERVED", "CONFIRMED", "RELEASED", "EXPIRED");
    private final JdbcTemplate db;

    private final CatalogReads reads;

    Projection(JdbcTemplate db, CatalogReads reads) {
        this.db = db;
        this.reads = reads;
    }

    @Transactional
    public void apply(EventEnvelope event) {
        if (!"inventory".equals(event.producer()) || !INVENTORY_TYPES.contains(event.event_type())) {
            throw new IllegalArgumentException("Unexpected inventory event");
        }
        var payload = event.payload();
        String store = payload.required("store_id").asText();
        String product = payload.required("product_id").asText();
        var available = payload.required("available");
        if (store.isBlank() || product.isBlank() || !available.isIntegralNumber()
                || !available.canConvertToInt() || available.intValue() < 0) {
            throw new IllegalArgumentException("Invalid inventory snapshot");
        }
        int inserted = db.update("INSERT INTO processed_events(event_id) VALUES (?) ON CONFLICT DO NOTHING", event.event_id());
        if (inserted == 0) return;
        int changed = db.update("""
                INSERT INTO products(store_id, product_id, available, version) VALUES (?,?,?,?)
                ON CONFLICT (store_id, product_id) DO UPDATE SET available=excluded.available, version=excluded.version
                WHERE products.version<excluded.version
                """, store, product, available.intValue(), event.version());
        if (changed == 0) return;
        UUID old = db.query("SELECT generation FROM store_generations WHERE store_id=? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), store).stream().findFirst().orElse(null);
        db.update("""
                INSERT INTO store_generations(store_id) VALUES (?)
                ON CONFLICT (store_id) DO UPDATE SET generation=gen_random_uuid()
                """, store);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { reads.invalidate(old); }
        });
    }
}
