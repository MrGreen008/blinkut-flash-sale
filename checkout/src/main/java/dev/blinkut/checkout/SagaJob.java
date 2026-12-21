package dev.blinkut.checkout;

import static dev.blinkut.checkout.Orders.Status.*;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

@Component
class SagaJob {
    private static final Logger log = LoggerFactory.getLogger(SagaJob.class);
    private final Orders orders;
    private final Partners partners;

    SagaJob(Orders orders, Partners partners) {
        this.orders = orders;
        this.partners = partners;
    }

    @Scheduled(fixedDelay = 100)
    void recover() {
        for (var work : orders.claim()) {
            try {
                process(work);
            } catch (RestClientException e) {
                log.warn("Will retry order={} status={} cause={}", work.id(), work.status(), e.getMessage());
            }
        }
    }

    void process(Orders.Work work) {
        switch (work.status()) {
            case PENDING -> {
                if (work.timedOut()) {
                    orders.payment(work.id(), false);
                } else {
                    partners.charge(work.id());
                    orders.sent(work.id());
                }
            }
            case CONFIRMING -> {
                var result = partners.transition(work, "confirm");
                orders.advance(work, result == Partners.Hold.CONFIRMED ? CONFIRMED : CANCELLING);
            }
            case CANCELLING -> {
                var result = partners.transition(work, "release");
                if (result == Partners.Hold.CONFIRMED) {
                    // A committed sale must never be refunded by a stale release.
                    orders.advance(work, CONFIRMED);
                } else {
                    partners.cancel(work.id());
                    orders.advance(work, FAILED);
                }
            }
            default -> throw new IllegalStateException("Terminal order claimed");
        }
    }
}
