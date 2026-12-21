package dev.blinkut.tests;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import dev.blinkut.inventory.InventoryApplication;
import dev.blinkut.checkout.CheckoutApplication;
import dev.blinkut.payment.PaymentApplication;
import java.net.ServerSocket;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TelemetryTest extends Cluster {
    @Test
    void correlationPersistsAcrossFailureAndMetricsReflectOutcome() throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        try (App inventory = start(InventoryApplication.class, "inventory", "--EVAL_ENABLED=true");
             App checkout = start(CheckoutApplication.class, "checkout", "--INVENTORY_URL=" + inventory.url(),
                     "--PAYMENT_URL=http://127.0.0.1:" + port);
             App payment = start(PaymentApplication.class, "payment", "--server.port=" + port,
                     "--CHECKOUT_URL=" + checkout.url(), "--FAILURE_PERCENT=100", "--PAYMENT_DELAY_MS=100")) {
            Buyer buyer = Buyer.seed(inventory, 1);
            String correlation = UUID.randomUUID().toString();
            var reserved = inventory.call("/api/cart/reserve", buyer.body(1), "Authorization", buyer.token(),
                    "X-Correlation-ID", correlation);
            assertEquals(200, reserved.statusCode());
            assertEquals(correlation, reserved.headers().firstValue("X-Correlation-ID").orElseThrow());
            String id = checkout.ok("/api/checkout", reserved.body(), "Authorization", buyer.token(),
                    "X-Correlation-ID", correlation, "Idempotency-Key", "test").required("id").asText();
            await().untilAsserted(() -> assertEquals("FAILED", checkout.ok("/api/orders/" + id, null,
                    "Authorization", buyer.token()).required("status").asText()));
            for (App app : new App[]{checkout, payment}) {
                assertEquals(1, app.db().queryForObject("SELECT count(DISTINCT correlation_id) FROM outbox", Integer.class));
                assertEquals(correlation, app.db().queryForObject("SELECT correlation_id::text FROM outbox LIMIT 1",String.class));
            }
            assertEquals(2, inventory.db().queryForObject("""
                    SELECT count(*) FROM outbox WHERE correlation_id=?::uuid
                    """, Integer.class, correlation));
            assertEquals(0, inventory.db().queryForObject(
                    "SELECT count(*) FROM stock_conservation WHERE seeded<>available+active+confirmed", Integer.class));
            String prometheus = checkout.call("/actuator/prometheus", null).body();
            assertTrue(prometheus.contains("blinkut_payment_outcomes_total{outcome=\"FAILED\"} 1.0"), prometheus);
            assertTrue(prometheus.contains("blinkut_checkout_outcomes_total{outcome=\"FAILED\"} 1.0"));
            assertTrue(prometheus.contains("http_server_requests_seconds_bucket"));
        }
    }
}
