package dev.blinkut.checkout;

import dev.blinkut.common.SecurityConfig;
import dev.blinkut.common.OutboxConfig;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.PropertySource;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@Import({SecurityConfig.class, OutboxConfig.class})
@PropertySource("classpath:checkout.properties")
@EnableScheduling
public class CheckoutApplication {
    public static void main(String[] args) {
        SpringApplication.run(CheckoutApplication.class, args);
    }
}
