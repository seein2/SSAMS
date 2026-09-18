package com.ssams.child.application;

import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserStatus;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class ChildManagementService {

    private static final int MAX_NAME_LENGTH = 100;

    private final ChildRepository childRepository;

    public ChildManagementService(ChildRepository childRepository) {
        this.childRepository = childRepository;
    }

    @Transactional(readOnly = true)
    public List<ChildProfile> findAll() {
        return findAll(null, null);
    }

    @Transactional(readOnly = true)
    public List<ChildProfile> findAll(String name, ChildStatus status) {
        String normalizedName = normalizeNameQuery(name);
        if (normalizedName.length() > MAX_NAME_LENGTH) {
            return List.of();
        }
        String namePattern = normalizedName.isEmpty()
                ? null
                : literalContainsPattern(normalizedName);
        return childRepository.findAllWithParentBySearch(namePattern, status)
                .stream()
                .map(ChildManagementService::toProfile)
                .toList();
    }

    @Transactional(readOnly = true)
    public ChildProfile find(long childId) {
        return childRepository.findByIdWithParent(childId)
                .map(ChildManagementService::toProfile)
                .orElseThrow(ChildManagementNotFoundException::new);
    }

    @Transactional
    public void update(long childId, ChildUpdateCommand command) {
        Child child = childRepository.findByIdForUpdate(childId)
                .orElseThrow(ChildManagementNotFoundException::new);
        validateCommand(command);
        child.changeBasicInformation(command.name(), command.status(), command.swimLevel());
        child.changeHealthNote(command.healthNote());
    }

    private static void validateCommand(ChildUpdateCommand command) {
        if (command == null
                || command.name() == null
                || command.name().strip().isEmpty()
                || command.name().strip().length() > MAX_NAME_LENGTH
                || command.status() == null
                || command.swimLevel() == null
                || (command.healthNote() != null && command.healthNote().length() > 1000)) {
            throw new InvalidChildUpdateException();
        }
    }

    private static String normalizeNameQuery(String name) {
        return name == null ? "" : name.strip();
    }

    private static String literalContainsPattern(String name) {
        String escaped = name
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
        return "%" + escaped + "%";
    }

    private static ChildProfile toProfile(Child child) {
        AppUser parent = child.getParent();
        return new ChildProfile(
                child.getId(),
                child.getName(),
                child.getStatus(),
                child.getSwimLevel(),
                child.getHealthNote(),
                parent.getId(),
                parent.getName(),
                parent.getStatus(),
                parent.getPhone(),
                parent.getEmail()
        );
    }

    public record ChildProfile(
            long id,
            String name,
            ChildStatus status,
            SwimLevel swimLevel,
            String healthNote,
            long representativeParentId,
            String representativeParentName,
            UserStatus representativeParentStatus,
            String representativeParentPhone,
            String representativeParentEmail
    ) {
        @Override
        public String toString() {
            return "ChildProfile{id=[REDACTED], name=[REDACTED], status=" + status
                    + ", healthNote=[REDACTED], swimLevel=" + swimLevel
                    + ", representativeParent=[REDACTED], contact=[REDACTED]}";
        }
    }
}
