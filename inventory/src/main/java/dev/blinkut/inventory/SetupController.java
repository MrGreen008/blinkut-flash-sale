package dev.blinkut.inventory;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import javax.crypto.SecretKey;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.web.bind.annotation.*;
import dev.blinkut.common.SecurityConfig;

@RestController
@ConditionalOnProperty(name = "EVAL_ENABLED", havingValue = "true")
class SetupController {
    private final Inventory inventory;
    private final JwtEncoder encoder;

    SetupController(Inventory inventory, SecretKey key) {
        this.inventory = inventory;
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
    }

    record Setup(@NotBlank @Size(max=128) String store_id, @NotBlank @Size(max=128) String product_id,
                 @NotNull @PositiveOrZero Integer stock, @NotNull @Min(1) @Max(100000) Integer users) {}
    record User(UUID id, String token) {}
    record Seeded(List<User> users) {}

    @PostMapping("/api/eval/setup")
    Seeded setup(@Valid @RequestBody Setup request) {
        inventory.seed(request.store_id(), request.product_id(), request.stock());
        return new Seeded(IntStream.range(0, request.users()).mapToObj(i -> user()).toList());
    }

    private User user() {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer(SecurityConfig.ISSUER).subject(id.toString())
                .issuedAt(now).expiresAt(now.plusSeconds(3600)).build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        return new User(id, encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue());
    }
}
