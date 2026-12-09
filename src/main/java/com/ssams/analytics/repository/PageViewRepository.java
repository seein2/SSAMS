package com.ssams.analytics.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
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

    public List<ParentVisits> findParentVisits(LocalDateTime from, LocalDateTime until) {
        return jdbcTemplate.query("""
                SELECT u.id, u.name, COALESCE(v.visit_count, 0) AS visit_count
                FROM app_user u
                LEFT JOIN (
                    SELECT user_id, COUNT(DISTINCT visit_no) AS visit_count
                    FROM page_view
                    WHERE viewed_at >= ? AND viewed_at < ?
                    GROUP BY user_id
                ) v ON v.user_id = u.id
                WHERE u.role = 'PARENT' AND u.created_at < ?
                ORDER BY visit_count DESC, u.name, u.id
                """, (rs, rowNum) -> new ParentVisits(
                rs.getLong("id"), rs.getString("name"), rs.getLong("visit_count")
        ), from, until, until);
    }

    public List<ParentScreenViews> findParentScreenViews(LocalDateTime from, LocalDateTime until) {
        return jdbcTemplate.query("""
                SELECT p.user_id, p.screen_code, COUNT(*) AS view_count
                FROM page_view p
                JOIN app_user u ON u.id = p.user_id
                WHERE p.viewed_at >= ? AND p.viewed_at < ?
                  AND u.role = 'PARENT' AND u.created_at < ?
                GROUP BY p.user_id, p.screen_code
                ORDER BY p.user_id,
                    CASE p.screen_code
                        WHEN 'parent_home' THEN 1
                        WHEN 'parent_schedule' THEN 2
                        WHEN 'parent_records' THEN 3
                        WHEN 'parent_notices' THEN 4
                        WHEN 'parent_notice_detail' THEN 5
                        WHEN 'parent_settings' THEN 6
                        ELSE 7
                    END,
                    p.screen_code
                """, (rs, rowNum) -> new ParentScreenViews(
                rs.getLong("user_id"), rs.getString("screen_code"), rs.getLong("view_count")
        ), from, until, until);
    }

    public record VisitActivity(long visitNo, LocalDateTime viewedAt) {
    }

    public record ParentVisits(long userId, String name, long visits) {
    }

    public record ParentScreenViews(long userId, String screenCode, long views) {
    }
}
