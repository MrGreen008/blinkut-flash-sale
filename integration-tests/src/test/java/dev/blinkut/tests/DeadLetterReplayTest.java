package dev.blinkut.tests;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

import dev.blinkut.catalog.CatalogApplication;
import dev.blinkut.common.EventEnvelope;
import dev.blinkut.inventory.InventoryApplication;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.redpanda.RedpandaContainer;
import org.testcontainers.utility.DockerImageName;

class DeadLetterReplayTest extends Cluster {
    @Container
    static final RedpandaContainer BROKER = new RedpandaContainer(
            DockerImageName.parse("docker.redpanda.com/redpandadata/redpanda:v24.3.9"));

    @Test
    void quarantineBlocksLaterSnapshotsUntilInPlaceReplay() throws Exception {
        String topic = EventEnvelope.topic("inventory");
        String group = "catalog-dlq-test";
        String broker = BROKER.getBootstrapServers();
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", broker));
             var producer = new KafkaProducer<String,String>(Map.of("bootstrap.servers", broker,
                     "key.serializer", StringSerializer.class, "value.serializer", StringSerializer.class));
             App inventory = start(InventoryApplication.class, "inventory", "--EVAL_ENABLED=true")) {
            admin.createTopics(List.of(new NewTopic(topic, 3, (short) 1))).all().get(20, TimeUnit.SECONDS);
            Buyer buyer = Buyer.seed(inventory, 2);
            String key = JSON.createArrayNode().add("s").add(buyer.product()).toString();
            String first = envelope(key, buyer.product(), 1, 2, UUID.randomUUID().toString());
            String eventId = UUID.randomUUID().toString();
            String bad = envelope(key, buyer.product(), 2, -1, eventId);
            String later = envelope(key, buyer.product(), 3, 0, UUID.randomUUID().toString());
            producer.send(new ProducerRecord<>(topic, key, first)).get();
            var failed = producer.send(new ProducerRecord<>(topic, key, bad)).get();
            producer.send(new ProducerRecord<>(topic, key, later)).get();

            try (App catalog = start(CatalogApplication.class, "catalog", "--EVENTS_ENABLED=true",
                    "--CATALOG_GROUP=" + group, "--BROKER_URL=" + broker)) {
                await().atMost(30, TimeUnit.SECONDS).untilAsserted(() -> assertEquals(3,
                        catalog.db().queryForObject("SELECT coalesce(max(attempts),0) FROM consumer_dead_letters", Integer.class)));
                var letter = catalog.db().queryForMap("SELECT * FROM consumer_dead_letters");
                assertEquals(bad, letter.get("original_value"));
                assertEquals(eventId, letter.get("event_id"));
                assertEquals(topic, letter.get("source_topic"));
                assertEquals(failed.partition(), letter.get("source_partition"));
                assertEquals(failed.offset(), letter.get("source_offset"));
                assertEquals("IllegalArgumentException", letter.get("failure_type"));
                assertEquals(1L, catalog.db().queryForObject("SELECT version FROM products", Long.class));
                var offset = admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata().get()
                        .get(new TopicPartition(topic, failed.partition()));
                assertTrue(offset == null || offset.offset() <= failed.offset());

                // The operator repairs the original snapshot from authoritative data, without moving the source offset.
                var repaired = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(bad);
                ((com.fasterxml.jackson.databind.node.ObjectNode) repaired.get("payload")).put("available", 1);
                String replacement = repaired.toString();
                catalog.db().update("UPDATE consumer_dead_letters SET replay_value=? WHERE event_id=?", replacement, eventId);
                await().atMost(30, TimeUnit.SECONDS).untilAsserted(() -> {
                    assertEquals(3L, catalog.db().queryForObject("SELECT version FROM products", Long.class));
                    assertEquals(0, catalog.db().queryForObject("SELECT available FROM products", Integer.class));
                    assertEquals(1, catalog.db().queryForObject("SELECT count(*) FROM consumer_dead_letters WHERE resolved_at IS NOT NULL", Integer.class));
                    assertEquals(3, catalog.db().queryForObject("SELECT count(*) FROM processed_events", Integer.class));
                });
                var duplicate = producer.send(new ProducerRecord<>(topic, key, replacement)).get();
                await().atMost(20, TimeUnit.SECONDS).untilAsserted(() -> {
                    var progress = admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata().get()
                            .get(new TopicPartition(topic, duplicate.partition()));
                    assertTrue(progress != null && progress.offset() > duplicate.offset());
                });
                assertEquals(3, catalog.db().queryForObject("SELECT count(*) FROM processed_events", Integer.class));
                assertEquals(0, catalog.db().queryForObject("SELECT available FROM products", Integer.class));
            }
        }
    }

    private String envelope(String key, String product, long version, int availability, String id) {
        var event = JSON.createObjectNode().put("event_id", id).put("producer", "inventory")
                .put("event_type", "RESERVED").put("schema_version", 1).put("aggregate_key", key)
                .put("version", version).put("occurred_at", Instant.now().toString())
                .put("correlation_id", UUID.randomUUID().toString());
        event.putObject("payload").put("store_id", "s").put("product_id", product).put("available", availability);
        return event.toString();
    }
}
