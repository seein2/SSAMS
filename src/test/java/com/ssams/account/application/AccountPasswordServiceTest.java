package com.ssams.account.application;

import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.repository.ChildRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AccountPasswordServiceTest {
    private final AppUserRepository users = mock(AppUserRepository.class);
    private final PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
    private final AccountPasswordService service = new AccountPasswordService(users, mock(ChildRepository.class), encoder);

    @ParameterizedTest
    @ValueSource(strings = {"short", "          ", "가가가가가가가가가가가가가가가가가가가가가가가가가"})
    @DisplayName("웹 검증을 거치지 않아도 서비스는 잘못된 새 비밀번호를 저장하지 않는다")
    void invalidPasswordIsRejectedByApplication(String next) {
        // given: 정상 현재 비밀번호와 정책에 맞지 않는 새 비밀번호
        AppUser user = AppUser.createAdmin("admin", encoder.encode("current-password"), "관리자");
        when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(user));
        String hash = user.getPasswordHash();

        // when: Form 검증 없이 서비스로 변경 실행
        var failure = catchThrowable(() -> service.changePassword(1L, "current-password", next));

        // then: 도메인 변경 전에 거부하여 기존 해시를 유지한다
        assertThat(failure).isInstanceOf(AccountPasswordService.PasswordChangeRejected.class)
                .hasMessage("password.new.invalid");
        assertThat(user.getPasswordHash()).isEqualTo(hash);
    }

    @ParameterizedTest
    @EnumSource(value = UserStatus.class, names = {"INVITED", "SUSPENDED", "WITHDRAWN"})
    @DisplayName("서비스는 현재 비활성인 계정의 비밀번호 변경을 거부한다")
    void inactiveAccountCannotChangePassword(UserStatus state) {
        // given: DB 조회 시점에 활성 상태가 아닌 계정
        AppUser user = mock(AppUser.class);
        when(user.getStatus()).thenReturn(state);
        when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(user));

        // when: 기존 인증 정보로 비밀번호 변경 요청
        var failure = catchThrowable(() -> service.changePassword(1L, "current-password", "new-password"));

        // then: 비밀번호 검증과 저장에 진입하지 않고 접근을 거부한다
        assertThat(failure).isInstanceOf(AccessDeniedException.class);
    }
}
