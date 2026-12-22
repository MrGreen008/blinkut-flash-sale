package dev.blinkut.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.blinkut.common.EventEnvelope;
import dev.blinkut.common.EventSubscriber;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration
@ConditionalOnProperty(name = "EVENTS_ENABLED", havingValue = "true")
class NotificationEvents {
    @Bean
    EventSubscriber orderEvents(@Value("${BROKER_URL:localhost:9092}") String broker,
                                ObjectMapper json, Notifications notifications, MeterRegistry metrics, JdbcTemplate db) {
        return new EventSubscriber(broker, "blinkut-notifications-v1", List.of(EventEnvelope.topic("checkout")),
                json, notifications::process, metrics, db);
    }
}
