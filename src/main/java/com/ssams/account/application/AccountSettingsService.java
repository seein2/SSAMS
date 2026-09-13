package com.ssams.account.application;

import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.global.i18n.SupportedLanguage;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountSettingsService {

    private final AppUserRepository appUserRepository;

    public AccountSettingsService(AppUserRepository appUserRepository) {
        this.appUserRepository = appUserRepository;
    }

    @Transactional(readOnly = true)
    public AccountSettings findSettings(Long userId) {
        AppUser user = appUserRepository.findById(userId)
                .filter(account -> account.getStatus() == UserStatus.ACTIVE)
                .orElseThrow(() -> new AccessDeniedException("Active account is required"));
        return new AccountSettings(user.getName(), user.getLoginId(), user.getRole());
    }

    @Transactional
    public void changePreferredLanguage(Long userId, SupportedLanguage language) {
        AppUser user = appUserRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new IllegalStateException("Authenticated account not found"));
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new IllegalStateException("Active account is required");
        }
        user.changePreferredLanguage(language.code());
    }

    public record AccountSettings(String name, String loginId, UserRole role) {
        @Override
        public String toString() {
            return "AccountSettings{role=" + role + '}';
        }
    }
}
