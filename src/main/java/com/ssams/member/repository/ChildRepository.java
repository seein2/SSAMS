package com.ssams.member.repository;

import com.ssams.member.domain.Child;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ChildRepository extends JpaRepository<Child, Long> {

    List<Child> findAllByParent_Id(Long parentId);
}
