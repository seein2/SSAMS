package com.ssams.child.repository;

import com.ssams.child.domain.Child;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ChildRepository extends JpaRepository<Child, Long> {

    List<Child> findAllByParent_Id(Long parentId);

    List<Child> findAllByParent_IdOrderByNameAscIdAsc(Long parentId);

    Optional<Child> findFirstByParent_IdOrderByNameAscIdAsc(Long parentId);

    Optional<Child> findByIdAndParent_Id(Long childId, Long parentId);
}
