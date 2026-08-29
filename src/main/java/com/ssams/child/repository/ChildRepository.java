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
