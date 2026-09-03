package com.ssams.child.application;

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
@Transactional(readOnly = true)
public class ChildRecordSelectionService {

    private final ChildRepository childRepository;

    public ChildRecordSelectionService(ChildRepository childRepository) {
        this.childRepository = childRepository;
    }

    public List<Option> findActiveChildren() {
        return childRepository.findRecordStudentsByStatus(ChildStatus.ACTIVE)
                .stream().map(ChildRecordSelectionService::toOption).toList();
    }

    public Map<Long, Option> findChildrenById(Collection<Long> childIds) {
        if (childIds.isEmpty()) {
            return Map.of();
        }
        return childRepository.findRecordStudentsByIds(childIds).stream()
                .map(ChildRecordSelectionService::toOption)
                .collect(Collectors.toUnmodifiableMap(Option::id, Function.identity()));
    }

    private static Option toOption(ChildRepository.RecordStudent child) {
        return new Option(child.getId(), child.getName(), child.getStatus());
    }

    public record Option(long id, String name, ChildStatus status) {
        @Override
        public String toString() {
            return "ChildRecordOption{personalData=[REDACTED]}";
        }
    }
}
