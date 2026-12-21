package dev.blinkut.checkout;

import static org.springframework.http.HttpStatus.*;

import dev.blinkut.common.HttpClients;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Component
class Partners {
    private final RestClient inventory;
    private final RestClient payment;

    Partners(@Value("${INVENTORY_URL:http://localhost:8082}") String inventoryUrl,
             @Value("${PAYMENT_URL:http://localhost:8084}") String paymentUrl,
             @Value("${auth.internal}") String token) {
        this.inventory = HttpClients.at(inventoryUrl).defaultHeaders(h -> h.setBearerAuth(token)).build();
        this.payment = HttpClients.at(paymentUrl).defaultHeaders(h -> h.setBearerAuth(token)).build();
    }

    enum Hold { ACTIVE, EXPIRED, RELEASED, CONFIRMED }
    record State(Hold status) {}

    Hold check(UUID reservation, UUID owner) {
        try {
            return inventory.get().uri("/internal/reservations/{id}?owner={owner}", reservation, owner)
                    .retrieve().body(State.class).status();
        } catch (HttpClientErrorException.NotFound e) {
            throw new ResponseStatusException(NOT_FOUND);
        } catch (RestClientException e) {
            throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        }
    }

    Hold transition(Orders.Work work, String action) {
        return inventory.post().uri("/internal/reservations/{id}/{action}?owner={owner}",
                        work.reservation(), action, work.owner())
                .retrieve().body(State.class).status();
    }

    void charge(UUID order) {
        payment.post().uri("/internal/charges/{id}", order).retrieve().toBodilessEntity();
    }

    void cancel(UUID order) {
        payment.post().uri("/internal/charges/{id}/cancel", order).retrieve().toBodilessEntity();
    }
}
