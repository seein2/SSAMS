package com.ssams.notification.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.notification.application.PushSubscriptionService;
import com.ssams.notification.config.WebPushConfiguration;
import com.ssams.notification.repository.PushSubscriptionRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest
class PushSubscriptionIntegrationTest {

    private static final String COOKIE = "SSAMS_PUSH_DEVICE";
    private static final String URL = "/parent/push-subscription";
    private static final String ENDPOINT = "https://fcm.googleapis.com/fcm/send/";
    private static final String P256DH = publicKey();
    private static final String AUTH = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]);

    @Autowired MockMvc mvc;
    @Autowired PushSubscriptionService service;
    @Autowired PushSubscriptionRepository subscriptions;
    @Autowired AppUserRepository users;
    @MockitoBean WebPushConfiguration.Settings settings;

    @BeforeEach
    void prepare() {
        subscriptions.deleteAllInBatch();
        when(settings.enabled()).thenReturn(true);
        when(settings.publicKey()).thenReturn(P256DH);
    }

    @Test
    void consentStoresOnlyThisDeviceAndReturnsNoSubscriptionSecrets() throws Exception {
        // given: 알림을 등록하지 않은 활성 학부모와 브라우저가 발급한 구독 정보
        AppUser parent = parent();

        // when: 본인 인증과 CSRF를 포함해 알림 켜기를 요청
        var response = mvc.perform(post(URL).secure(true).with(user(SsamsPrincipal.from(parent))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(form("first")))
                .andExpect(status().isNoContent()).andExpect(content().string(""))
                .andExpect(cookie().httpOnly(COOKIE, true)).andExpect(cookie().secure(COOKIE, true)).andReturn();
        Cookie device = response.getResponse().getCookie(COOKIE);

        // then: 한 기기만 저장되며 상태 조회에는 주소·암호키 없이 켜짐과 서버 공개키만 응답
        assertThat(subscriptions.count()).isEqualTo(1);
        mvc.perform(get(URL).with(user(SsamsPrincipal.from(parent))).cookie(device))
                .andExpect(status().isOk()).andExpect(jsonPath("$.subscribed").value(true))
                .andExpect(jsonPath("$.configured").value(true))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(content().string(not(containsString(ENDPOINT))))
                .andExpect(jsonPath("$.auth").doesNotExist());
    }

    @Test
    void repeatedConsentFromSameDeviceDoesNotDuplicateSubscription() {
        // given: 이미 같은 수신 주소를 등록한 활성 학부모와 기기 쿠키
        AppUser parent = parent();
        String token = service.subscribe(parent.getId(), null, ENDPOINT + "same", P256DH, AUTH);

        // when: 같은 기기에서 동일한 알림 켜기 요청을 반복
        String repeated = service.subscribe(parent.getId(), token, ENDPOINT + "same", P256DH, AUTH);

        // then: 기존 연결을 유지하며 발송 대상 행을 중복 생성하지 않음
        assertThat(repeated).isEqualTo(token);
        assertThat(subscriptions.count()).isEqualTo(1);
    }

    @Test
    void otherAccountCannotClaimAnExistingEndpoint() {
        // given: 첫 학부모에게 연결된 기기의 수신 주소와 다른 학부모
        AppUser first = parent();
        AppUser other = parent();
        String token = service.subscribe(first.getId(), null, ENDPOINT + "owned", P256DH, AUTH);

        // when: 다른 학부모가 동일한 수신 주소로 기기를 등록
        // then: 소유권 변경을 거부하고 기존 계정 연결을 보존
        assertThatThrownBy(() -> service.subscribe(other.getId(), null, ENDPOINT + "owned", P256DH, AUTH))
                .isInstanceOf(IllegalStateException.class);
        assertThat(service.isSubscribed(first.getId(), token)).isTrue();
        assertThat(service.isSubscribed(other.getId(), token)).isFalse();
    }

    @Test
    void turningOffOneDevicePreservesAnotherDevice() throws Exception {
        // given: 같은 학부모에게 연결된 서로 다른 두 기기
        AppUser parent = parent();
        String first = service.subscribe(parent.getId(), null, ENDPOINT + "one", P256DH, AUTH);
        String second = service.subscribe(parent.getId(), null, ENDPOINT + "two", P256DH, AUTH);

        // when: 첫 기기에서 알림 끄기를 요청
        mvc.perform(delete(URL).with(user(SsamsPrincipal.from(parent))).with(csrf()).cookie(new Cookie(COOKIE, first)))
                .andExpect(status().isNoContent()).andExpect(cookie().maxAge(COOKIE, 0));

        // then: 첫 기기의 서버 연결만 지우고 두 번째 기기는 유지
        assertThat(service.isSubscribed(parent.getId(), first)).isFalse();
        assertThat(service.isSubscribed(parent.getId(), second)).isTrue();
    }

    @Test
    void logoutAfterSessionExpiryStillDisconnectsOnlyTheCurrentDevice() throws Exception {
        // given: 두 기기에서 알림을 켰지만 현재 브라우저의 로그인 세션은 만료된 상태
        AppUser parent = parent();
        String current = service.subscribe(parent.getId(), null, ENDPOINT + "current", P256DH, AUTH);
        String other = service.subscribe(parent.getId(), null, ENDPOINT + "other", P256DH, AUTH);

        // when: 인증 세션 없이 기기 쿠키와 CSRF로 명시적 로그아웃
        mvc.perform(post("/logout").with(csrf()).cookie(new Cookie(COOKIE, current)))
                .andExpect(redirectedUrl("/login?logout")).andExpect(cookie().maxAge(COOKIE, 0));

        // then: 만료된 세션과 무관하게 현재 기기만 발송 대상에서 제외
        assertThat(service.isSubscribed(parent.getId(), current)).isFalse();
        assertThat(service.isSubscribed(parent.getId(), other)).isTrue();
    }

    @Test
    void loggingInAsAnotherAccountRemovesThePreviousDeviceAssociation() throws Exception {
        // given: 첫 학부모의 알림 연결을 유지한 브라우저와 새로 로그인할 다른 학부모
        AppUser first = parent();
        AppUser second = parent();
        String token = service.subscribe(first.getId(), null, ENDPOINT + "switch", P256DH, AUTH);

        // when: 이전 연결 쿠키가 남아 있는 상태에서 다른 계정으로 실제 로그인
        mvc.perform(post("/login").with(csrf()).cookie(new Cookie(COOKIE, token))
                        .param("loginId", second.getLoginId()).param("password", "password"))
                .andExpect(redirectedUrl("/parent")).andExpect(cookie().maxAge(COOKIE, 0));

        // then: 이전 연결은 해제하고 새 계정의 알림 동의는 자동으로 생성하지 않음
        assertThat(subscriptions.count()).isZero();
    }

    @Test
    void suspendedParentCannotEnableNotificationsUsingAnOldPrincipal() throws Exception {
        // given: 세션 principal 생성 후 DB에서 정지된 학부모
        AppUser parent = parent();
        SsamsPrincipal principal = SsamsPrincipal.from(parent);
        parent.suspend();
        users.saveAndFlush(parent);

        // when: 과거 활성 세션으로 알림 켜기 요청
        mvc.perform(post(URL).with(user(principal)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(form("suspended")))
                .andExpect(status().isForbidden());

        // then: DB의 최신 계정 상태를 적용하여 구독을 생성하지 않음
        assertThat(subscriptions.count()).isZero();
    }

    @Test
    void missingCsrfCannotEnableNotifications() throws Exception {
        // given: 활성 학부모의 인증 요청이지만 CSRF 토큰은 없음
        AppUser parent = parent();

        // when: CSRF 없이 기기 구독 등록 요청
        mvc.perform(post(URL).with(user(SsamsPrincipal.from(parent)))
                        .contentType(MediaType.APPLICATION_JSON).content(form("csrf")))
                .andExpect(status().isForbidden());

        // then: 알림 연결을 만들지 않음
        assertThat(subscriptions.count()).isZero();
    }

    @Test
    void missingCsrfCannotDisableNotifications() throws Exception {
        // given: 알림을 켠 학부모 기기와 CSRF가 없는 요청
        AppUser parent = parent();
        String token = service.subscribe(parent.getId(), null, ENDPOINT + "csrf-off", P256DH, AUTH);

        // when: CSRF 없이 알림 끄기 요청
        mvc.perform(delete(URL).with(user(SsamsPrincipal.from(parent))).cookie(new Cookie(COOKIE, token)))
                .andExpect(status().isForbidden());

        // then: 기존 구독은 유지됨
        assertThat(service.isSubscribed(parent.getId(), token)).isTrue();
    }

    @Test
    void unavailableServerConfigurationCannotAppearAsSuccessfulConsent() throws Exception {
        // given: 활성 학부모와 발송 키가 설정되지 않은 서버
        AppUser parent = parent();
        when(settings.enabled()).thenReturn(false);

        // when: 알림 켜기를 요청
        mvc.perform(post(URL).with(user(SsamsPrincipal.from(parent))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(form("disabled")))
                .andExpect(status().isServiceUnavailable());

        // then: 서버 연결을 생성하거나 기기 쿠키를 발급하지 않음
        assertThat(subscriptions.count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://fcm.googleapis.com/x", "https://127.0.0.1/x", "https://localhost/x",
            "https://fcm.googleapis.com.attacker.test/x", "https://push.apple.com.attacker.test/x",
            "https://user@fcm.googleapis.com/x", "https://fcm.googleapis.com:8443/x", "https://fcm.googleapis.com/x#fragment"})
    void arbitraryOrAmbiguousEndpointsAreRejectedBeforeStorage(String endpoint) {
        // given: 활성 학부모와 지원 푸시 서비스의 정상 HTTPS 주소가 아닌 입력
        AppUser parent = parent();

        // when: 서버가 임의 URL을 호출하도록 구독 등록을 시도
        // then: 입력을 거부하고 수신 주소를 저장하지 않음
        assertThatThrownBy(() -> service.subscribe(parent.getId(), null, endpoint, P256DH, AUTH))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid push subscription");
        assertThat(subscriptions.count()).isZero();
    }

    @Test
    void serviceWorkerIsPublicAndRevalidatedWithoutSessionCookieRenewal() throws Exception {
        // given: 별도 로그인이나 알림 구독이 없는 브라우저

        // when: 루트 범위 서비스워커 스크립트를 요청
        var response = mvc.perform(get("/service-worker.js"))
                .andExpect(status().isOk()).andReturn().getResponse();

        // then: 새 세션을 만들지 않고 매번 재검증할 수 있는 스크립트를 제공
        assertThat(response.getHeader("Cache-Control")).contains("no-cache");
        assertThat(response.getHeader("Set-Cookie")).isNull();
    }

    private AppUser parent() {
        AppUser parent = AppUser.createInvitedParent("학부모", null, null);
        parent.completeInvitation("push-" + UUID.randomUUID(), "{noop}password");
        return users.saveAndFlush(parent);
    }

    private static String form(String suffix) {
        return "{\"endpoint\":\"" + ENDPOINT + suffix + "\",\"p256dh\":\"" + P256DH
                + "\",\"auth\":\"" + AUTH + "\"}";
    }

    private static String publicKey() {
        byte[] bytes = new byte[65];
        bytes[0] = 4;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
