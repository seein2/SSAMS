package com.ssams.content.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class NoticeImageDeletionRepository {

    private final JdbcTemplate jdbcTemplate;

    public NoticeImageDeletionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void enqueue(String key) {
        jdbcTemplate.update("""
                INSERT IGNORE INTO notice_image_deletion (storage_key, created_at)
                VALUES (?, UTC_TIMESTAMP(6))
                """, key);
    }

    public List<String> findPending() {
        return jdbcTemplate.queryForList("""
                SELECT storage_key FROM notice_image_deletion
                ORDER BY created_at, storage_key LIMIT 100
                """, String.class);
    }

    public void complete(String key) {
        jdbcTemplate.update("DELETE FROM notice_image_deletion WHERE storage_key = ?", key);
    }
}
