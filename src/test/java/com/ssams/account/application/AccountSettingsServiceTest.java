package com.ssams.account.application;

import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.security.access.AccessDeniedException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("내 설정 조회")
class AccountSettingsServiceTest {

    private final AppUserRepository repository = mock(AppUserRepository.class);
    private final AccountSettingsService service = new AccountSettingsService(repository);

    @Test
    @DisplayName("활성 계정의 이름·아이디·역할만 반환하며 문자열 표현에는 개인정보를 넣지 않는다")
    void activeAccountReturnsOnlySettingsWithoutPersonalDataInToString() {
        // given: 비밀번호를 가진 활성 관리자 계정
        AppUser account = AppUser.createAdmin("settings-admin", "secret-password-hash", "설정 관리자");
        when(repository.findById(1L)).thenReturn(Optional.of(account));

        // when: 인증된 계정의 설정을 조회
        var settings = service.findSettings(1L);

        // then: 화면에 필요한 값만 반환하고 로그 문자열에는 이름·아이디를 노출하지 않음
        assertThat(settings.name()).isEqualTo(account.getName());
        assertThat(settings.loginId()).isEqualTo(account.getLoginId());
        assertThat(settings.role()).isEqualTo(account.getRole());
        assertThat(settings.toString()).doesNotContain(account.getName(), account.getLoginId(), account.getPasswordHash());
    }

    @ParameterizedTest
    @EnumSource(value = UserStatus.class, names = {"INVITED", "SUSPENDED", "WITHDRAWN"})
    @DisplayName("현재 활성 상태가 아닌 계정의 설정 조회는 거부된다")
    void inactiveAccountsCannotReadSettings(UserStatus status) {
        // given: 기존 세션이 있더라도 현재는 초대 대기·정지·탈퇴 상태인 계정
        AppUser account = mock(AppUser.class);
        when(account.getStatus()).thenReturn(status);
        when(repository.findById(1L)).thenReturn(Optional.of(account));

        // when: 비활성 계정의 설정 조회를 실행
        var request = catchThrowable(() -> service.findSettings(1L));

        // then: 개인정보를 반환하지 않고 접근을 거부함
        assertThat(request).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("삭제된 계정의 설정 조회는 거부된다")
    void missingAccountCannotReadSettings() {
        // given: 인증 정보만 남고 DB에서 삭제된 계정
        when(repository.findById(1L)).thenReturn(Optional.empty());

        // when: 삭제된 계정의 설정 조회를 실행
        var request = catchThrowable(() -> service.findSettings(1L));

        // then: 개인정보를 반환하지 않고 접근을 거부함
        assertThat(request).isInstanceOf(AccessDeniedException.class);
    }
}
