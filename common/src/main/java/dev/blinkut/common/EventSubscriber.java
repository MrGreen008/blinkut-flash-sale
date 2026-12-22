package dev.blinkut.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.core.JsonProcessingException;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.jdbc.core.JdbcTemplate;

public class EventSubscriber implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(EventSubscriber.class);
    private final Map<String,Object> config;
    private final List<String> topics;
    private final ObjectMapper json;
    private final Consumer<EventEnvelope> handler;
    private final MeterRegistry metrics;
    private final DeadLetters deadLetters;
    private final AtomicLong lag = new AtomicLong();
    private KafkaConsumer<String,String> reader;
    private boolean closed;
    private long retryAfter;

    public EventSubscriber(String broker, String group, List<String> topics, ObjectMapper json,
                           Consumer<EventEnvelope> handler, MeterRegistry metrics, JdbcTemplate db) {
        this.config = Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, broker,
                ConsumerConfig.GROUP_ID_CONFIG, group, ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 50,
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
        this.topics = List.copyOf(topics);
        this.json = json;
        this.handler = handler;
        this.metrics = metrics;
        this.deadLetters = new DeadLetters(db, group);
        metrics.counter("blinkut.consumer.processed");
        metrics.counter("blinkut.consumer.failures");
        metrics.counter("blinkut.consumer.quarantined");
        metrics.gauge("blinkut.consumer.lag.max", lag);
    }

    @Scheduled(fixedDelayString = "${CONSUMER_POLL_MS:200}")
    public synchronized void consume() {
        if (closed || (retryAfter != 0 && System.nanoTime() - retryAfter < 0)) return;
        try {
            if (reader == null) {
                reader = new KafkaConsumer<>(config);
                reader.subscribe(topics);
            }
            var records = reader.poll(Duration.ofMillis(500));
            for (var record : records) {
                process(record);
                metrics.counter("blinkut.consumer.processed").increment();
            }
            if (!records.isEmpty()) reader.commitSync(Duration.ofSeconds(3));
            lag.set(reader.metrics().entrySet().stream()
                    .filter(entry -> entry.getKey().name().equals("records-lag-max"))
                    .mapToLong(entry -> Math.max(0, ((Number) entry.getValue().metricValue()).longValue()))
                    .max().orElse(0));
        } catch (Exception e) {
            metrics.counter("blinkut.consumer.failures").increment();
            log.warn("event consumption will retry, exception={}", e.getClass().getSimpleName());
            // Committed offsets remain unchanged. Rejoining redelivers the uncommitted batch.
            disconnect();
        }
    }

    private void process(ConsumerRecord<String,String> record) throws JsonProcessingException {
        var entry = deadLetters.find(record);
        boolean replay = entry != null && entry.replayValue() != null;
        if (entry != null && entry.attempts() >= DeadLetters.MAX_ATTEMPTS && !replay) {
            retryAfter = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            throw new IllegalStateException("Event quarantined; awaiting operator replay");
        }
        try {
            String value = replay ? entry.replayValue() : record.value();
            if (value == null) throw new IllegalArgumentException("Missing event value");
            var event = json.readValue(value, EventEnvelope.class);
            if (event == null || event.schema_version() != 1 || event.event_id() == null || record.key() == null ||
                    !Objects.equals(record.key(), event.aggregate_key()) || event.version() < 1 ||
                    event.correlation_id() == null || event.occurred_at() == null || event.payload() == null ||
                    !event.payload().isObject() || event.producer() == null || event.event_type() == null) {
                throw new IllegalArgumentException("Invalid event envelope");
            }
            if (replay) validateReplay(record, event);
            try (var scope = Correlation.use(event.correlation_id())) {
                handler.accept(event);
            }
        } catch (JsonProcessingException | IllegalArgumentException e) {
            JsonNode original = original(record.value());
            int attempts = deadLetters.failed(record, original.path("event_id").asText(null), e, replay);
            if (attempts >= DeadLetters.MAX_ATTEMPTS) {
                metrics.counter("blinkut.consumer.quarantined").increment();
                retryAfter = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                log.warn("event quarantined, topic={}, partition={}, offset={}", record.topic(), record.partition(), record.offset());
            }
            throw e;
        }
        // Keep the replacement for redelivery if the handler committed but offset commit failed.
        if (entry != null) deadLetters.resolved(record);
    }

    private JsonNode original(String value) {
        try {
            var node = value == null ? null : json.readTree(value);
            if (node != null) return node;
        } catch (JsonProcessingException ignored) {
            // Invalid JSON is preserved verbatim in the dead-letter row.
        }
        return json.createObjectNode();
    }

    private void validateReplay(ConsumerRecord<String,String> record, EventEnvelope event) {
        JsonNode original = original(record.value());
        UUID eventId = null;
        try {
            eventId = UUID.fromString(original.path("event_id").asText(""));
        } catch (IllegalArgumentException ignored) {
            // An unreadable ID must be recovered from the authoritative outbox by the operator.
        }
        long version = original.path("version").asLong(0);
        if ((eventId != null && !eventId.equals(event.event_id())) || (version > 0 && version != event.version())) {
            throw new IllegalArgumentException("Replay must preserve original event identity and version");
        }
    }

    private void disconnect() {
        if (reader != null) {
            try { reader.close(Duration.ofSeconds(1)); }
            finally { reader = null; }
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        disconnect();
    }
}
