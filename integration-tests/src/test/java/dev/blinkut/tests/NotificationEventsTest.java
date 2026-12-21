package dev.blinkut.tests;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import dev.blinkut.common.EventEnvelope;
import dev.blinkut.notification.NotificationApplication;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.redpanda.RedpandaContainer;
import org.testcontainers.utility.DockerImageName;

class NotificationEventsTest extends Cluster {
    @Container
    static final RedpandaContainer BROKER = new RedpandaContainer(
            DockerImageName.parse("docker.redpanda.com/redpandadata/redpanda:v24.3.9"));

    private App worker() {
        return start(NotificationApplication.class, "notification", "--EVENTS_ENABLED=true",
                "--BROKER_URL=" + BROKER.getBootstrapServers());
    }

    @Test
    void restartAndDuplicateEventsProduceOneLogicalNotificationPerOrder() throws Exception {
        String topic = EventEnvelope.topic("checkout");
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", BROKER.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(topic, 3, (short)1))).all().get(20, TimeUnit.SECONDS);
        }
        try (var producer = new KafkaProducer<String,String>(Map.of(
                "bootstrap.servers", BROKER.getBootstrapServers(), "key.serializer", StringSerializer.class,
                "value.serializer", StringSerializer.class))) {
            var confirmed = message("CONFIRMED");
            var failed = message("FAILED");
            try (App app = worker()) {
                producer.send(new ProducerRecord<>(topic, confirmed.get("aggregate_key").asText(), confirmed.toString())).get();
                await().atMost(15, TimeUnit.SECONDS).until(() -> app.db().queryForObject(
                        "SELECT count(*) FROM notifications WHERE status='CONFIRMED'", Integer.class) == 1);
            }
            producer.send(new ProducerRecord<>(topic, confirmed.get("aggregate_key").asText(), confirmed.toString())).get();
            producer.send(new ProducerRecord<>(topic, failed.get("aggregate_key").asText(), failed.toString())).get();
            try (App app = worker()) {
                await().atMost(15, TimeUnit.SECONDS).until(() -> app.db().queryForObject(
                        "SELECT count(*) FROM notifications WHERE status='FAILED'", Integer.class) == 1);
                assertEquals(2, app.db().queryForObject("SELECT count(*) FROM notifications", Integer.class));
                assertEquals(2, app.db().queryForObject("SELECT count(*) FROM processed_events", Integer.class));
            }
        }
    }

    private com.fasterxml.jackson.databind.node.ObjectNode message(String status) {
        String id = UUID.randomUUID().toString();
        var event = JSON.createObjectNode().put("event_id", UUID.randomUUID().toString()).put("producer", "checkout")
                .put("event_type", "ORDER_" + status).put("schema_version", 1).put("aggregate_key", id)
                .put("version", 3).put("occurred_at", java.time.Instant.now().toString())
                .put("correlation_id", UUID.randomUUID().toString());
        event.putObject("payload").put("id", id).put("status", status);
        return event;
    }
}
