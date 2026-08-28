package com.ssams.child.application;

import com.ssams.account.application.IssuedInvitation;
import com.ssams.account.application.ParentInvitationService;
import com.ssams.account.domain.AppUser;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.repository.ChildRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.Set;

@Service
public class ChildRegistrationService {

    private static final Set<UserStatus> ELIGIBLE_PARENT_STATUSES =
            Set.of(UserStatus.INVITED, UserStatus.ACTIVE);

    private final AppUserRepository appUserRepository;
    private final ChildRepository childRepository;
    private final ParentInvitationService parentInvitationService;

    public ChildRegistrationService(
            AppUserRepository appUserRepository,
            ChildRepository childRepository,
            ParentInvitationService parentInvitationService
    ) {
        this.appUserRepository = appUserRepository;
        this.childRepository = childRepository;
        this.parentInvitationService = parentInvitationService;
    }

    @Transactional(readOnly = true)
    public List<ParentSelectionOption> findEligibleParents() {
        return appUserRepository.findAllByRoleAndStatusInOrderByNameAscIdAsc(
                        UserRole.PARENT,
                        ELIGIBLE_PARENT_STATUSES
                ).stream()
                .map(parent -> new ParentSelectionOption(
                        parent.getId(),
                        parent.getName(),
                        parent.getStatus(),
                        firstPresent(parent.getPhone(), parent.getEmail())
                ))
                .toList();
    }

    private static String firstPresent(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        if (second != null && !second.isBlank()) {
            return second;
        }
        return null;
    }

    @Transactional
    public ChildRegistrationResult register(ChildRegistrationCommand command) {
        ChildRegistrationCommand requiredCommand = Objects.requireNonNull(
                command,
                "command must not be null"
        );
        validateCommand(requiredCommand);

        ChildStatus childStatus = Objects.requireNonNullElse(
                requiredCommand.childStatus(),
                ChildStatus.ACTIVE
        );
        SwimLevel swimLevel = Objects.requireNonNullElse(
                requiredCommand.swimLevel(),
                SwimLevel.UNASSESSED
        );

        if (requiredCommand.parentMode() == ParentSelectionMode.EXISTING) {
            return registerWithExistingParent(requiredCommand, childStatus, swimLevel);
        }
        return registerWithNewParent(requiredCommand, childStatus, swimLevel);
    }

    private ChildRegistrationResult registerWithExistingParent(
            ChildRegistrationCommand command,
            ChildStatus childStatus,
            SwimLevel swimLevel
    ) {
        AppUser parent = appUserRepository.findByIdForUpdate(command.existingParentId())
                .filter(AppUser::isEligibleRepresentativeParent)
                .orElseThrow(InvalidRepresentativeParentException::new);

        Child child = childRepository.saveAndFlush(
                Child.create(parent, command.childName(), childStatus, swimLevel)
        );
        return new ChildRegistrationResult(
                child.getId(),
                child.getName(),
                parent.getId(),
                parent.getName(),
                null
        );
    }

    private ChildRegistrationResult registerWithNewParent(
            ChildRegistrationCommand command,
            ChildStatus childStatus,
            SwimLevel swimLevel
    ) {
        IssuedInvitation issuedInvitation = parentInvitationService.createInvitedParentAndIssue(
                command.newParentName(),
                command.newParentPhone(),
                command.newParentEmail()
        );
        AppUser parent = appUserRepository.findById(issuedInvitation.getParentId())
                .filter(AppUser::isEligibleRepresentativeParent)
                .orElseThrow(InvalidRepresentativeParentException::new);

        Child child = childRepository.saveAndFlush(
                Child.create(parent, command.childName(), childStatus, swimLevel)
        );
        return new ChildRegistrationResult(
                child.getId(),
                child.getName(),
                parent.getId(),
                parent.getName(),
                issuedInvitation
        );
    }

    private static void validateCommand(ChildRegistrationCommand command) {
        requireText(command.childName(), 100);
        if (command.parentMode() == null) {
            throw new InvalidChildRegistrationInputException();
        }

        boolean hasExistingParent = command.existingParentId() != null;
        boolean hasNewParentInput = hasText(command.newParentName())
                || hasText(command.newParentPhone())
                || hasText(command.newParentEmail());

        if (command.parentMode() == ParentSelectionMode.EXISTING) {
            if (!hasExistingParent || hasNewParentInput) {
                throw new InvalidChildRegistrationInputException();
            }
            return;
        }

        if (hasExistingParent || !hasText(command.newParentName())) {
            throw new InvalidChildRegistrationInputException();
        }
        requireText(command.newParentName(), 100);
        requireOptionalText(command.newParentPhone(), 30);
        requireOptionalText(command.newParentEmail(), 254);
    }

    private static void requireText(String value, int maxLength) {
        if (!hasText(value) || value.strip().length() > maxLength) {
            throw new InvalidChildRegistrationInputException();
        }
    }

    private static void requireOptionalText(String value, int maxLength) {
        if (value != null && !value.isBlank() && value.strip().length() > maxLength) {
            throw new InvalidChildRegistrationInputException();
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
