package dev.blinkut.payment;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.blinkut.common.HttpClients;
import dev.blinkut.common.WebhookSignature;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class WebhookJob {
    private static final Logger log = LoggerFactory.getLogger(WebhookJob.class);
    private final Charges charges;
    private final ObjectMapper json;
    private final RestClient checkout;
    private final WebhookSignature signature;

    WebhookJob(Charges charges, ObjectMapper json, @Value("${CHECKOUT_URL:http://localhost:8083}") String url,
               @Value("${payment.secret}") String secret) {
        this.charges = charges;
        this.json = json;
        this.checkout = HttpClients.at(url).build();
        this.signature = new WebhookSignature(secret);
    }

    @Scheduled(fixedDelay = 150)
    void deliver() {
        for (var callback : charges.claim()) {
            try {
                byte[] body = json.writeValueAsBytes(callback);
                checkout.post().uri("/api/payments/webhook").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature.sign(Instant.now().getEpochSecond(), body))
                        .body(body).retrieve().toBodilessEntity();
                charges.delivered(callback.order_id());
            } catch (JsonProcessingException | RestClientException e) {
                log.warn("Will retry callback order={} cause={}", callback.order_id(), e.getMessage());
            }
        }
    }
}
