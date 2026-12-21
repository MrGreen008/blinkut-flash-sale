package dev.blinkut.common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public class OutboxPublisher {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final KafkaProducer<String, String> producer;
    private final ObjectMapper json;
    private final MeterRegistry metrics;
    private final String service;
    private final long retryMs;

    OutboxPublisher(JdbcTemplate db, PlatformTransactionManager manager, KafkaProducer<String, String> producer,
                    ObjectMapper json, MeterRegistry metrics, String service, long retryMs) {
        if (retryMs <= 0) throw new IllegalArgumentException("OUTBOX_RETRY_MS must be positive");
        this.db = db;
        this.tx = new TransactionTemplate(manager);
        this.producer = producer;
        this.json = json;
        this.metrics = metrics;
        this.service = service;
        this.retryMs = retryMs;
        metrics.counter("blinkut.outbox.failures");
        metrics.counter("blinkut.outbox.published");
        metrics.gauge("blinkut.outbox.backlog", db,
                jdbc -> jdbc.queryForObject("SELECT count(*) FROM outbox WHERE published_at IS NULL", Long.class));
    }

    @Scheduled(fixedDelayString = "${OUTBOX_POLL_MS:100}")
    public void publishBatch() {
        for (int i = 0; i < 20; i++) {
            if (!Boolean.TRUE.equals(tx.execute(status -> publishOne()))) break;
        }
    }

    private boolean publishOne() {
        // One transaction-scoped publisher lock per service database, released on crash.
        if (!Boolean.TRUE.equals(db.queryForObject("SELECT pg_try_advisory_xact_lock(73142, 1)", Boolean.class))) {
            return false;
        }
        var pending = db.query("""
                SELECT * FROM outbox o WHERE published_at IS NULL AND next_attempt<=clock_timestamp()
                AND NOT EXISTS (SELECT 1 FROM outbox older
                    WHERE older.aggregate_key=o.aggregate_key AND older.version<o.version AND older.published_at IS NULL)
                ORDER BY occurred_at, event_id LIMIT 1 FOR UPDATE
                """, this::envelope);
        if (pending.isEmpty()) return false;
        var event = pending.get(0);
        try {
            // Kafka delivery timeout bounds the wait. Acknowledgment precedes the SQL update.
            producer.send(new ProducerRecord<>(EventEnvelope.topic(service), event.aggregate_key(),
                    json.writeValueAsString(event))).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | JsonProcessingException | RuntimeException e) {
            metrics.counter("blinkut.outbox.failures").increment();
            try (var scope = Correlation.use(event.correlation_id())) {
                org.slf4j.LoggerFactory.getLogger(OutboxPublisher.class).atWarn()
                        .addKeyValue("operation", "outbox_publish").addKeyValue("outcome", "retry")
                        .addKeyValue("event_id", event.event_id()).addKeyValue("exception", e.getClass().getSimpleName())
                        .log("Outbox event will retry");
            }
            db.update("""
                    UPDATE outbox SET attempts=attempts+1, next_attempt=clock_timestamp()+? * interval '1 millisecond',
                    last_error=? WHERE event_id=?
                    """, retryMs, e.getClass().getSimpleName(), event.event_id());
            return false;
        }
        db.update("UPDATE outbox SET published_at=clock_timestamp(), attempts=attempts+1, last_error=NULL WHERE event_id=?",
                event.event_id());
        metrics.counter("blinkut.outbox.published").increment();
        return true;
    }

    private EventEnvelope envelope(ResultSet rs, int row) throws SQLException {
        try {
            return new EventEnvelope(rs.getObject("event_id", UUID.class), service, rs.getString("event_type"),
                    rs.getInt("schema_version"), rs.getString("aggregate_key"), rs.getLong("version"),
                    rs.getTimestamp("occurred_at").toInstant(), rs.getObject("correlation_id", UUID.class),
                    json.readTree(rs.getString("payload")));
        } catch (JsonProcessingException e) {
            throw new SQLException("Invalid persisted payload", e);
        }
    }
}
