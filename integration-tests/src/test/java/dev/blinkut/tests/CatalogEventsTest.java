package dev.blinkut.tests;

import static org.junit.jupiter.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import dev.blinkut.catalog.CatalogApplication;
import dev.blinkut.inventory.InventoryApplication;
import dev.blinkut.common.EventEnvelope;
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

class CatalogEventsTest extends Cluster {
    @Container
    static final RedpandaContainer BROKER = new RedpandaContainer(
            DockerImageName.parse("docker.redpanda.com/redpandadata/redpanda:v24.3.9"));

    private App catalog(String schema, String group) {
        return start(CatalogApplication.class, schema, "--EVENTS_ENABLED=true", "--CATALOG_GROUP=" + group,
                "--BROKER_URL=" + BROKER.getBootstrapServers());
    }

    @Test
    void snapshotsDeduplicateAndReplayWithoutInventory() throws Exception {
        String topic = EventEnvelope.topic("inventory");
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", BROKER.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(topic, 3, (short) 1))).all().get(20, TimeUnit.SECONDS);
        }
        Buyer buyer;
        String group = UUID.randomUUID().toString();
        try (App inventory = start(InventoryApplication.class, "inventory", "--EVAL_ENABLED=true",
                "--EVENTS_ENABLED=true", "--BROKER_URL=" + BROKER.getBootstrapServers())) {
            buyer = Buyer.seed(inventory, 2);
            try (App catalog = catalog("catalog", group)) {
                assertAvailable(catalog, buyer, 2);
                String hold = buyer.reserve(inventory);
                assertAvailable(catalog, buyer, 1);
                inventory.ok("/internal/reservations/" + hold + "/release?owner=" + buyer.id(), "",
                        "Authorization", "Bearer " + INTERNAL);
                assertAvailable(catalog, buyer, 2);
            }
            Buyer.setup(inventory, buyer.product(), 5);
            String expiring = buyer.reserve(inventory);
            inventory.db().update("UPDATE reservations SET expires_at=now() WHERE id=?::uuid", expiring);
            await().atMost(15, TimeUnit.SECONDS).until(() -> buyer.available(inventory) == 5);
            await().atMost(15, TimeUnit.SECONDS).until(() -> inventory.db().queryForObject(
                    "SELECT count(*) FROM outbox WHERE published_at IS NULL", Integer.class) == 0);
            // Inject a duplicate of the seed and an older full snapshot with a different event ID.
            var envelope = JSON.createObjectNode();
            var row = inventory.db().queryForMap("SELECT * FROM outbox WHERE version=1");
            envelope.put("event_id", row.get("event_id").toString());
            envelope.put("producer", "inventory");
            envelope.put("event_type", "STOCK_SEEDED");
            envelope.put("schema_version", 1);
            envelope.put("aggregate_key", row.get("aggregate_key").toString());
            envelope.put("version", 1);
            envelope.put("correlation_id", UUID.randomUUID().toString());
            envelope.put("occurred_at", java.time.Instant.now().toString());
            envelope.set("payload", JSON.readTree(row.get("payload").toString()));
            try (var producer = new KafkaProducer<String,String>(Map.of(
                     "bootstrap.servers", BROKER.getBootstrapServers(), "key.serializer", StringSerializer.class,
                     "value.serializer", StringSerializer.class))) {
                producer.send(new ProducerRecord<>(topic, envelope.get("aggregate_key").asText(), envelope.toString())).get();
                envelope.put("event_id", UUID.randomUUID().toString());
                producer.send(new ProducerRecord<>(topic, envelope.get("aggregate_key").asText(), envelope.toString())).get();
            }
        }
        try (App catalog = catalog("catalog", group)) {
            assertAvailable(catalog, buyer, 5);
            await().atMost(15, TimeUnit.SECONDS).until(() -> catalog.db().queryForObject(
                    "SELECT count(*) FROM processed_events", Integer.class) == 7);
            assertEquals(6L, catalog.db().queryForObject("SELECT version FROM products", Long.class));
            assertAvailable(catalog, buyer, 5);
        }
        try (App replay = catalog("replayed", UUID.randomUUID().toString())) {
            assertAvailable(replay, buyer, 5);
            await().atMost(15, TimeUnit.SECONDS).until(() -> replay.db().queryForObject(
                    "SELECT count(*) FROM processed_events", Integer.class) == 7);
            assertEquals(6L, replay.db().queryForObject("SELECT version FROM products", Long.class));
        }
    }

    private void assertAvailable(App catalog, Buyer buyer, int available) {
        await().atMost(15, TimeUnit.SECONDS).untilAsserted(() -> assertEquals(available,
                catalog.ok("/api/stores/s/products", null, "Authorization", buyer.token()).path(0).path("available").asInt(-1)));
    }
}
