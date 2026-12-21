package dev.blinkut.inventory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

class InventoryTest {
    @Test
    void invalidInputsNeverReachStorage() {
        var db = mock(JdbcTemplate.class);
        assertThrows(IllegalArgumentException.class, () -> new Inventory(db, 0));
        var inventory = new Inventory(db, 30);
        for (int qty : new int[]{0, -1, Integer.MIN_VALUE}) {
            assertThrows(ResponseStatusException.class, () -> inventory.reserve(UUID.randomUUID(), "s", "p", qty, null));
        }
        verifyNoInteractions(db);
    }
}
