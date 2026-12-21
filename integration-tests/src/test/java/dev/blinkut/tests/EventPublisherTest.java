package dev.blinkut.tests;

import static org.junit.jupiter.api.Assertions.*;
import static org.awaitility.Awaitility.await;

import dev.blinkut.common.EventEnvelope;
import dev.blinkut.inventory.InventoryApplication;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.redpanda.RedpandaContainer;
import org.testcontainers.utility.DockerImageName;

class EventPublisherTest extends Cluster {
    @Container
    static final RedpandaContainer BROKER = new RedpandaContainer(
            DockerImageName.parse("docker.redpanda.com/redpandadata/redpanda:v24.3.9"));

    @Test
    void outageAndRestartPreserveOrderedCommittedEvents() throws Exception {
        String topic = EventEnvelope.topic("inventory");
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", BROKER.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(topic, 3, (short) 1))).all().get(20, TimeUnit.SECONDS);
        }
        Buyer buyer;
        try (App app = start(InventoryApplication.class, "inventory", "--EVAL_ENABLED=true",
                "--EVENTS_ENABLED=true", "--BROKER_URL=localhost:1", "--OUTBOX_RETRY_MS=200")) {
            buyer = Buyer.seed(app, 4);
            buyer.reserve(app);
            await().atMost(15, TimeUnit.SECONDS).until(() -> app.db().queryForObject(
                    "SELECT count(*) FROM outbox WHERE attempts>0 AND published_at IS NULL", Integer.class) > 0);
            app.db().execute("ALTER TABLE outbox ADD CONSTRAINT reject_test CHECK(event_type <> 'RESERVED') NOT VALID");
            try {
                assertEquals(500, app.call("/api/cart/reserve", buyer.body(1), "Authorization", buyer.token()).statusCode());
            } finally {
                app.db().execute("ALTER TABLE outbox DROP CONSTRAINT reject_test");
            }
            assertEquals(2, app.db().queryForObject("SELECT count(*) FROM outbox", Integer.class));
            assertEquals(3, buyer.available(app));
        }
        try (App app = start(InventoryApplication.class, "inventory", "--EVAL_ENABLED=true",
                "--EVENTS_ENABLED=true", "--BROKER_URL=" + BROKER.getBootstrapServers(), "--OUTBOX_RETRY_MS=200");
             KafkaConsumer<String,String> reader = new KafkaConsumer<>(Map.of(
                     "bootstrap.servers", BROKER.getBootstrapServers(), "group.id", UUID.randomUUID().toString(),
                     "auto.offset.reset", "earliest", "key.deserializer", StringDeserializer.class,
                     "value.deserializer", StringDeserializer.class))) {
            String reservation = buyer.reserve(app);
            app.ok("/internal/reservations/" + reservation + "/release?owner=" + buyer.id(), "",
                    "Authorization", "Bearer " + INTERNAL);
            await().atMost(20, TimeUnit.SECONDS).until(() -> app.db().queryForObject(
                    "SELECT count(*) FROM outbox WHERE published_at IS NULL", Integer.class) == 0);
            reader.subscribe(List.of(topic));
            var versions = new ArrayList<Long>();
            var partitions = new HashSet<Integer>();
            long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
            while (versions.size() < 4 && System.nanoTime() < deadline) {
                for (var record : reader.poll(Duration.ofMillis(300))) {
                    var event = JSON.readTree(record.value());
                    versions.add(event.required("version").asLong());
                    partitions.add(record.partition());
                    assertEquals(record.key(), event.required("aggregate_key").asText());
                    assertTrue(event.hasNonNull("event_id"));
                    assertTrue(event.hasNonNull("correlation_id"));
                    assertEquals(1, event.required("schema_version").asInt());
                }
            }
            assertEquals(List.of(1L, 2L, 3L, 4L), versions);
            assertEquals(1, partitions.size());

            BROKER.getDockerClient().pauseContainerCmd(BROKER.getContainerId()).exec();
            try {
                buyer.reserve(app);
                await().atMost(20, TimeUnit.SECONDS).until(() -> app.db().queryForObject(
                        "SELECT count(*) FROM outbox WHERE version=5 AND published_at IS NULL AND attempts>0",
                        Integer.class) == 1);
            } finally {
                BROKER.getDockerClient().unpauseContainerCmd(BROKER.getContainerId()).exec();
            }
            await().atMost(40, TimeUnit.SECONDS).until(() -> app.db().queryForObject(
                    "SELECT count(*) FROM outbox WHERE version=5 AND published_at IS NOT NULL",
                    Integer.class) == 1);
        }
    }
}
