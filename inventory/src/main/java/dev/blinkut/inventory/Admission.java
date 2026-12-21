package dev.blinkut.inventory;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class Admission {
    private static final String PREFIX = "blinkut:admission:v1:";
    private final StringRedisTemplate redis;
    private final boolean enabled;
    private final Semaphore inFlight;
    private final MeterRegistry metrics;
    private final String[] thresholds;
    private final AtomicLong queueSize = new AtomicLong();
    private final DefaultRedisScript<List> script = new DefaultRedisScript<>();

    Admission(StringRedisTemplate redis, MeterRegistry metrics,
              @Value("${ADMISSION_ENABLED:false}") boolean enabled,
              @Value("${RESERVE_IN_FLIGHT:64}") int maxInFlight,
              @Value("${RESERVE_GLOBAL_RPS:3000}") int global,
              @Value("${RESERVE_USER_RPS:500}") int user,
              @Value("${RESERVE_PRODUCT_RPS:1000}") int product,
              @Value("${WAITING_PRODUCT_CAP:128}") int productCap,
              @Value("${WAITING_GLOBAL_CAP:2048}") int globalCap,
              @Value("${WAITING_TTL_MS:15000}") int ttlMs) {
        for (int n : new int[]{maxInFlight, global, user, product, productCap, globalCap, ttlMs}) {
            if (n <= 0) throw new IllegalArgumentException("Admission limits must be positive");
        }
        this.redis = redis;
        this.metrics = metrics;
        for (String reason : List.of("inflight", "redis", "waiting")) metrics.counter("blinkut.admission.rejected", "reason", reason);
        this.enabled = enabled;
        this.inFlight = new Semaphore(maxInFlight);
        thresholds = new String[]{""+global, ""+user, ""+product, ""+productCap, ""+globalCap, ""+ttlMs};
        script.setLocation(new ClassPathResource("admission.lua"));
        script.setResultType(List.class);
        metrics.gauge("blinkut.waiting.queue.size", queueSize);
        metrics.gauge("blinkut.reserve.inflight", inFlight, semaphore -> maxInFlight - semaphore.availablePermits());
    }

    interface Lease extends AutoCloseable {
        @Override void close();
    }

    Lease enter(UUID owner, String store, String product) {
        if (!inFlight.tryAcquire()) throw reject("inflight");
        boolean admitted = false;
        try {
            if (enabled) admitDistributed(owner, store, product);
            admitted = true;
            return inFlight::release;
        } finally {
            if (!admitted) inFlight.release();
        }
    }

    private void admitDistributed(UUID owner, String store, String product) {
        String key = hash(store.length() + ":" + store + product);
        String user = owner.toString();
        List<String> keys = List.of(PREFIX+"global", PREFIX+"user:"+user, PREFIX+"product:"+key,
                PREFIX+"queue:"+key, PREFIX+"all-queues");
        List<?> result;
        try {
            result = redis.execute(script, keys, user, key+":"+user, thresholds[0], thresholds[1],
                    thresholds[2], thresholds[3], thresholds[4], thresholds[5]);
            if (result == null || result.size() != 2) throw new IllegalStateException("No admission decision");
        } catch (RuntimeException e) {
            throw reject("redis");
        }
        queueSize.set(((Number) result.get(1)).longValue());
        if (((Number) result.get(0)).longValue() == 0) throw reject("waiting");
    }

    private ResponseStatusException reject(String reason) {
        metrics.counter("blinkut.admission.rejected", "reason", reason).increment();
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Retry reservation") {
            @Override public HttpHeaders getHeaders() {
                var headers = new HttpHeaders();
                headers.set(HttpHeaders.RETRY_AFTER, "1");
                return headers;
            }
        };
    }

    private String hash(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 1000)
    void refreshQueueSize() {
        if (!enabled) return;
        try {
            var count = redis.opsForZSet().count(PREFIX+"all-queues", System.currentTimeMillis(), Double.POSITIVE_INFINITY);
            if (count != null) queueSize.set(count);
        } catch (RuntimeException ignored) {
            // The gauge retains its last observed value during Redis downtime.
        }
    }
}
