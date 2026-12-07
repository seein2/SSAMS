package com.ssams.analytics.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public class PageViewRepository {

    private final JdbcTemplate jdbcTemplate;

    public PageViewRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<VisitActivity> findLatestVisitActivity(long userId) {
        return jdbcTemplate.query("""
                SELECT visit_no, viewed_at
                FROM page_view
                WHERE user_id = ?
                ORDER BY visit_no DESC, viewed_at DESC
                LIMIT 1
                """, (rs, rowNum) -> new VisitActivity(
                rs.getLong("visit_no"),
                rs.getObject("viewed_at", LocalDateTime.class)
        ), userId).stream().findFirst();
    }

    public void insert(long userId, long visitNo, String screenCode, LocalDateTime viewedAt) {
        jdbcTemplate.update("""
                INSERT INTO page_view (user_id, visit_no, screen_code, viewed_at)
                VALUES (?, ?, ?, ?)
                """, userId, visitNo, screenCode, viewedAt);
    }

    public record VisitActivity(long visitNo, LocalDateTime viewedAt) {
    }
}
