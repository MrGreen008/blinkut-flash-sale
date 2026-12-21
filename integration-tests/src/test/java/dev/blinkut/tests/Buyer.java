package dev.blinkut.tests;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import static dev.blinkut.tests.Cluster.*;

record Buyer(String id, String token, String product) {
    static Buyer seed(App inventory, int stock) throws Exception {
        String product = UUID.randomUUID().toString();
        return setup(inventory, product, stock);
    }

    static Buyer setup(App inventory, String product, int stock) throws Exception {
        JsonNode users = inventory.ok("/api/eval/setup", """
                {"store_id":"s","product_id":"%s","stock":%d,"users":2}
                """.formatted(product, stock)).required("users");
        org.junit.jupiter.api.Assertions.assertEquals(2, users.size());
        return new Buyer(users.get(0).required("id").asText(), "Bearer " + users.get(0).required("token").asText(), product);
    }

    String body(int qty) {
        return """
                {"store_id":"s","product_id":"%s","qty":%d}
                """.formatted(product, qty);
    }

    String reserve(App inventory) throws Exception {
        return inventory.ok("/api/cart/reserve", body(1), "Authorization", token).required("reservation_id").asText();
    }

    int available(App inventory) {
        return inventory.db().queryForObject("SELECT available FROM stock WHERE product_id=?", Integer.class, product);
    }
}
