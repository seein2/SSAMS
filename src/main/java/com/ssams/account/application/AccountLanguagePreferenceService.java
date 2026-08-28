package com.ssams.account.application;

import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.global.i18n.SupportedLanguage;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountLanguagePreferenceService {

    private final AppUserRepository appUserRepository;

    public AccountLanguagePreferenceService(AppUserRepository appUserRepository) {
        this.appUserRepository = appUserRepository;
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
}
