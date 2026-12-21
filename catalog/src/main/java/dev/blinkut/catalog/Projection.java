package dev.blinkut.catalog;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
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
    private final ObjectMapper json;

    Projection(JdbcTemplate db, CatalogReads reads, ObjectMapper json) {
        this.db = db;
        this.reads = reads;
        this.json = json;
    }

    @Transactional
    public void apply(EventEnvelope event) {
        if (!"inventory".equals(event.producer()) || !INVENTORY_TYPES.contains(event.event_type())) {
            throw new IllegalArgumentException("Unexpected inventory event");
        }
        var payload = event.payload();
        var storeId = payload.required("store_id");
        var productId = payload.required("product_id");
        String store = storeId.asText();
        String product = productId.asText();
        var available = payload.required("available");
        if (!storeId.isTextual() || !productId.isTextual() || store.isBlank() || product.isBlank() || !available.isIntegralNumber()
                || !available.canConvertToInt() || available.intValue() < 0) {
            throw new IllegalArgumentException("Invalid inventory snapshot");
        }
        try {
            var key = json.readTree(event.aggregate_key());
            if (key == null || !key.isArray() || key.size() != 2 || !storeId.equals(key.get(0)) || !productId.equals(key.get(1))) {
                throw new IllegalArgumentException("Inventory payload does not match aggregate key");
            }
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid inventory aggregate key", e);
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
