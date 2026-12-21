package dev.blinkut.catalog;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class CatalogReads {
    private static final String PREFIX = "blinkut:catalog:v1:";
    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final MeterRegistry metrics;
    private final boolean enabled;
    private final Duration ttl;

    record Product(String product_id, int available) {}

    CatalogReads(JdbcTemplate db, StringRedisTemplate redis, ObjectMapper json, MeterRegistry metrics,
                 @Value("${CACHE_ENABLED:false}") boolean enabled, @Value("${CACHE_TTL_SECONDS:15}") int ttl) {
        if (ttl <= 0) throw new IllegalArgumentException("CACHE_TTL_SECONDS must be positive");
        this.db = db;
        this.redis = redis;
        this.json = json;
        this.metrics = metrics;
        for (String name : List.of("hit", "miss", "invalidation", "error")) metrics.counter("blinkut.cache."+name);
        this.enabled = enabled;
        this.ttl = Duration.ofSeconds(ttl);
    }

    List<Product> products(String store) {
        if (!enabled) return read(store);
        UUID generation = db.query("SELECT generation FROM store_generations WHERE store_id=?",
                (rs, row) -> rs.getObject(1, UUID.class), store).stream().findFirst().orElse(null);
        if (generation == null) return read(store);
        String key = PREFIX + generation;
        try {
            String cached = redis.opsForValue().get(key);
            if (cached != null && cached.length() <= 64_000) {
                var products = json.readValue(cached, new TypeReference<List<Product>>() {});
                if (products != null && products.size() <= 1000) {
                    metrics.counter("blinkut.cache.hit").increment();
                    return products;
                }
            }
        } catch (Exception e) {
            metrics.counter("blinkut.cache.error").increment();
            return read(store);
        }
        metrics.counter("blinkut.cache.miss").increment();
        var products = read(store);
        try {
            if (products.size() <= 1000) {
                String value = json.writeValueAsString(products);
                if (value.length() <= 64_000) redis.opsForValue().set(key, value, ttl);
            }
        } catch (Exception e) {
            metrics.counter("blinkut.cache.error").increment();
        }
        return products;
    }

    private List<Product> read(String store) {
        return db.query("SELECT product_id, available FROM products WHERE store_id=? ORDER BY product_id",
                (rs, row) -> new Product(rs.getString(1), rs.getInt(2)), store);
    }

    void invalidate(UUID oldGeneration) {
        if (!enabled) return;
        metrics.counter("blinkut.cache.invalidation").increment();
        if (oldGeneration != null) {
            try { redis.delete(PREFIX + oldGeneration); }
            catch (RuntimeException e) { metrics.counter("blinkut.cache.error").increment(); }
        }
    }
}
