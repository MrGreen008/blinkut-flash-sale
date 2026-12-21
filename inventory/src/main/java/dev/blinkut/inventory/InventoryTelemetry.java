package dev.blinkut.inventory;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class InventoryTelemetry {
    InventoryTelemetry(JdbcTemplate db, MeterRegistry metrics) {
        for (String outcome : new String[]{"success", "sold_out", "rejected", "error"}) {
            metrics.counter("blinkut.reservation.requests", "outcome", outcome);
        }
        metrics.gauge("blinkut.inventory.active", db,
                jdbc -> jdbc.queryForObject("SELECT count(*) FROM reservations WHERE status='ACTIVE'", Long.class));
        metrics.gauge("blinkut.inventory.expired", db,
                jdbc -> jdbc.queryForObject("SELECT count(*) FROM reservations WHERE status='EXPIRED'", Long.class));
        metrics.gauge("blinkut.inventory.invariant.violations", db, jdbc -> jdbc.queryForObject(
                "SELECT count(*) FROM stock_conservation WHERE seeded<>available+active+confirmed", Long.class));
    }
}
