package dev.blinkut.inventory;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class ExpiryJob {
    private final Inventory inventory;

    ExpiryJob(Inventory inventory) {
        this.inventory = inventory;
    }

    @Scheduled(fixedDelayString = "${EXPIRY_POLL_MS:500}")
    void sweep() {
        for (var due : inventory.due()) {
            inventory.transition(due.id(), due.owner(), Inventory.Action.CHECK);
        }
    }
}
