package com.ssams.child.application;

import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.repository.ChildRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

@Service
public class MyChildrenService {

    private final AppUserRepository appUserRepository;
    private final ChildRepository childRepository;

    public MyChildrenService(
            AppUserRepository appUserRepository,
            ChildRepository childRepository
    ) {
        this.appUserRepository = appUserRepository;
        this.childRepository = childRepository;
    }

    @Transactional(readOnly = true)
    public List<MyChildSummary> findByParentId(Long parentId) {
        Long requiredParentId = Objects.requireNonNull(
                parentId,
                "parentId must not be null"
        );
        if (!appUserRepository.existsByIdAndRoleAndStatus(
                requiredParentId,
                UserRole.PARENT,
                UserStatus.ACTIVE
        )) {
            throw new UnavailableParentAccountException();
        }
        return childRepository.findAllByParent_IdOrderByNameAscIdAsc(requiredParentId)
                .stream()
                .map(child -> new MyChildSummary(child.getName(), child.getSwimLevel()))
                .toList();
    }
}
