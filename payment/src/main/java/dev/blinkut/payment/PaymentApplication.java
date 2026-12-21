package dev.blinkut.payment;

import dev.blinkut.common.SecurityConfig;
import dev.blinkut.common.OutboxConfig;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.PropertySource;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@Import({SecurityConfig.class, OutboxConfig.class})
@PropertySource("classpath:payment.properties")
@EnableScheduling
public class PaymentApplication {
    public static void main(String[] args) {
        SpringApplication.run(PaymentApplication.class, args);
    }
}
