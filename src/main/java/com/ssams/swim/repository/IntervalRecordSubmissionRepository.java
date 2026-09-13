package com.ssams.swim.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** Serializes retries of one timer session within the transaction saving every student result. */
@Repository
public class IntervalRecordSubmissionRepository {

    private final JdbcTemplate jdbcTemplate;

    public IntervalRecordSubmissionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Receipt claim(String token, long actorId, String payloadHash, Instant createdAt) {
        // The upsert waits for an in-flight request with this token. Do not infer
        // ownership from the affected-row count, which depends on JDBC settings.
        jdbcTemplate.update("""
                INSERT INTO interval_record_submission (token, actor_id, payload_hash, completed, created_at)
                VALUES (?, ?, ?, FALSE, ?)
                ON DUPLICATE KEY UPDATE token = token
                """, token, actorId, payloadHash, LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC));
        return jdbcTemplate.queryForObject("""
                SELECT actor_id, payload_hash, completed
                FROM interval_record_submission WHERE token = ? FOR UPDATE
                """, (row, index) -> new Receipt(row.getLong("actor_id"),
                row.getString("payload_hash"), row.getBoolean("completed")), token);
    }

    public void complete(String token) {
        jdbcTemplate.update("UPDATE interval_record_submission SET completed = TRUE WHERE token = ?", token);
    }

    public record Receipt(long actorId, String payloadHash, boolean completed) {
        @Override
        public String toString() { return "IntervalRecordSubmissionReceipt{request=[REDACTED]}"; }
    }
}
