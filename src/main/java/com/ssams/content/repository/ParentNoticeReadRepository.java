package com.ssams.content.repository;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Repository
public class ParentNoticeReadRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public ParentNoticeReadRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Set<Long> findReadNoticeIds(long parentId, List<Long> noticeIds) {
        if (noticeIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.queryForList("""
                SELECT notice_id FROM parent_notice_read
                WHERE parent_id = :parentId AND notice_id IN (:noticeIds)
                """, Map.of("parentId", parentId, "noticeIds", noticeIds), Long.class));
    }

    public void markRead(long parentId, long noticeId) {
        jdbc.update("""
                INSERT INTO parent_notice_read (parent_id, notice_id, read_at)
                VALUES (:parentId, :noticeId, UTC_TIMESTAMP(6))
                ON DUPLICATE KEY UPDATE read_at = read_at
                """, Map.of("parentId", parentId, "noticeId", noticeId));
    }
}
