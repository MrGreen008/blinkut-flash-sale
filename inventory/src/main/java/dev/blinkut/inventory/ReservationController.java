package dev.blinkut.inventory;

import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
class ReservationController {
    private final Inventory inventory;

    private final Admission admission;
    private final io.micrometer.core.instrument.MeterRegistry metrics;

    ReservationController(Inventory inventory, Admission admission, io.micrometer.core.instrument.MeterRegistry metrics) {
        this.inventory = inventory;
        this.admission = admission;
        this.metrics = metrics;
    }

    record Request(@NotBlank @Size(max=128) String store_id, @NotBlank @Size(max=128) String product_id,
                   @NotNull @Positive Integer qty) {}
    record Reserved(UUID reservation_id) {}
    record State(Inventory.Status status) {}

    @SecurityRequirement(name = "client")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "Insufficient stock or conflicting key")
    @ApiResponse(responseCode = "429", description = "Admission rejected; retry after Retry-After seconds")
    @PostMapping("/api/cart/reserve")
    Reserved reserve(Principal principal, @Valid @RequestBody Request request,
                     @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        UUID owner = UUID.fromString(principal.getName());
        try (var permit = admission.enter(owner, request.store_id(), request.product_id())) {
            var reservation = new Reserved(inventory.reserve(owner, request.store_id(), request.product_id(), request.qty(), key));
            metrics.counter("blinkut.reservation.requests", "outcome", "success").increment();
            return reservation;
        } catch (org.springframework.web.server.ResponseStatusException e) {
            String outcome = e.getStatusCode().value() == 409 ? "sold_out" : "rejected";
            metrics.counter("blinkut.reservation.requests", "outcome", outcome).increment();
            throw e;
        } catch (RuntimeException e) {
            metrics.counter("blinkut.reservation.requests", "outcome", "error").increment();
            throw e;
        }
    }

    @SecurityRequirement(name = "service")
    @GetMapping("/internal/reservations/{id}")
    State check(@PathVariable UUID id, @RequestParam UUID owner) {
        return new State(inventory.transition(id, owner, Inventory.Action.CHECK));
    }

    @SecurityRequirement(name = "service")
    @PostMapping("/internal/reservations/{id}/confirm")
    State confirm(@PathVariable UUID id, @RequestParam UUID owner) {
        return new State(inventory.transition(id, owner, Inventory.Action.CONFIRM));
    }

    @SecurityRequirement(name = "service")
    @PostMapping("/internal/reservations/{id}/release")
    State release(@PathVariable UUID id, @RequestParam UUID owner) {
        return new State(inventory.transition(id, owner, Inventory.Action.RELEASE));
    }
}
