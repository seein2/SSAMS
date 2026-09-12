package com.ssams.account.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.application.InvitationCompletionGrant;
import com.ssams.account.application.IssuedInvitation;
import com.ssams.account.application.ParentInvitationService;
import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.repository.ChildRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest
@DisplayName("한·영 전환과 선호 언어 유지 통합 테스트")
class LanguagePreferenceWebIntegrationTest {

    private static final String RAW_PASSWORD = "Language-password-123!";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    ParentInvitationService parentInvitationService;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    TransactionTemplate transactionTemplate;

    @BeforeEach
    void cleanDatabase() {
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    @DisplayName("익명 사용자의 영어 선택은 로그인·초대 화면에서 같은 세션으로 유지된다")
    void anonymousEnglishChoiceIsSharedAcrossPublicPages() throws Exception {
        // given: 언어를 선택하지 않은 익명 사용자 세션
        MockHttpSession session = new MockHttpSession();

        // when: CSRF 토큰과 함께 영어를 선택하고 로그인 화면으로 돌아가도록 요청
        mockMvc.perform(post("/language")
                        .session(session)
                        .with(csrf())
                        .param("language", "en")
                        .param("returnTo", "/login"))
                .andExpect(status().isSeeOther())
                .andExpect(redirectedUrl("/login"));

        // then: 같은 세션의 로그인·초대 코드 화면이 영어 lang과 영어 문구를 사용함
        assertLocalizedPage(
                session,
                "/login",
                "en",
                "Create an account with an invitation code"
        );
        assertLocalizedPage(
                session,
                "/invitations/complete",
                "en",
                "First, verify the invitation code you received."
        );
    }

    @Test
    @DisplayName("명시적 선택이 없으면 브라우저 언어와 무관하게 한국어가 기본이다")
    void koreanIsDefaultWithoutAnExplicitChoice() throws Exception {
        // given: 언어를 선택하지 않은 새 익명 사용자

        // when: 영어 Accept-Language 헤더로 공개 로그인 화면에 접근
        MvcResult result = mockMvc.perform(get("/login")
                        .header("Accept-Language", "en-US,en;q=0.9"))
                .andExpect(status().isOk())
                .andReturn();

        // then: 명시적인 전환 전에는 한국어 lang과 한국어 기본 문구가 표시됨
        assertThat(result.getResponse().getContentAsString())
                .contains("<html lang=\"ko\"")
                .contains("초대 코드로 계정 만들기");
    }

    @Test
    @DisplayName("지원하지 않는 언어는 안전하게 한국어로 대체된다")
    void unsupportedLanguageFallsBackToKorean() throws Exception {
        // given: 영어를 사용 중인 익명 세션
        MockHttpSession session = new MockHttpSession();
        changeLanguage(session, "en", "/");

        // when: 지원 목록에 없는 프랑스어 코드로 전환을 요청
        mockMvc.perform(post("/language")
                        .session(session)
                        .with(csrf())
                        .param("language", "fr")
                        .param("returnTo", "/"))
                .andExpect(status().isSeeOther())
                .andExpect(redirectedUrl("/"));

        // then: 현재 언어와 표시 문구가 모두 한국어로 복구됨
        assertLocalizedPage(
                session,
                "/login",
                "ko",
                "초대 코드로 계정 만들기"
        );
    }

    @Test
    @DisplayName("일회용 결과 화면의 비탐색 언어 변경은 204로 세션만 갱신한다")
    void inPlaceLanguageChoiceUpdatesSessionWithoutRedirecting() throws Exception {
        // given: 일회용 결과 화면을 보고 있는 익명 사용자 세션
        MockHttpSession session = new MockHttpSession();

        // when: 화면을 떠나지 않는 영어 전환을 CSRF 토큰과 함께 요청
        mockMvc.perform(post("/language")
                        .session(session)
                        .with(csrf())
                        .param("language", "en")
                        .param("returnTo", "/admin")
                        .param("inPlace", "true"))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        // then: 리다이렉트 없이 저장된 세션 언어가 다음 공개 화면에서 영어로 적용됨
        assertLocalizedPage(
                session,
                "/login",
                "en",
                "Create an account with an invitation code"
        );
    }

    @Test
    @DisplayName("언어 변경 POST는 CSRF 토큰이 없으면 세션과 DB를 변경하지 않는다")
    void languagePostWithoutCsrfDoesNotChangeState() throws Exception {
        // given: 한국어를 선호하는 ACTIVE 관리자와 인증된 세션
        AppUser admin = saveActiveAdmin("csrf-language-admin", "CSRF 언어 관리자");
        MockHttpSession session = login(admin.getLoginId(), RAW_PASSWORD);

        // when: CSRF 토큰 없이 영어 변경을 POST로 요청
        mockMvc.perform(post("/language")
                        .session(session)
                        .param("language", "en")
                        .param("returnTo", "/admin"))
                .andExpect(status().isForbidden());

        // then: DB 선호 언어와 현재 세션 화면이 모두 한국어로 유지됨
        assertThat(reload(admin).getPreferredLang()).isEqualTo("ko");
        assertLocalizedPage(
                session,
                "/admin",
                "ko",
                "오늘의 일정"
        );
    }

    @Test
    @DisplayName("언어 변경은 GET으로 수행할 수 없다")
    void languageCannotBeChangedWithGet() throws Exception {
        // given: 한국어를 선호하는 ACTIVE 관리자와 인증된 세션
        AppUser admin = saveActiveAdmin("get-language-admin", "GET 언어 관리자");
        MockHttpSession session = login(admin.getLoginId(), RAW_PASSWORD);

        // when: 영어 변경을 GET 파라미터로 요청
        mockMvc.perform(get("/language")
                        .session(session)
                        .param("language", "en")
                        .param("returnTo", "/admin"))
                .andExpect(status().isForbidden());

        // then: DB 선호 언어와 세션 언어가 한국어로 유지됨
        assertThat(reload(admin).getPreferredLang()).isEqualTo("ko");
        assertLocalizedPage(
                session,
                "/admin",
                "ko",
                "오늘의 일정"
        );
    }

    @ParameterizedTest(name = "[{index}] 안전한 복귀 경로 {0}")
    @ValueSource(strings = {
            "/login",
            "/settings",
            "/settings?childId=42",
            "/settings?childId=9223372036854775807",
            "/coach",
            "/coach/schedule",
            "/coach/schedule?date=2026-09-15",
            "/coach/notices",
            "/coach/notices?page=2",
            "/coach/notices/42",
            "/parent/children/42",
            "/parent/children/42?stroke=FREESTYLE&distanceM=50",
            "/parent/children/42?stroke=BUTTERFLY&distanceM=200",
            "/parent/children/42/schedule?date=2026-09-15",
            "/parent/children/42/records",
            "/parent/children/42/records?tab=main&stroke=FREESTYLE&distanceM=50&page=0",
            "/parent/children/42/records?tab=main&stroke=BREASTSTROKE&distanceM=200&page=2",
            "/parent/children/42/records?tab=interval&stroke=BACKSTROKE&distanceM=25&page=3",
            "/parent/children/9223372036854775807/records?tab=interval&stroke=BUTTERFLY&distanceM=100&page=2147483647",
            "/admin/children",
            "/admin/children/new",
            "/admin/children/42",
            "/admin/children/42/edit",
            "/admin/notices",
            "/admin/notices/new",
            "/admin/notices?page=0",
            "/admin/notices?page=2",
            "/admin/notices/42",
            "/admin/notices/42/edit",
            "/admin/schedule",
            "/admin/schedule?date=2026-09-15",
            "/admin/schedule/closures",
            "/admin/schedule/closures?date=2026-09-15",
            "/admin/schedule/lessons",
            "/admin/schedule/lessons/new",
            "/admin/schedule/lessons/42",
            "/admin/schedule/lessons/42?date=2026-09-15",
            "/admin/schedule/lessons/42/end",
            "/admin/schedule/events",
            "/admin/schedule/events/new",
            "/admin/schedule/events/new?date=2026-09-15",
            "/admin/schedule/events/42",
            "/admin/schedule/events/42/edit",
            "/attendance",
            "/attendance?date=2026-09-15",
            "/attendance/lessons/42/occurrences/2026-09-15",
            "/records/main",
            "/records/main?measuredOn=2026-09-03&stroke=FREESTYLE&distanceM=50",
            "/records/main?measuredOn=2026-09-03&stroke=BREASTSTROKE&distanceM=200",
            "/records/main/history",
            "/records/main/history?page=2",
            "/records/main/history?page=0&measuredOn=&childName=&distanceM=&stroke=",
            "/records/main/history?page=2&measuredOn=2026-09-03&childName=%EA%B9%80+%26+Park&distanceM=50&stroke=FREESTYLE",
            "/records/main/history?page=0&measuredOn=&childName=O%27Brien&distanceM=&stroke=BACKSTROKE",
            "/records/main/42/edit",
            "/records/main/42/delete",
            "/records/interval",
            "/records/interval/history",
            "/records/interval/history?page=2",
            "/records/interval/history?page=0&performedOn=&childName=&distanceM=&stroke=",
            "/records/interval/history?page=2&performedOn=2026-09-03&childName=%EA%B9%80+%26+Park&distanceM=50&stroke=FREESTYLE_KICK",
            "/records/interval/history?page=0&performedOn=&childName=O%27Brien&distanceM=200&stroke=BACKSTROKE",
            "/records/interval/42/edit",
            "/records/interval/42/delete",
            "/parent/children/42/notices",
            "/parent/children/42/notices?page=0",
            "/parent/children/42/notices?page=2",
            "/parent/children/42/notices/24",
            "/parent/children/9223372036854775807/notices/9223372036854775807"
    })
    @DisplayName("언어 변경 후 화이트리스트 내부 경로는 그대로 복귀한다")
    void safeReturnPathsArePreserved(String returnTo) throws Exception {
        // given: 인증 정보가 없는 새 익명 세션
        MockHttpSession session = new MockHttpSession();

        // when: 허용된 내부 경로를 복귀 위치로 지정해 영어 변경을 요청
        MvcResult result = mockMvc.perform(post("/language")
                        .session(session)
                        .with(csrf())
                        .param("language", "en")
                        .param("returnTo", returnTo))
                .andExpect(status().isSeeOther())
                .andReturn();

        // then: 303 응답의 Location이 요청한 안전한 경로와 일치함
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo(returnTo);
    }

    @Test
    @DisplayName("한글 이름 검색어가 길어도 언어 전환 후 네 가지 검색 조건을 유지한다")
    void longEncodedStudentNameSearchSurvivesLanguageChange() throws Exception {
        // given: 100자 한글 이름을 인코딩해 기존 128자 제한을 넘는 안전한 기록 검색 경로
        String encodedName = URLEncoder.encode("김".repeat(100), StandardCharsets.UTF_8);
        String returnTo = "/records/main/history?page=3&measuredOn=2026-09-03&childName="
                + encodedName + "&distanceM=100&stroke=BUTTERFLY";
        MockHttpSession session = new MockHttpSession();

        // when: 검색 화면을 복귀 경로로 지정해 영어로 전환
        MvcResult result = mockMvc.perform(post("/language").session(session).with(csrf())
                        .param("language", "en").param("returnTo", returnTo))
                .andExpect(status().isSeeOther()).andReturn();

        // then: 긴 이름을 잘라내거나 검색을 초기화하지 않고 안전한 원래 URL로 복귀
        assertThat(returnTo.length()).isGreaterThan(128).isLessThanOrEqualTo(1400);
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo(returnTo);
    }

    @Test
    @DisplayName("기록 검색 복귀 경로도 1400자를 넘으면 홈으로 대체한다")
    void oversizedRecordSearchReturnPathFallsBackToHome() throws Exception {
        // given: 기록 검색 경로의 확장된 길이 제한도 넘는 검색어
        String returnTo = "/records/main/history?page=0&measuredOn=&childName=" + "a".repeat(1400)
                + "&distanceM=&stroke=";
        MockHttpSession session = new MockHttpSession();

        // when: 지나치게 긴 복귀 URL을 포함해 언어 전환을 요청
        MvcResult result = mockMvc.perform(post("/language").session(session).with(csrf())
                        .param("language", "en").param("returnTo", returnTo))
                .andExpect(status().isSeeOther()).andReturn();

        // then: 무제한 URL을 응답 헤더에 반영하지 않고 홈으로 복귀
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/");
    }

    @Test
    @DisplayName("삭제된 반복수업 수정 경로는 언어 변경 후 홈으로 복귀한다")
    void removedRecurringLessonEditReturnPathFallsBackToHome() throws Exception {
        // given: 더 이상 제공하지 않는 반복수업 수정 화면의 과거 경로
        String removedEditPath = "/admin/schedule/lessons/42/edit";
        MockHttpSession session = new MockHttpSession();

        // when: 삭제된 경로를 복귀 위치로 지정해 영어 변경을 요청
        MvcResult result = mockMvc.perform(post("/language")
                        .session(session)
                        .with(csrf())
                        .param("language", "en")
                        .param("returnTo", removedEditPath))
                .andExpect(status().isSeeOther())
                .andReturn();

        // then: 존재하지 않는 수정 화면 대신 안전한 홈 경로로 복귀함
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/");
    }

    @ParameterizedTest(name = "[{index}] 위험한 복귀 경로 {0}")
    @ValueSource(strings = {
            "https://evil.example/path",
            "//evil.example/path",
            "/\\evil.example/path",
            "/parent/../admin",
            "/parent/%2e%2e/admin",
            "/settings?childId=0",
            "/settings?childId=-1",
            "/settings?childId=01",
            "/settings?childId=not-a-number",
            "/settings?childId=10000000000000000000",
            "/settings?childId=42&childId=43",
            "/settings?childId=42&next=https://evil.example",
            "/settings?childId=42#fragment",
            "/coach/schedule?date=2026-09-15&next=https://evil.example",
            "/coach/notices?page=-1",
            "/coach/notices?page=1&next=https://evil.example",
            "/coach/notices/42/edit",
            "/coach/notices/42/delete",
            "/attendance?date=not-a-date",
            "/attendance?date=2026-09-15&next=https://evil.example",
            "/attendance?date=2026-09-15&date=2026-09-16",
            "/attendance?date=2026-09-15#fragment",
            "/parent/children/42/schedule",
            "/parent/children/42?stroke=UNKNOWN&distanceM=50",
            "/parent/children/42?stroke=FREESTYLE&distanceM=75",
            "/parent/children/42?distanceM=50&stroke=FREESTYLE",
            "/parent/children/42?stroke=FREESTYLE&distanceM=50&next=https://evil.example",
            "/parent/children/42/schedule?date=not-a-date",
            "/parent/children/42/schedule?date=2026-09-15&next=https://evil.example",
            "/parent/children/-1/records",
            "/parent/children/42/records/edit",
            "/parent/children/42/records?tab=other&stroke=FREESTYLE&distanceM=50&page=0",
            "/parent/children/42/records?tab=main&stroke=UNKNOWN&distanceM=50&page=0",
            "/parent/children/42/records?tab=interval&stroke=FREESTYLE_KICK&distanceM=50&page=0",
            "/parent/children/42/records?tab=main&stroke=FREESTYLE&distanceM=75&page=0",
            "/parent/children/42/records?tab=main&stroke=FREESTYLE&distanceM=50&page=-1",
            "/parent/children/42/records?tab=main&stroke=FREESTYLE&distanceM=50&page=0&next=https://evil.example",
            "/parent/children/42/records?tab=main&stroke=FREESTYLE&distanceM=50&page=0#fragment",
            "/parent/children/42/records?tab=main&stroke=FREESTYLE&distanceM=50&page=0&page=1",
            "/parent/children/42/records?tab=main&stroke=FREESTYLE&distanceM=50&page=0%0d%0aLocation:https://evil.example",
            "/admin/children/not-a-number",
            "/admin/children/42/delete",
            "/admin/notices?page=-1",
            "/admin/notices?page=+1",
            "/admin/notices?page=01",
            "/admin/notices?page=0&page=1",
            "/admin/notices?page=0&next=https://evil.example",
            "/admin/notices/0",
            "/admin/notices/-1",
            "/admin/notices/+1",
            "/admin/notices/01",
            "/admin/notices/not-a-number",
            "/admin/notices/42?next=https://evil.example",
            "/admin/notices/42/delete",
            "/admin/schedule?date=not-a-date",
            "/admin/schedule?date=2026-09-15&next=https://evil.example",
            "/admin/schedule/lessons/not-a-number",
            "/admin/schedule/lessons/42?date=not-a-date",
            "/admin/schedule/lessons/42?date=2026-09-15&next=https://evil.example",
            "/admin/schedule/lessons/42/delete",
            "/admin/schedule/events/not-a-number",
            "/admin/schedule/events/42/hide",
            "/admin/schedule/events/new?date=not-a-date",
            "/admin/schedule/events/new?date=2026-09-15&next=https://evil.example",
            "/attendance/lessons/not-a-number/occurrences/2026-09-15",
            "/attendance/lessons/42/occurrences/not-a-date",
            "/attendance/lessons/42/occurrences/2026-09-15?next=https://evil.example",
            "/records/main?measuredOn=2026-09-03&stroke=UNKNOWN&distanceM=50",
            "/records/main?measuredOn=2026-09-03&stroke=FREESTYLE&distanceM=75",
            "/records/main?measuredOn=2026-09-03&stroke=FREESTYLE&distanceM=50&next=https://evil.example",
            "/records/main/history?page=-1",
            "/records/main/history?page=1&next=https://evil.example",
            "/records/main/history?page=0&measuredOn=&childName=Kim&distanceM=&stroke=&next=https://evil.example",
            "/records/main/history?page=0&measuredOn=&childName=Kim&distanceM=&stroke=&childName=Park",
            "/records/main/history?page=0&measuredOn=&childName=Kim#fragment&distanceM=&stroke=",
            "/records/main/history?page=0&measuredOn=&childName=Kim%ZZ&distanceM=&stroke=",
            "/records/main/history?page=0&measuredOn=&childName=Kim%2&distanceM=&stroke=",
            "/records/main/history?page=0&measuredOn=&childName=Kim/Park&distanceM=&stroke=",
            "/records/main/history?page=0&measuredOn=not-a-date&childName=&distanceM=&stroke=",
            "/records/main/history?page=0&measuredOn=&childName=&distanceM=75&stroke=",
            "/records/main/history?page=0&measuredOn=&childName=&distanceM=&stroke=UNKNOWN",
            "/records/main/not-a-number/edit",
            "/records/main/42/delete?next=https://evil.example",
            "/records/interval/history?page=0&performedOn=&childName=Kim&distanceM=&stroke=&next=https://evil.example",
            "/records/interval/history?page=0&performedOn=&childName=Kim#fragment&distanceM=&stroke=",
            "/records/interval/history?page=0&performedOn=&childName=Kim%ZZ&distanceM=&stroke=",
            "/records/interval/history?page=0&performedOn=&childName=&distanceM=75&stroke=",
            "/records/interval/history?page=0&performedOn=&childName=&distanceM=&stroke=UNKNOWN",
            "/records/interval/not-a-number/edit",
            "/records/interval/42/delete?next=https://evil.example",
            "/parent/children/42/notices?page=-1",
            "/parent/children/42/notices?page=+1",
            "/parent/children/42/notices?page=01",
            "/parent/children/42/notices?page=0&page=1",
            "/parent/children/42/notices?page=0&next=https://evil.example",
            "/parent/children/0/notices",
            "/parent/children/-1/notices",
            "/parent/children/+1/notices",
            "/parent/children/01/notices",
            "/parent/children/not-a-number/notices",
            "/parent/children/42/notices/0",
            "/parent/children/42/notices/-1",
            "/parent/children/42/notices/+1",
            "/parent/children/42/notices/01",
            "/parent/children/42/notices/not-a-number",
            "/parent/children/42/notices/24?next=https://evil.example",
            "/parent/children/42/notices/24/delete",
            "/login\r\nLocation: https://evil.example"
    })
    @DisplayName("외부·프로토콜상대·역슬래시·도트세그먼트·제어문자 복귀 경로는 홈으로 대체한다")
    void unsafeReturnPathsFallBackToHome(String returnTo) throws Exception {
        // given: 인증 정보가 없는 새 익명 세션
        MockHttpSession session = new MockHttpSession();

        // when: 오픈 리다이렉트나 경로 탐색으로 해석될 수 있는 복귀 경로로 언어 변경을 요청
        MvcResult result = mockMvc.perform(post("/language")
                        .session(session)
                        .with(csrf())
                        .param("language", "en")
                        .param("returnTo", returnTo))
                .andExpect(status().isSeeOther())
                .andReturn();

        // then: 위험한 값은 응답에 사용되지 않고 홈 경로만 Location으로 반환됨
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/");
        assertThat(result.getResponse().getHeader("Location")).doesNotContain("evil.example");
    }

    @Test
    @DisplayName("로그인 전 명시적 언어 선택은 세션 교체 후 계정 선호 언어를 덮어쓴다")
    void explicitPreLoginChoiceOverridesPersistedPreferenceAfterSessionRotation()
            throws Exception {
        // given: DB에는 한국어를 선호하지만 로그인 전 영어를 명시적으로 선택한 관리자 세션
        AppUser admin = saveActiveAdmin("explicit-language-admin", "명시 선택 관리자");
        MockHttpSession session = new MockHttpSession();
        changeLanguage(session, "en", "/login");
        String sessionIdBeforeLogin = session.getId();

        // when: 같은 세션에서 실제 로그인 폼을 성공적으로 제출
        MvcResult loginResult = mockMvc.perform(post("/login")
                        .session(session)
                        .with(csrf())
                        .param("loginId", admin.getLoginId())
                        .param("password", RAW_PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin"))
                .andExpect(authenticated().withUsername(admin.getLoginId()).withRoles("ADMIN"))
                .andReturn();

        // then: 로그인 세션 ID는 교체되어도 명시 선택이 DB와 화면에 영어로 반영됨
        MockHttpSession authenticatedSession = sessionFrom(loginResult);
        assertThat(authenticatedSession.getId()).isNotEqualTo(sessionIdBeforeLogin);
        assertThat(reload(admin).getPreferredLang()).isEqualTo("en");
        assertLocalizedPage(
                authenticatedSession,
                "/admin",
                "en",
                "View full schedule"
        );
    }

    @Test
    @DisplayName("명시적 선택 없이 로그인하면 DB의 선호 언어를 복원한다")
    void loginWithoutExplicitChoiceRestoresPersistedPreference() throws Exception {
        // given: DB에 영어 선호가 저장된 ACTIVE 관리자
        AppUser admin = saveActiveAdmin("persisted-language-admin", "저장 언어 관리자");
        admin.changePreferredLanguage("en");
        appUserRepository.saveAndFlush(admin);

        // when: 익명 세션에서 별도 언어 선택 없이 로그인
        MockHttpSession session = login(admin.getLoginId(), RAW_PASSWORD);

        // then: DB의 영어 선호가 인증 세션과 관리자 화면에 복원됨
        assertThat(reload(admin).getPreferredLang()).isEqualTo("en");
        assertLocalizedPage(
                session,
                "/admin",
                "en",
                "View full schedule"
        );
    }

    @Test
    @DisplayName("인증 중 언어 변경은 principal 계정에만 저장되고 재로그인 시 복원된다")
    void authenticatedChangeUsesPrincipalAndSurvivesRelogin() throws Exception {
        // given: 한국어를 선호하는 현재 관리자와 변경되어서는 안 될 다른 관리자
        AppUser current = saveActiveAdmin("current-language-admin", "현재 관리자");
        AppUser other = saveActiveAdmin("other-language-admin", "다른 관리자");
        MockHttpSession session = login(current.getLoginId(), RAW_PASSWORD);

        // when: 다른 사용자 ID를 요청 값에 끼워 넣고 영어로 변경한 뒤 로그아웃·재로그인
        mockMvc.perform(post("/language")
                        .session(session)
                        .with(csrf())
                        .param("language", "en")
                        .param("returnTo", "/admin")
                        .param("userId", other.getId().toString()))
                .andExpect(status().isSeeOther())
                .andExpect(redirectedUrl("/admin"));
        assertLocalizedPage(
                session,
                "/admin",
                "en",
                "View full schedule"
        );
        mockMvc.perform(post("/logout").session(session).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?logout"));
        MockHttpSession reloggedInSession = login(current.getLoginId(), RAW_PASSWORD);

        // then: principal의 계정만 영어로 저장되고 다른 계정은 불변이며 새 세션에도 영어가 복원됨
        assertThat(reload(current).getPreferredLang()).isEqualTo("en");
        assertThat(reload(other).getPreferredLang()).isEqualTo("ko");
        assertLocalizedPage(
                reloggedInSession,
                "/admin",
                "en",
                "View full schedule"
        );
    }

    @Test
    @DisplayName("초대 완료 전 선택한 언어는 세션 교체 후에도 학부모 계정에 저장된다")
    void invitationCompletionPersistsExplicitLanguageWithoutAFormField() throws Exception {
        // given: 영어를 명시적으로 선택한 익명 세션과 초대 대기 학부모
        IssuedInvitation issued = Objects.requireNonNull(transactionTemplate.execute(status ->
                parentInvitationService.createInvitedParentAndIssue(
                        "English Parent",
                        null,
                        null
                )
        ));
        MockHttpSession session = new MockHttpSession();
        changeLanguage(session, "en", "/invitations/complete");

        // when: 초대 검증으로 세션 ID가 교체된 뒤 언어 폼 필드 없이 계정 설정을 완료
        mockMvc.perform(post("/invitations/complete/verify")
                        .session(session)
                        .with(csrf())
                        .param("invitationCode", issued.getInvitationCode()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/invitations/complete/account"));
        InvitationCompletionGrant grant = (InvitationCompletionGrant) session.getAttribute(
                InvitationCompletionController.INVITATION_COMPLETION_GRANT_SESSION_ATTRIBUTE
        );
        assertThat(grant).isNotNull();
        mockMvc.perform(post("/invitations/complete/account")
                        .session(session)
                        .with(csrf())
                        .param("flowId", grant.getFlowId())
                        .param("loginId", "english.parent")
                        .param("password", RAW_PASSWORD)
                        .param("passwordConfirmation", RAW_PASSWORD)
                        .param("preferredLanguage", "ko"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?invitationCompleted"));

        // then: 요청으로 조작한 필드가 아닌 세션의 명시 선택이 DB에 영어로 저장되고 완료 화면에 유지됨
        AppUser parent = appUserRepository.findById(issued.getParentId()).orElseThrow();
        assertThat(parent.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(parent.getPreferredLang()).isEqualTo("en");
        assertLocalizedPage(
                session,
                "/login?invitationCompleted",
                "en",
                "Your account is ready. Log in with your new login ID and password."
        );
    }

    private void changeLanguage(MockHttpSession session, String language, String returnTo)
            throws Exception {
        mockMvc.perform(post("/language")
                        .session(session)
                        .with(csrf())
                        .param("language", language)
                        .param("returnTo", returnTo))
                .andExpect(status().isSeeOther())
                .andExpect(redirectedUrl(returnTo));
    }

    private MockHttpSession login(String loginId, String rawPassword) throws Exception {
        MvcResult result = mockMvc.perform(post("/login")
                        .with(csrf())
                        .param("loginId", loginId)
                        .param("password", rawPassword))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin"))
                .andExpect(authenticated().withUsername(loginId).withRoles("ADMIN"))
                .andReturn();
        return sessionFrom(result);
    }

    private MockHttpSession sessionFrom(MvcResult result) {
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        assertThat(session).isNotNull();
        return session;
    }

    private AppUser saveActiveAdmin(String loginId, String name) {
        return appUserRepository.saveAndFlush(
                AppUser.createAdmin(
                        loginId,
                        passwordEncoder.encode(RAW_PASSWORD),
                        name
                )
        );
    }

    private AppUser reload(AppUser user) {
        return appUserRepository.findById(user.getId()).orElseThrow();
    }

    private void assertLocalizedPage(
            MockHttpSession session,
            String path,
            String language,
            String expectedText
    ) throws Exception {
        mockMvc.perform(get(path).session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<html lang=\"" + language + "\"")))
                .andExpect(content().string(containsString(expectedText)))
                .andExpect(content().string(not(containsString("#{"))));
    }
}
