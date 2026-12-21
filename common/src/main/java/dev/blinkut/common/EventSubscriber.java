package dev.blinkut.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

public class EventSubscriber implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(EventSubscriber.class);
    private final Map<String,Object> config;
    private final List<String> topics;
    private final ObjectMapper json;
    private final Consumer<EventEnvelope> handler;
    private final MeterRegistry metrics;
    private final AtomicLong lag = new AtomicLong();
    private KafkaConsumer<String,String> reader;
    private boolean closed;

    public EventSubscriber(String broker, String group, List<String> topics, ObjectMapper json,
                           Consumer<EventEnvelope> handler, MeterRegistry metrics) {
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
        metrics.counter("blinkut.consumer.processed");
        metrics.counter("blinkut.consumer.failures");
        metrics.gauge("blinkut.consumer.lag.max", lag);
    }

    @Scheduled(fixedDelayString = "${CONSUMER_POLL_MS:200}")
    public synchronized void consume() {
        if (closed) return;
        try {
            if (reader == null) {
                reader = new KafkaConsumer<>(config);
                reader.subscribe(topics);
            }
            var records = reader.poll(Duration.ofMillis(500));
            for (var record : records) {
                var event = json.readValue(record.value(), EventEnvelope.class);
                if (event.schema_version() != 1 || event.event_id() == null ||
                        !record.key().equals(event.aggregate_key()) || event.version() < 1) {
                    throw new IllegalArgumentException("Invalid event envelope");
                }
                if (event.correlation_id() == null) throw new IllegalArgumentException("Missing correlation ID");
                try (var scope = Correlation.use(event.correlation_id())) {
                    handler.accept(event);
                }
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
