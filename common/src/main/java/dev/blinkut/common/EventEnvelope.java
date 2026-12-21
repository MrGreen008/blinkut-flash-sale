package dev.blinkut.common;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;

public record EventEnvelope(UUID event_id, String producer, String event_type, int schema_version,
                            String aggregate_key, long version, Instant occurred_at, UUID correlation_id,
                            JsonNode payload) {
    public static String topic(String service) {
        return "blinkut." + service + ".v1";
    }
}
