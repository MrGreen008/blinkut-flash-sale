package dev.blinkut.checkout;

import static org.springframework.http.HttpStatus.*;

import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.security.Principal;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@SecurityRequirement(name = "client")
class OrderController {
    private final Orders orders;
    private final Partners partners;

    OrderController(Orders orders, Partners partners) {
        this.orders = orders;
        this.partners = partners;
    }

    record Request(@NotNull UUID reservation_id) {}

    @PostMapping("/api/checkout")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "Expired, already used, or conflicting idempotency key")
    Orders.Order checkout(Principal principal, @RequestHeader("Idempotency-Key") String key,
                          @Valid @RequestBody Request request) {
        if (key.isBlank() || key.length() > 128) throw new ResponseStatusException(BAD_REQUEST);
        UUID owner = UUID.fromString(principal.getName());
        UUID reservation = request.reservation_id();
        var replay = orders.replay(owner, key, reservation);
        if (replay.isPresent()) return replay.get();
        if (partners.check(reservation, owner) != Partners.Hold.ACTIVE) {
            // A simultaneous first request may have finished while we were checking the hold.
            return orders.replay(owner, key, reservation).orElseThrow(() -> new ResponseStatusException(CONFLICT));
        }
        return orders.create(owner, key, reservation);
    }

    @GetMapping("/api/orders/{id}")
    Orders.Order get(Principal principal, @PathVariable UUID id) {
        return orders.find(UUID.fromString(principal.getName()), id);
    }
}
