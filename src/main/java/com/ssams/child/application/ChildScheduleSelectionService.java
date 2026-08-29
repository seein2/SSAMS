package com.ssams.child.application;

import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.repository.ChildRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class ChildScheduleSelectionService {

    private final ChildRepository childRepository;

    public ChildScheduleSelectionService(ChildRepository childRepository) {
        this.childRepository = childRepository;
    }

    @Transactional(readOnly = true)
    public List<ChildScheduleOption> findActiveChildren() {
        return childRepository.findAllByStatusOrderByNameAscIdAsc(ChildStatus.ACTIVE)
                .stream()
                .map(ChildScheduleSelectionService::toOption)
                .toList();
    }

    @Transactional
    public ChildScheduleOption findActiveChildForUpdate(Long childId) {
        if (childId == null) {
            return null;
        }
        return childRepository.findByIdForUpdate(childId)
                .filter(child -> child.getStatus() == ChildStatus.ACTIVE)
                .map(ChildScheduleSelectionService::toOption)
                .orElse(null);
    }

    @Transactional(readOnly = true)
    public Map<Long, ChildScheduleOption> findChildrenById(Collection<Long> childIds) {
        if (childIds == null || childIds.isEmpty()) {
            return Map.of();
        }
        return childRepository.findAllByIdInOrderByNameAscIdAsc(childIds)
                .stream()
                .map(ChildScheduleSelectionService::toOption)
                .collect(Collectors.toUnmodifiableMap(
                        ChildScheduleOption::id,
                        Function.identity()
                ));
    }

    @Transactional(readOnly = true)
    public ChildScheduleOption findChildById(Long childId) {
        if (childId == null) {
            return null;
        }
        return childRepository.findById(childId)
                .map(ChildScheduleSelectionService::toOption)
                .orElse(null);
    }

    @Transactional
    public Map<Long, ChildScheduleOption> findChildrenByIdForUpdate(
            Collection<Long> childIds
    ) {
        if (childIds == null || childIds.isEmpty()) {
            return Map.of();
        }
        return childRepository.findAllByIdInForUpdate(childIds)
                .stream()
                .map(ChildScheduleSelectionService::toOption)
                .collect(Collectors.toUnmodifiableMap(
                        ChildScheduleOption::id,
                        Function.identity()
                ));
    }

    private static ChildScheduleOption toOption(Child child) {
        return new ChildScheduleOption(
                child.getId(),
                child.getName(),
                child.getStatus(),
                child.getCreatedAt()
        );
    }
}
