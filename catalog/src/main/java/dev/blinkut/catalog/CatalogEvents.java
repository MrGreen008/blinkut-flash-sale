package dev.blinkut.catalog;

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
class CatalogEvents {
    @Bean
    EventSubscriber inventoryEvents(@Value("${BROKER_URL:localhost:9092}") String broker,
                                    @Value("${CATALOG_GROUP:blinkut-catalog-v1}") String group,
                                    ObjectMapper json, Projection projection, MeterRegistry metrics, JdbcTemplate db) {
        return new EventSubscriber(broker, group, List.of(EventEnvelope.topic("inventory")), json, projection::apply, metrics, db);
    }
}
