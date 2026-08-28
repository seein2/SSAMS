package com.ssams.child.application;

import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

@Service
public class ParentChildDashboardService {

    private final AppUserRepository appUserRepository;
    private final ChildRepository childRepository;

    public ParentChildDashboardService(
            AppUserRepository appUserRepository,
            ChildRepository childRepository
    ) {
        this.appUserRepository = appUserRepository;
        this.childRepository = childRepository;
    }

    @Transactional(readOnly = true)
    public Long findFirstChildId(Long parentId) {
        Long requiredParentId = requireActiveParent(parentId);
        return childRepository.findFirstByParent_IdOrderByNameAscIdAsc(requiredParentId)
                .map(child -> child.getId())
                .orElseThrow(ChildDashboardNotFoundException::new);
    }

    @Transactional(readOnly = true)
    public ParentChildDashboard findDashboard(Long parentId, Long childId) {
        Long requiredParentId = requireActiveParent(parentId);
        Long requiredChildId = Objects.requireNonNull(childId, "childId must not be null");

        Child selectedChild = childRepository.findByIdAndParent_Id(
                        requiredChildId,
                        requiredParentId
                )
                .orElseThrow(ChildDashboardNotFoundException::new);

        return new ParentChildDashboard(
                selectedChild.getName(),
                selectedChild.getSwimLevel(),
                findChildSummaries(requiredParentId)
        );
    }

    private Long requireActiveParent(Long parentId) {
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
        return requiredParentId;
    }

    private List<MyChildSummary> findChildSummaries(Long parentId) {
        return childRepository.findAllByParent_IdOrderByNameAscIdAsc(parentId)
                .stream()
                .map(child -> new MyChildSummary(
                        child.getId(),
                        child.getName(),
                        child.getSwimLevel()
                ))
                .toList();
    }
}
