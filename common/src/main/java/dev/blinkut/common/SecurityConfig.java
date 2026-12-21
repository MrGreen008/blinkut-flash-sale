package dev.blinkut.common;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@Import(SafeDataErrors.class)
public class SecurityConfig {
    public static final String ISSUER = "blinkut";

    @Bean
    org.springframework.boot.web.servlet.FilterRegistrationBean<CorrelationFilter> correlationFilter() {
        var bean = new org.springframework.boot.web.servlet.FilterRegistrationBean<>(new CorrelationFilter());
        bean.setOrder(org.springframework.core.Ordered.HIGHEST_PRECEDENCE);
        return bean;
    }

    @Bean
    OpenAPI contracts() {
        return new OpenAPI().schemaRequirement("client", bearer("JWT"))
                .schemaRequirement("service", bearer("opaque"));
    }

    private SecurityScheme bearer(String format) {
        return new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat(format);
    }

    @Bean
    @ConditionalOnProperty("auth.jwt")
    SecretKey clientKey(@Value("${auth.jwt}") String secret) {
        if (secret.getBytes(UTF_8).length < 32) throw new IllegalArgumentException("JWT_SECRET too short");
        return new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256");
    }

    @Bean
    @Order(1)
    @ConditionalOnProperty("auth.internal")
    SecurityFilterChain service(HttpSecurity http, @Value("${auth.internal}") String token) throws Exception {
        if (token.length() < 32) throw new IllegalArgumentException("INTERNAL_TOKEN too short");
        return stateless(http).securityMatcher("/internal/**")
                .authorizeHttpRequests(rules -> rules.anyRequest().authenticated())
                .oauth2ResourceServer(server -> server.opaqueToken(opaque -> opaque.introspector(candidate -> {
                    if (!MessageDigest.isEqual(token.getBytes(UTF_8), candidate.getBytes(UTF_8))) {
                        throw new BadOpaqueTokenException("Invalid service token");
                    }
                    return new DefaultOAuth2AuthenticatedPrincipal("checkout", Map.of("sub", "checkout"), List.of());
                }))).build();
    }

    @Bean
    @Order(2)
    @ConditionalOnProperty("auth.jwt")
    SecurityFilterChain clients(HttpSecurity http, SecretKey key) throws Exception {
        var decoder = NimbusJwtDecoder.withSecretKey(key).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
        return stateless(http).securityMatcher("/api/cart/**", "/api/orders/**", "/api/checkout", "/api/stores/**")
                .authorizeHttpRequests(rules -> rules.anyRequest().authenticated())
                .oauth2ResourceServer(server -> server.jwt(jwt -> jwt.decoder(decoder))).build();
    }

    @Bean
    SecurityFilterChain defaults(HttpSecurity http) throws Exception {
        return stateless(http).authorizeHttpRequests(rules -> rules
                .requestMatchers("/actuator/health", "/actuator/prometheus", "/v3/api-docs/**",
                        "/api/eval/setup", "/api/payments/webhook", "/error").permitAll()
                .anyRequest().denyAll()).build();
    }

    private HttpSecurity stateless(HttpSecurity http) throws Exception {
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
    }
}
