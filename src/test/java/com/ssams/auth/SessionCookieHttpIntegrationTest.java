package com.ssams.auth;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.HttpCookie;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@Import({TestcontainersConfiguration.class, SessionCookieHttpIntegrationTest.SessionProbeConfiguration.class})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ssams.schedule.official-holiday.service-key=",
        "server.servlet.session.cookie.secure=true"
})
class SessionCookieHttpIntegrationTest {

    private static final long NINETY_DAYS_SECONDS = Duration.ofDays(90).toSeconds();
    private static final String SESSION_PROBE_PATH = "/common/session-test/max-inactive-interval";

    @Value("${local.server.port}") int port;
    @Autowired AppUserRepository users;

    private HttpClient client;
    private AppUser user;

    @BeforeEach
    void setUp() {
        client = newClient();
    }

    @AfterEach
    void cleanUp() {
        client.close();
        if (user != null) users.delete(user);
    }

    @Test
    void loginIssuesAPersistentCookieWithTheExistingSecurityAttributes() throws Exception {
        // given: 로그인 가능한 관리자 계정과 운영 환경과 동일한 Secure 쿠키 설정
        user = users.saveAndFlush(AppUser.createAdmin(
                "session-" + UUID.randomUUID(), "{noop}password", "세션 관리자"));
        HttpResponse<String> loginPage = get("/login", null);
        String anonymousSessionId = sessionCookie(loginPage).getValue();

        // when: 익명 세션의 CSRF 토큰으로 실제 로그인 폼을 제출
        HttpResponse<String> response = post("/login", anonymousSessionId,
                "loginId=" + encode(user.getLoginId()) + "&password=password&_csrf="
                        + encode(csrf(loginPage.body())));

        // then: 로그인 전 세션 ID를 교체하고 보안 속성을 보존한 90일 쿠키를 발급
        assertRedirect(response, "/admin");
        assertPersistentSessionCookie(response);
        assertThat(sessionCookie(response).getValue().equals(anonymousSessionId))
                .as("로그인 시 세션 고정 공격을 방지하도록 ID를 교체해야 함").isFalse();
    }

    @Test
    void authenticatedRequestsRenewTheSameCookieAfterTheClientIsReopened() throws Exception {
        // given: 로그인 후 90일 쿠키를 보관한 클라이언트
        String sessionId = sessionCookie(login()).getValue();

        // when: 인증된 요청을 보낸 뒤 앱 재실행처럼 클라이언트를 새로 열고 같은 쿠키로 재접속
        HttpResponse<String> firstVisit = get(SESSION_PROBE_PATH, sessionId);
        client.close();
        client = newClient();
        HttpResponse<String> reopenedVisit = get(SESSION_PROBE_PATH, sessionId);

        // then: 두 요청 모두 인증을 유지하고 서버 세션과 동일 ID 쿠키의 보관 기간을 90일로 유지
        for (HttpResponse<String> response : List.of(firstVisit, reopenedVisit)) {
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).isEqualTo(Long.toString(NINETY_DAYS_SECONDS));
            assertPersistentSessionCookie(response);
            assertThat(sessionCookie(response).getValue().equals(sessionId))
                    .as("재접속 때 기존 로그인 세션 ID를 유지해야 함").isTrue();
            assertThat(response.headers().firstValue("Cache-Control").orElseThrow()).contains("no-store");
        }
    }

    @Test
    void anAnonymousSessionIsNotRenewedByReopeningTheLoginPage() throws Exception {
        // given: 로그인 화면에서 CSRF 처리를 위해 생성되었지만 인증되지 않은 세션
        String anonymousSessionId = sessionCookie(get("/login", null)).getValue();

        // when: 익명 세션 쿠키를 보관한 채 로그인 화면을 다시 요청
        HttpResponse<String> response = get("/login", anonymousSessionId);

        // then: 로그인 화면은 표시하지만 익명 세션 쿠키의 만료를 다시 연장하지 않음
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sessionCookieHeaders(response).size()).isZero();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "expired-or-tampered-session")
    void aMissingOrInvalidSessionCookieDoesNotCreateAnAuthenticatedSession(String sessionId) throws Exception {
        // given: 세션 쿠키가 없거나 서버에 존재하지 않는 만료·변조 세션 ID

        // when: 해당 쿠키 상태로 인증이 필요한 페이지를 요청
        HttpResponse<String> response = get(SESSION_PROBE_PATH, sessionId);

        // then: 인증을 복원하거나 세션 쿠키를 재발급하지 않고 로그인으로 이동
        assertRedirect(response, "/login");
        assertThat(sessionCookieHeaders(response).size()).isZero();
    }

    @Test
    void aPublicImageResponseDoesNotIncludeAnAuthenticatedSessionCookie() throws Exception {
        // given: 공개 이미지에도 세션 쿠키를 전송하는 로그인된 클라이언트
        String sessionId = sessionCookie(login()).getValue();

        // when: 화면에서 사용하는 공개 로고 이미지를 요청
        HttpResponse<String> response = get("/images/gu-logo.png", sessionId);

        // then: 이미지는 제공하지만 공개 리소스 응답에 로그인 쿠키를 포함하지 않음
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("image/png");
        assertThat(sessionCookieHeaders(response).size()).isZero();
    }

    @Test
    void logoutOnlyDeletesTheCookieAndTheOldSessionCannotBeReused() throws Exception {
        // given: 로그인 후 쿠키를 갱신한 세션과 내 정보의 유효한 로그아웃 CSRF 토큰
        String sessionId = sessionCookie(login()).getValue();
        String csrfToken = csrf(get("/settings", sessionId).body());

        // when: 로그아웃하고 기기에 남아 있던 기존 세션 ID로 보호 페이지에 다시 접근
        HttpResponse<String> logout = post("/logout", sessionId, "_csrf=" + encode(csrfToken));
        HttpResponse<String> revisit = get(SESSION_PROBE_PATH, sessionId);

        // then: 90일 갱신 쿠키 없이 삭제 쿠키만 내려주며 기존 세션 인증도 거부
        assertRedirect(logout, "/login");
        assertThat(URI.create(logout.headers().firstValue("Location").orElseThrow()).getQuery())
                .isEqualTo("logout");
        assertThat(sessionCookie(logout).getMaxAge()).isZero();
        assertRedirect(revisit, "/login");
        assertThat(sessionCookieHeaders(revisit).size()).isZero();
    }

    @Test
    void logoutWithoutCsrfIsRejectedAndTheAuthenticatedSessionRemainsUsable() throws Exception {
        // given: 로그인된 장기 세션과 CSRF 토큰이 없는 로그아웃 요청
        String sessionId = sessionCookie(login()).getValue();

        // when: CSRF 토큰 없이 로그아웃을 요청한 뒤 기존 쿠키로 보호 페이지를 조회
        HttpResponse<String> rejected = post("/logout", sessionId, "");
        HttpResponse<String> revisit = get(SESSION_PROBE_PATH, sessionId);

        // then: 로그아웃은 거부되고 기존 로그인은 유지되며 다음 정상 요청에서 쿠키가 갱신
        assertThat(rejected.statusCode()).isEqualTo(403);
        assertThat(sessionCookieHeaders(rejected).size()).isZero();
        assertThat(revisit.statusCode()).isEqualTo(200);
        assertPersistentSessionCookie(revisit);
        assertThat(sessionCookie(revisit).getValue().equals(sessionId))
                .as("CSRF 검증 실패만으로 로그인 세션을 해제하지 않아야 함").isTrue();
    }

    private HttpResponse<String> login() throws Exception {
        user = users.saveAndFlush(AppUser.createAdmin(
                "session-" + UUID.randomUUID(), "{noop}password", "세션 관리자"));
        HttpResponse<String> page = get("/login", null);
        HttpResponse<String> response = post("/login", sessionCookie(page).getValue(),
                "loginId=" + encode(user.getLoginId()) + "&password=password&_csrf="
                        + encode(csrf(page.body())));
        assertRedirect(response, "/admin");
        return response;
    }

    private static HttpClient newClient() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    private HttpResponse<String> get(String path, String sessionId) throws Exception {
        return client.send(request(path, sessionId).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String sessionId, String body) throws Exception {
        return client.send(request(path, sessionId)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path, String sessionId) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20));
        // 로컬 HTTP 서버에서도 운영 Secure 속성을 검증하도록 저장한 쿠키를 수동으로 전송한다.
        if (sessionId != null) request.header("Cookie", "JSESSIONID=" + sessionId);
        return request;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String csrf(String html) {
        var matcher = Pattern.compile("<input[^>]*name=\"_csrf\"[^>]*value=\"([^\"]*)\"").matcher(html);
        if (!matcher.find()) throw new AssertionError("Expected CSRF field missing");
        return matcher.group(1);
    }

    private static List<String> sessionCookieHeaders(HttpResponse<?> response) {
        return response.headers().allValues("Set-Cookie").stream()
                .filter(header -> header.startsWith("JSESSIONID="))
                .toList();
    }

    private static HttpCookie sessionCookie(HttpResponse<?> response) {
        List<String> headers = sessionCookieHeaders(response);
        assertThat(headers.size()).as("응답당 세션 쿠키가 한 개여야 함").isEqualTo(1);
        return HttpCookie.parse(headers.getFirst()).getFirst();
    }

    private static void assertPersistentSessionCookie(HttpResponse<?> response) {
        HttpCookie cookie = sessionCookie(response);
        assertThat(cookie.getPath()).isEqualTo("/");
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getSecure()).isTrue();
        List<String> attributes = Arrays.stream(sessionCookieHeaders(response).getFirst().split(";"))
                .skip(1).map(String::trim).map(value -> value.toLowerCase(Locale.ROOT)).toList();
        // Expires를 현재 시각과 비교하는 HttpCookie 파싱 대신 서버가 보낸 Max-Age를 검증한다.
        assertThat(attributes).contains("max-age=" + NINETY_DAYS_SECONDS, "samesite=lax");
    }

    private static void assertRedirect(HttpResponse<?> response, String path) {
        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(URI.create(response.headers().firstValue("Location").orElseThrow()).getPath())
                .isEqualTo(path);
    }

    @TestConfiguration(proxyBeanMethods = false)
    @RestController
    static class SessionProbeConfiguration {

        @GetMapping(SESSION_PROBE_PATH)
        String maxInactiveInterval(HttpServletRequest request) {
            return Integer.toString(request.getSession(false).getMaxInactiveInterval());
        }
    }
}
