package dev.blinkut.tests;

import static org.junit.jupiter.api.Assertions.*;
import static org.awaitility.Awaitility.await;

import dev.blinkut.inventory.InventoryApplication;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;
import org.springframework.dao.DataIntegrityViolationException;

class InventoryHttpTest extends Cluster {
    static App inventory;
    static final String RESERVE = "/api/cart/reserve";
    static final String SERVICE = "Bearer " + INTERNAL;

    @BeforeAll
    static void open() {
        inventory = start(InventoryApplication.class, "inventory", "--EVAL_ENABLED=true", "--EXPIRY_POLL_MS=150");
    }

    @AfterAll
    static void close() {
        inventory.close();
    }

    @Test
    void oneHotProductHasExactlySeventeenWinners() throws Exception {
        var buyer = Buyer.seed(inventory, 17);
        var pool = Executors.newFixedThreadPool(32);
        var start = new CountDownLatch(1);
        try {
            var requests = IntStream.range(0, 100).mapToObj(i -> pool.submit(() -> {
                start.await();
                return inventory.call(RESERVE, buyer.body(1), "Authorization", buyer.token());
            })).toList();
            start.countDown();
            var ids = new java.util.HashSet<String>();
            for (var future : requests) {
                var response = future.get(30, TimeUnit.SECONDS);
                if (response.statusCode() == 409) continue;
                assertEquals(200, response.statusCode(), response::body);
                assertTrue(ids.add(JSON.readTree(response.body()).required("reservation_id").asText()));
            }
            assertEquals(17, ids.size());
            assertEquals(0, buyer.available(inventory));
            assertEquals(17, inventory.db().queryForObject(
                    "SELECT sum(qty) FROM reservations WHERE product_id=?", Integer.class, buyer.product()));
            assertEquals(18, events(buyer));
        } finally {
            pool.shutdownNow();
        }
    }

    private int events(Buyer buyer) {
        return inventory.db().queryForObject(
                "SELECT count(*) FROM outbox WHERE payload->>'product_id'=?", Integer.class, buyer.product());
    }

    @Test
    void validateOwnershipQuantityAndKeys() throws Exception {
        var buyer = Buyer.seed(inventory, 2);
        assertEquals(401, inventory.call(RESERVE, buyer.body(1)).statusCode());
        for (int qty : List.of(0,-1)) {
            assertEquals(400, inventory.call(RESERVE, buyer.body(qty), "Authorization", buyer.token()).statusCode());
        }
        String[] headers = {"Authorization", buyer.token(), "Idempotency-Key", "same"};
        var result = inventory.ok(RESERVE, buyer.body(2), headers);
        assertEquals(result, inventory.ok(RESERVE, buyer.body(2), headers));
        assertEquals(409, inventory.call(RESERVE, buyer.body(1), headers).statusCode());
        String path = "/internal/reservations/" + result.required("reservation_id").asText();
        assertEquals(401, inventory.call(path, null, "Authorization", buyer.token()).statusCode());
        assertEquals(404, inventory.call(path + "/confirm?owner=" + UUID.randomUUID(), "", "Authorization", SERVICE).statusCode());
        for (String action : List.of("release", "release", "confirm")) {
            assertEquals("RELEASED", action(path, action, buyer));
        }
        assertEquals(2, buyer.available(inventory));
        assertEquals(3, events(buyer));
    }

    private String action(String path, String action, Buyer buyer) throws Exception {
        return inventory.ok(path + "/" + action + "?owner=" + buyer.id(), "", "Authorization", SERVICE)
                .required("status").asText();
    }

    @Test
    void concurrentConfirmAndReleaseAreFinal() throws Exception {
        var buyer = Buyer.seed(inventory, 1);
        String path = "/internal/reservations/" + buyer.reserve(inventory);
        var pool = Executors.newFixedThreadPool(12);
        try {
            var futures = IntStream.range(0, 24).mapToObj(i -> pool.submit(
                    () -> action(path, i % 2 == 0 ? "confirm" : "release", buyer))).toList();
            String winner = futures.get(0).get();
            assertTrue(List.of("CONFIRMED","RELEASED").contains(winner));
            for (var future : futures) assertEquals(winner, future.get());
            assertEquals(winner.equals("CONFIRMED") ? 0 : 1, buyer.available(inventory));
            assertEquals(3, events(buyer));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void expiredHoldsReturnExactlyOnceWithOrWithoutSweep() throws Exception {
        var buyer = Buyer.seed(inventory, 2);
        String first = buyer.reserve(inventory);
        buyer.reserve(inventory);
        inventory.db().update("UPDATE reservations SET expires_at=now() WHERE product_id=?", buyer.product());
        assertEquals("EXPIRED", action("/internal/reservations/" + first, "confirm", buyer));
        await().untilAsserted(() -> assertEquals(2, buyer.available(inventory)));
        assertEquals(5, events(buyer));
    }

    @Test
    void confirmationWaitingForALockObservesExpiryAfterTheWait() throws Exception {
        var buyer = Buyer.seed(inventory, 1);
        String id = buyer.reserve(inventory);
        var worker = Executors.newSingleThreadExecutor();
        try (var connection = inventory.db().getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            // Keep an uncommitted new deadline while the HTTP confirmation queues on this row.
            try (var statement = connection.prepareStatement(
                    "UPDATE reservations SET expires_at=clock_timestamp()+interval '1 second' WHERE id=?::uuid")) {
                statement.setString(1, id);
                statement.executeUpdate();
            }
            var attempt = worker.submit(() -> action("/internal/reservations/" + id, "confirm", buyer));
            await().until(() -> inventory.db().queryForObject("""
                    SELECT EXISTS(SELECT FROM pg_stat_activity WHERE wait_event_type='Lock'
                    AND query LIKE '%FROM reservations%FOR UPDATE%')
                    """, Boolean.class));
            try (var statement = connection.createStatement()) {
                statement.execute("SELECT pg_sleep(1.1)");
            }
            connection.commit();
            assertEquals("EXPIRED", attempt.get(5, TimeUnit.SECONDS));
            assertEquals(1, buyer.available(inventory));
            assertEquals(3, events(buyer));
        } finally {
            worker.shutdownNow();
        }
    }

    @Test
    void outboxFailureRollsBackAndDatabaseRejectsNegativeStock() throws Exception {
        var buyer = Buyer.seed(inventory, 1);
        var db = inventory.db();
        assertThrows(DataIntegrityViolationException.class, () -> db.update(
                "UPDATE stock SET available=-1 WHERE product_id=?", buyer.product()));
        db.execute("ALTER TABLE outbox ADD CONSTRAINT fail_reserve CHECK(event_type <> 'RESERVED') NOT VALID");
        try {
            assertEquals(500, inventory.call(RESERVE, buyer.body(1), "Authorization", buyer.token()).statusCode());
        } finally {
            db.execute("ALTER TABLE outbox DROP CONSTRAINT fail_reserve");
        }
        assertEquals(1, buyer.available(inventory));
        assertEquals(1, events(buyer));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM reservations WHERE product_id=?", Integer.class, buyer.product()));
    }
}
