package com.ssams.content.repository;

import com.ssams.content.domain.Notice;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface NoticeRepository extends JpaRepository<Notice, Long> {

    @EntityGraph(attributePaths = "targetChildIds")
    @Query("SELECT notice FROM Notice notice WHERE notice.id = :noticeId")
    Optional<Notice> findByIdWithTargets(@Param("noticeId") long noticeId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT notice FROM Notice notice WHERE notice.id = :noticeId")
    Optional<Notice> findByIdForUpdate(@Param("noticeId") long noticeId);

    @Query("""
            SELECT notice.id AS noticeId, COUNT(targetChildId) AS targetCount
            FROM Notice notice
            LEFT JOIN notice.targetChildIds targetChildId
            WHERE notice.id IN :noticeIds
            GROUP BY notice.id
            """)
    List<TargetCount> countTargetsByNoticeIds(
            @Param("noticeIds") Collection<Long> noticeIds
    );

    @Query(
            value = """
                    SELECT notice
                    FROM Notice notice
                    WHERE notice.audience = com.ssams.content.domain.Notice.Audience.ALL
                       OR (
                            notice.audience = com.ssams.content.domain.Notice.Audience.SELECTED_CHILDREN
                            AND :childId MEMBER OF notice.targetChildIds
                       )
                    """,
            countQuery = """
                    SELECT COUNT(notice)
                    FROM Notice notice
                    WHERE notice.audience = com.ssams.content.domain.Notice.Audience.ALL
                       OR (
                            notice.audience = com.ssams.content.domain.Notice.Audience.SELECTED_CHILDREN
                            AND :childId MEMBER OF notice.targetChildIds
                       )
                    """
    )
    Page<Notice> findVisibleToChild(
            @Param("childId") long childId,
            Pageable pageable
    );

    @Query("""
            SELECT notice
            FROM Notice notice
            WHERE notice.id = :noticeId
              AND (
                   notice.audience = com.ssams.content.domain.Notice.Audience.ALL
                   OR (
                        notice.audience = com.ssams.content.domain.Notice.Audience.SELECTED_CHILDREN
                        AND :childId MEMBER OF notice.targetChildIds
                   )
              )
            """)
    Optional<Notice> findVisibleById(
            @Param("noticeId") long noticeId,
            @Param("childId") long childId
    );

    interface TargetCount {
        long getNoticeId();

        long getTargetCount();
    }
}
