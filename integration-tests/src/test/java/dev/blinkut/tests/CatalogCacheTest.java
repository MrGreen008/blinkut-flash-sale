package dev.blinkut.tests;

import static org.junit.jupiter.api.Assertions.*;
import dev.blinkut.catalog.CatalogApplication;
import dev.blinkut.catalog.Projection;
import dev.blinkut.common.EventEnvelope;
import dev.blinkut.inventory.InventoryApplication;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.utility.DockerImageName;

class CatalogCacheTest extends Cluster {
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:8-alpine"))
            .withExposedPorts(6379);

    @Test
    void generationInvalidatesAndRedisFailureFallsBack() throws Exception {
        try (App inventory = start(InventoryApplication.class, "inventory", "--EVAL_ENABLED=true");
             App catalog = start(CatalogApplication.class, "catalog", "--CACHE_ENABLED=true",
                     "--spring.data.redis.host=" + REDIS.getHost(),
                     "--spring.data.redis.port=" + REDIS.getMappedPort(6379))) {
            Buyer buyer = Buyer.seed(inventory, 2);
            var projection = catalog.context().getBean(Projection.class);
            var metrics = catalog.context().getBean(io.micrometer.core.instrument.MeterRegistry.class);
            projection.apply(event(buyer, 1, 2));
            assertEquals(2, read(catalog, buyer));
            assertEquals(2, read(catalog, buyer));
            assertEquals(1, metrics.counter("blinkut.cache.miss").count());
            assertEquals(1, metrics.counter("blinkut.cache.hit").count());
            UUID old = catalog.db().queryForObject("SELECT generation FROM store_generations", UUID.class);
            projection.apply(event(buyer, 2, 1));
            // Simulate a reader that writes the old generation after invalidation has committed.
            catalog.context().getBean(org.springframework.data.redis.core.StringRedisTemplate.class)
                    .opsForValue().set("blinkut:catalog:v1:" + old,
                            "[{\"product_id\":\"" + buyer.product() + "\",\"available\":2}]",
                            java.time.Duration.ofSeconds(10));
            assertEquals(1, read(catalog, buyer));
            REDIS.getDockerClient().pauseContainerCmd(REDIS.getContainerId()).exec();
            try {
                assertEquals(1, read(catalog, buyer));
                assertTrue(metrics.counter("blinkut.cache.error").count() >= 1);
            } finally {
                REDIS.getDockerClient().unpauseContainerCmd(REDIS.getContainerId()).exec();
            }
        }
    }

    private EventEnvelope event(Buyer buyer, long version, int availability) {
        String key = JSON.createArrayNode().add("s").add(buyer.product()).toString();
        return new EventEnvelope(UUID.randomUUID(), "inventory", "RESERVED", 1, key, version,
                Instant.now(), UUID.randomUUID(), JSON.createObjectNode().put("store_id", "s")
                .put("product_id", buyer.product()).put("available", availability));
    }

    private int read(App catalog, Buyer buyer) throws Exception {
        return catalog.ok("/api/stores/s/products", null, "Authorization", buyer.token())
                .path(0).path("available").asInt(-1);
    }
}
