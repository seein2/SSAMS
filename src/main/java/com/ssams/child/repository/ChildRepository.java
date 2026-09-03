package com.ssams.child.repository;

import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ChildRepository extends JpaRepository<Child, Long> {

    List<Child> findAllByParent_Id(Long parentId);

    List<Child> findAllByParent_IdOrderByNameAscIdAsc(Long parentId);

    Optional<Child> findFirstByParent_IdOrderByNameAscIdAsc(Long parentId);

    Optional<Child> findByIdAndParent_Id(Long childId, Long parentId);

    List<Child> findAllByStatusOrderByNameAscIdAsc(ChildStatus status);

    List<Child> findAllByIdInOrderByNameAscIdAsc(Collection<Long> childIds);

    @Query("""
            SELECT child.id AS id, child.name AS name, child.status AS status
            FROM Child child WHERE child.status = :status ORDER BY child.name, child.id
            """)
    List<RecordStudent> findRecordStudentsByStatus(@Param("status") ChildStatus status);

    @Query("""
            SELECT child.id AS id, child.name AS name, child.status AS status
            FROM Child child WHERE child.id IN :childIds ORDER BY child.name, child.id
            """)
    List<RecordStudent> findRecordStudentsByIds(@Param("childIds") Collection<Long> childIds);

    interface RecordStudent {
        long getId();
        String getName();
        ChildStatus getStatus();
    }

    @Query("""
            SELECT child
            FROM Child child
            JOIN FETCH child.parent
            WHERE (:namePattern IS NULL OR child.name LIKE :namePattern ESCAPE '!')
              AND (:status IS NULL OR child.status = :status)
            ORDER BY
                CASE
                    WHEN child.status = com.ssams.child.domain.ChildStatus.ACTIVE THEN 0
                    ELSE 1
                END,
                child.name,
                child.id
            """)
    List<Child> findAllWithParentBySearch(
            @Param("namePattern") String namePattern,
            @Param("status") ChildStatus status
    );

    @Query("""
            SELECT child
            FROM Child child
            JOIN FETCH child.parent
            WHERE child.id = :childId
            """)
    Optional<Child> findByIdWithParent(@Param("childId") Long childId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT child FROM Child child WHERE child.id = :childId")
    Optional<Child> findByIdForUpdate(@Param("childId") Long childId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT child
            FROM Child child
            WHERE child.id IN :childIds
            ORDER BY child.id
            """)
    List<Child> findAllByIdInForUpdate(@Param("childIds") Collection<Long> childIds);
}
