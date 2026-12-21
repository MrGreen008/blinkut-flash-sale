package dev.blinkut.payment;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@SecurityRequirement(name = "service")
@RequestMapping("/internal/charges/{order}")
class ChargeController {
    private final Charges charges;

    ChargeController(Charges charges) {
        this.charges = charges;
    }

    @PostMapping
    void charge(@PathVariable UUID order) {
        charges.charge(order);
    }

    @PostMapping("/cancel")
    void cancel(@PathVariable UUID order) {
        charges.cancel(order);
    }
}
