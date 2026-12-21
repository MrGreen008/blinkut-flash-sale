package dev.blinkut.checkout;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.blinkut.common.WebhookSignature;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class WebhookController {
    private final WebhookSignature signature;
    private final ObjectMapper json;
    private final Orders orders;

    WebhookController(@Value("${payment.secret}") String secret, ObjectMapper json, Orders orders) {
        this.signature = new WebhookSignature(secret);
        this.json = json;
        this.orders = orders;
    }

    enum Result { SUCCEEDED, FAILED }
    record Callback(@NotNull UUID order_id, @NotNull Result status) {}

    @Operation(description = "X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256 of timestamp, dot and raw body>",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = Callback.class))))
    @PostMapping("/api/payments/webhook")
    void webhook(@RequestHeader(name = "X-Signature", required = false) String header, @RequestBody byte[] body) {
        if (!signature.verify(header, body)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        Callback callback;
        try {
            callback = json.readValue(body, Callback.class);
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        if (callback == null || callback.order_id() == null || callback.status() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        orders.payment(callback.order_id(), callback.status() == Result.SUCCEEDED);
    }
}
