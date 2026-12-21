package dev.blinkut.tests;

import static org.junit.jupiter.api.Assertions.*;
import static org.awaitility.Awaitility.await;

import dev.blinkut.checkout.CheckoutApplication;
import dev.blinkut.common.WebhookSignature;
import dev.blinkut.inventory.InventoryApplication;
import dev.blinkut.payment.PaymentApplication;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;

class SagaHttpTest extends Cluster {
    static App inventory;
    static App checkout;
    static int paymentPort;
    static final String CHECKOUT = "/api/checkout";
    static final String WEBHOOK = "/api/payments/webhook";

    @BeforeAll
    static void open() throws Exception {
        inventory = start(InventoryApplication.class, "inventory", "--EVAL_ENABLED=true");
        try (var socket = new ServerSocket(0)) {
            paymentPort = socket.getLocalPort();
        }
        checkout = startCheckout();
    }

    private static App startCheckout() {
        return start(CheckoutApplication.class, "checkout", "--INVENTORY_URL=" + inventory.url(),
                "--PAYMENT_URL=http://127.0.0.1:" + paymentPort);
    }

    private App provider(int delay, int failurePercent) {
        return start(PaymentApplication.class, "payment", "--server.port=" + paymentPort,
                "--CHECKOUT_URL=" + checkout.url(), "--PAYMENT_DELAY_MS=" + delay, "--FAILURE_PERCENT=" + failurePercent);
    }

    @AfterAll
    static void close() {
        checkout.close();
        inventory.close();
    }

    private String body(String reservation) {
        return "{\"reservation_id\":\"" + reservation + "\"}";
    }

    private String[] headers(Buyer buyer, String key) {
        return new String[]{"Authorization", buyer.token(), "Idempotency-Key", key};
    }

    private String order(Buyer buyer, String reservation) throws Exception {
        return checkout.ok(CHECKOUT, body(reservation), headers(buyer, "key")).required("id").asText();
    }

    private String status(Buyer buyer, String order) throws Exception {
        return checkout.ok("/api/orders/" + order, null, "Authorization", buyer.token()).required("status").asText();
    }

    private String charge(App provider, String order) {
        return provider.db().query("SELECT status FROM charges WHERE order_id=?::uuid",
                (rs, row) -> rs.getString(1), order).stream().findFirst().orElse("ABSENT");
    }

    private int send(String body, String signed) throws Exception {
        String header = new WebhookSignature(SECRET).sign(Instant.now().getEpochSecond(),
                signed.getBytes(StandardCharsets.UTF_8));
        return checkout.call(WEBHOOK, body, "X-Signature", header).statusCode();
    }

    private String paid(String order) {
        return "{ \"order_id\":\"" + order + "\", \"status\":\"SUCCEEDED\" }\n";
    }

    @Test
    void concurrentRetriesReturnOneOrderOneChargeAndOneConfirmation() throws Exception {
        try (App payment = provider(400, 0)) {
            var buyer = Buyer.seed(inventory, 1);
            var other = Buyer.seed(inventory, 1);
            String reservation = buyer.reserve(inventory);
            String request = body(reservation);
            assertEquals(400, checkout.call(CHECKOUT, request, "Authorization", buyer.token()).statusCode());
            assertEquals(404, checkout.call(CHECKOUT, request, headers(other, "key")).statusCode());
            var pool = Executors.newFixedThreadPool(12);
            String id;
            try {
                var responses = IntStream.range(0, 24).mapToObj(i -> pool.submit(() -> order(buyer, reservation))).toList();
                id = responses.get(0).get();
                for (var response : responses) assertEquals(id, response.get());
            } finally {
                pool.shutdownNow();
            }
            await().untilAsserted(() -> assertEquals("CONFIRMED", status(buyer, id)));
            assertEquals("SUCCEEDED", charge(payment, id));
            assertEquals(0, buyer.available(inventory));
            assertEquals(0, inventory.db().queryForObject("SELECT count(*) FROM stock_conservation WHERE seeded<>available+active+confirmed", Integer.class));
            assertEquals(404, checkout.call("/api/orders/" + id, null, "Authorization", other.token()).statusCode());
            assertEquals(409, checkout.call(CHECKOUT, body(UUID.randomUUID().toString()), headers(buyer, "key")).statusCode());
            assertEquals(409, checkout.call(CHECKOUT, request, headers(buyer, "different")).statusCode());
            assertEquals(id, order(buyer, reservation));
            for (int i = 0; i < 3; i++) {
                assertEquals(200, send(paid(id), paid(id)));
                payment.ok("/internal/charges/" + id, "", "Authorization", "Bearer " + INTERNAL);
            }
            assertEquals(1, countEvents(payment, id));
            assertEquals(3, countEvents(checkout, id));
            assertEquals(1, inventory.db().queryForObject("""
                    SELECT count(*) FROM outbox WHERE event_type='CONFIRMED' AND payload->>'reservation_id'=?
                    """, Integer.class, reservation));
        }
    }

    private int countEvents(App app, String order) {
        return app.db().queryForObject("SELECT count(*) FROM outbox WHERE aggregate_key=?", Integer.class, order);
    }

    @Test
    void undeliveredCallbackSurvivesProviderRestart() throws Exception {
        var buyer = Buyer.seed(inventory, 1);
        String id;
        try (App payment = start(PaymentApplication.class, "payment", "--server.port=" + paymentPort,
                "--CHECKOUT_URL=" + inventory.url(), "--PAYMENT_DELAY_MS=0")) {
            id = order(buyer, buyer.reserve(inventory));
            // Inventory has no webhook route. Delivery fails and the lease must remain durable.
            await().untilAsserted(() -> assertEquals(1, payment.db().queryForObject("""
                    SELECT count(*) FROM charges WHERE order_id=?::uuid AND attempts>0 AND delivery_due IS NOT NULL
                    """, Integer.class, id)));
            assertEquals("PENDING", status(buyer, id));
        }
        try (App payment = provider(0, 0)) {
            await().atMost(15, TimeUnit.SECONDS).untilAsserted(() -> assertEquals("CONFIRMED", status(buyer, id)));
            assertEquals(1, countEvents(payment, id));
            assertTrue(payment.db().queryForObject(
                    "SELECT attempts>=2 AND delivery_due IS NULL FROM charges WHERE order_id=?::uuid", Boolean.class, id));
        }
    }

    @Test
    void failedProviderReleasesStock() throws Exception {
        try (App payment = provider(100, 100)) {
            var buyer = Buyer.seed(inventory, 1);
            var id = order(buyer, buyer.reserve(inventory));
            await().untilAsserted(() -> assertEquals("FAILED", status(buyer, id)));
            assertEquals(1, buyer.available(inventory));
            assertEquals("FAILED", charge(payment, id));
        }
    }

    @Test
    void callbackUsesRawBytesAndCannotConfirmExpiredInventory() throws Exception {
        try (App payment = provider(60000, 0)) {
            var buyer = Buyer.seed(inventory, 1);
            String reservation = buyer.reserve(inventory);
            String id = order(buyer, reservation);
            await().untilAsserted(() -> assertEquals("SUCCEEDED", charge(payment, id)));
            String raw = paid(id);
            assertEquals(401, send(raw.trim(), raw));
            assertEquals(401, checkout.call(WEBHOOK, raw).statusCode());
            assertEquals(400, send("{", "{"));
            assertEquals("PENDING", status(buyer, id));
            inventory.db().update("UPDATE reservations SET expires_at=now() WHERE id=?::uuid", reservation);
            assertEquals(200, send(raw, raw));
            await().untilAsserted(() -> assertEquals("FAILED", status(buyer, id)));
            assertEquals(1, buyer.available(inventory));
            assertEquals("REFUNDED", charge(payment, id));
            assertEquals(4, countEvents(checkout, id));
            assertEquals(2, countEvents(payment, id));
        }
    }

    @Test
    void timeoutRefundsAndLateSuccessIsHarmless() throws Exception {
        try (App payment = provider(60000, 0)) {
            var buyer = Buyer.seed(inventory, 1);
            String id = order(buyer, buyer.reserve(inventory));
            await().untilAsserted(() -> assertEquals("SUCCEEDED", charge(payment, id)));
            checkout.db().update("UPDATE orders SET deadline=now(), next_attempt=now() WHERE id=?::uuid", id);
            await().untilAsserted(() -> assertEquals("FAILED", status(buyer, id)));
            assertEquals("REFUNDED", charge(payment, id));
            assertEquals(200, send(paid(id), paid(id)));
            assertEquals("FAILED", status(buyer, id));
            assertEquals(1, buyer.available(inventory));

            String path = "/internal/charges/" + UUID.randomUUID();
            String[] auth = {"Authorization", "Bearer " + INTERNAL};
            payment.ok(path + "/cancel", "", auth);
            payment.ok(path, "", auth);
            assertEquals("CANCELLED", charge(payment, path.substring(path.lastIndexOf('/') + 1)));
        }
    }

    @Test
    void missingProviderThenCheckoutRestartRecoversPendingWork() throws Exception {
        var buyer = Buyer.seed(inventory, 1);
        String id = order(buyer, buyer.reserve(inventory));
        await().untilAsserted(() -> assertTrue(checkout.db().queryForObject(
                "SELECT next_attempt>now() FROM orders WHERE id=?::uuid", Boolean.class, id)));
        checkout.close();
        checkout = startCheckout();
        try (App payment = provider(100, 0)) {
            await().atMost(15, TimeUnit.SECONDS).untilAsserted(() -> assertEquals("CONFIRMED", status(buyer, id)));
            assertEquals(1, countEvents(payment, id));
            assertEquals(3, countEvents(checkout, id));
        }
    }
}
