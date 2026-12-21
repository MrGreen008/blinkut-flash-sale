package dev.blinkut.common;

import java.util.Map;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name = "EVENTS_ENABLED", havingValue = "true")
public class OutboxConfig {
    @Bean(destroyMethod = "close")
    KafkaProducer<String, String> eventProducer(@Value("${BROKER_URL:localhost:9092}") String broker) {
        return new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, broker,
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.ACKS_CONFIG, "all",
                ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true,
                ProducerConfig.MAX_BLOCK_MS_CONFIG, 2000,
                ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 2000,
                ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 4000));
    }

    @Bean
    OutboxPublisher outboxPublisher(org.springframework.jdbc.core.JdbcTemplate db,
            org.springframework.transaction.PlatformTransactionManager tx, KafkaProducer<String, String> producer,
            com.fasterxml.jackson.databind.ObjectMapper json, io.micrometer.core.instrument.MeterRegistry metrics,
            @Value("${spring.application.name}") String service,
            @Value("${OUTBOX_RETRY_MS:1000}") long retryMs) {
        return new OutboxPublisher(db, tx, producer, json, metrics, service, retryMs);
    }
}
