package dev.blinkut.notification;

import dev.blinkut.common.EventEnvelope;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class Notifications {
    private static final Logger log = LoggerFactory.getLogger(Notifications.class);
    private final JdbcTemplate db;
    private final MeterRegistry metrics;

    Notifications(JdbcTemplate db, MeterRegistry metrics) {
        this.db = db;
        this.metrics = metrics;
    }

    @Transactional
    public void process(EventEnvelope event) {
        if (!"checkout".equals(event.producer())) throw new IllegalArgumentException("Unexpected producer");
        int inserted = db.update("INSERT INTO processed_events(event_id) VALUES (?) ON CONFLICT DO NOTHING", event.event_id());
        if (inserted == 0) return;
        if (!event.event_type().equals("ORDER_CONFIRMED") && !event.event_type().equals("ORDER_FAILED")) return;
        UUID order = UUID.fromString(event.payload().required("id").asText());
        String status = event.payload().required("status").asText();
        if (!event.event_type().equals("ORDER_" + status)) throw new IllegalArgumentException("Unexpected order status");
        int delivered = db.update("""
                INSERT INTO notifications(order_id,event_id,correlation_id,status) VALUES (?,?,?,?)
                ON CONFLICT DO NOTHING
                """, order, event.event_id(), event.correlation_id(), status);
        if (delivered == 1) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() {
                    metrics.counter("blinkut.notification.delivered", "outcome", status).increment();
                    log.atInfo().addKeyValue("operation", "mock_notification").addKeyValue("order_id", order)
                            .addKeyValue("correlation_id", event.correlation_id()).addKeyValue("outcome", status)
                            .log("Mock notification recorded");
                }
            });
        }
    }
}
