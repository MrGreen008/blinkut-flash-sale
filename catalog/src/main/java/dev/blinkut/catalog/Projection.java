package dev.blinkut.catalog;

import dev.blinkut.common.EventEnvelope;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Projection {
    private static final Set<String> INVENTORY_TYPES = Set.of("STOCK_SEEDED", "RESERVED", "CONFIRMED", "RELEASED", "EXPIRED");
    private final JdbcTemplate db;

    Projection(JdbcTemplate db) { this.db = db; }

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
        db.update("""
                INSERT INTO products(store_id, product_id, available, version) VALUES (?,?,?,?)
                ON CONFLICT (store_id, product_id) DO UPDATE SET available=excluded.available, version=excluded.version
                WHERE products.version<excluded.version
                """, store, product, available.intValue(), event.version());
    }
}
