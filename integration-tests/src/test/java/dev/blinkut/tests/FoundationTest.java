package dev.blinkut.tests;

import static org.junit.jupiter.api.Assertions.*;

import dev.blinkut.catalog.CatalogApplication;
import dev.blinkut.checkout.CheckoutApplication;
import dev.blinkut.inventory.InventoryApplication;
import dev.blinkut.notification.NotificationApplication;
import dev.blinkut.payment.PaymentApplication;
import org.junit.jupiter.api.Test;

class FoundationTest extends Cluster {
    @Test
    void allServicesMigrateAndExposeContracts() throws Exception {
        for (Class<?> type : new Class<?>[]{CatalogApplication.class, InventoryApplication.class,
                CheckoutApplication.class, PaymentApplication.class, NotificationApplication.class}) {
            String schema = type.getSimpleName().replace("Application", "").toLowerCase();
            try (App app = start(type, schema)) {
                assertEquals("UP", app.ok("/actuator/health", null).path("status").asText());
                var docs = app.ok("/v3/api-docs", null);
                assertTrue(docs.has("openapi"));
                var paths = docs.required("paths");
                if (type == CheckoutApplication.class) {
                    assertTrue(paths.required("/api/checkout").has("post"));
                    assertTrue(paths.required("/api/orders/{id}").has("get"));
                    assertTrue(paths.required("/api/payments/webhook").has("post"));
                }
                assertTrue(app.db().queryForObject("select count(*) from flyway_schema_history", Integer.class) > 0);
                if (type == CatalogApplication.class) {
                    assertTrue(paths.required("/api/stores/{storeId}/products").has("get"));
                    assertEquals(401, app.call("/api/stores/s/products", null).statusCode());
                }
                if (type == InventoryApplication.class) {
                    assertTrue(paths.required("/api/cart/reserve").has("post"));
                    assertFalse(paths.has("/api/eval/setup"));
                    assertEquals(404, app.call("/api/eval/setup", "{}").statusCode());
                    assertEquals(401, app.call("/internal/reservations/x", null).statusCode());
                }
            }
        }
    }
}
