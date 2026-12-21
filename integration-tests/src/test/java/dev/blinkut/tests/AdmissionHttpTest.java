package dev.blinkut.tests;

import static org.junit.jupiter.api.Assertions.*;
import dev.blinkut.inventory.InventoryApplication;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.utility.DockerImageName;

class AdmissionHttpTest extends Cluster {
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:8-alpine"))
            .withExposedPorts(6379);

    @Test
    void queueIsBoundedAndHeadCanRetryWhileRedisFailureIsSafe() throws Exception {
        try (App inventory = start(InventoryApplication.class, "inventory", "--EVAL_ENABLED=true",
                "--ADMISSION_ENABLED=true", "--RESERVE_PRODUCT_RPS=1", "--WAITING_PRODUCT_CAP=2",
                "--WAITING_GLOBAL_CAP=2", "--WAITING_TTL_MS=3000",
                "--spring.data.redis.host=" + REDIS.getHost(),
                "--spring.data.redis.port=" + REDIS.getMappedPort(6379))) {
            var users = inventory.ok("/api/eval/setup",
                    "{\"store_id\":\"s\",\"product_id\":\"p\",\"stock\":2,\"users\":4}").required("users");
            String[] auth = new String[4];
            for (int i=0;i<4;i++) auth[i] = "Bearer " + users.get(i).required("token").asText();
            String body = "{\"store_id\":\"s\",\"product_id\":\"p\",\"qty\":1}";
            String path = "/api/cart/reserve";
            assertEquals(200, inventory.call(path, body, "Authorization", auth[0]).statusCode());
            for (int i=1;i<=3;i++) {
                var denied = inventory.call(path, body, "Authorization", auth[i]);
                assertEquals(429, denied.statusCode());
                assertEquals("1", denied.headers().firstValue("Retry-After").orElseThrow());
            }
            var redis = inventory.context().getBean(org.springframework.data.redis.core.StringRedisTemplate.class);
            assertEquals(2L, redis.opsForZSet().zCard("blinkut:admission:v1:all-queues"));
            Thread.sleep(1100);
            assertEquals(429, inventory.call(path, body, "Authorization", auth[2]).statusCode());
            assertEquals(200, inventory.call(path, body, "Authorization", auth[1]).statusCode());
            Thread.sleep(1100);
            assertEquals(409, inventory.call(path, body, "Authorization", auth[2]).statusCode());
            assertEquals(0, inventory.db().queryForObject("SELECT available FROM stock", Integer.class));
            REDIS.getDockerClient().pauseContainerCmd(REDIS.getContainerId()).exec();
            try {
                assertEquals(429, inventory.call(path, body, "Authorization", auth[3]).statusCode());
                assertEquals(0, inventory.db().queryForObject("SELECT available FROM stock", Integer.class));
            } finally {
                REDIS.getDockerClient().unpauseContainerCmd(REDIS.getContainerId()).exec();
            }
            var metrics = inventory.context().getBean(io.micrometer.core.instrument.MeterRegistry.class);
            assertEquals(0, metrics.find("blinkut.reserve.inflight").gauge().value());
        }
    }
}
