package dev.blinkut.common;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.JdbcTemplate;

/** Durable, owner-local quarantine. The original broker offset remains unacknowledged until repaired. */
final class DeadLetters {
    static final int MAX_ATTEMPTS = 3;
    private final JdbcTemplate db;
    private final String group;

    DeadLetters(JdbcTemplate db, String group) {
        this.db = db;
        this.group = group;
    }

    record Entry(int attempts, String replayValue) {}

    Entry find(ConsumerRecord<String,String> record) {
        return db.query("""
                SELECT attempts,replay_value FROM consumer_dead_letters
                WHERE consumer_group=? AND source_topic=? AND source_partition=? AND source_offset=?
                """, (rs, row) -> new Entry(rs.getInt(1), rs.getString(2)),
                group, record.topic(), record.partition(), record.offset()).stream().findFirst().orElse(null);
    }

    int failed(ConsumerRecord<String,String> record, String eventId, Exception error, boolean replay) {
        return db.queryForObject("""
                INSERT INTO consumer_dead_letters(consumer_group,source_topic,source_partition,source_offset,
                    original_key,original_value,event_id,failure_type,attempts)
                VALUES (?,?,?,?,?,?,?,?,1)
                ON CONFLICT (consumer_group,source_topic,source_partition,source_offset) DO UPDATE
                SET attempts=LEAST(consumer_dead_letters.attempts+1,?), failure_type=excluded.failure_type,
                    last_failed_at=clock_timestamp(),
                    replay_value=CASE WHEN ? THEN NULL ELSE consumer_dead_letters.replay_value END,
                    resolved_at=NULL
                RETURNING attempts
                """, Integer.class, group, record.topic(), record.partition(), record.offset(),
                record.key(), record.value(), eventId, error.getClass().getSimpleName(), MAX_ATTEMPTS, replay);
    }

    void resolved(ConsumerRecord<String,String> record) {
        db.update("""
                UPDATE consumer_dead_letters SET resolved_at=COALESCE(resolved_at,clock_timestamp())
                WHERE consumer_group=? AND source_topic=? AND source_partition=? AND source_offset=?
                """, group, record.topic(), record.partition(), record.offset());
    }
}
