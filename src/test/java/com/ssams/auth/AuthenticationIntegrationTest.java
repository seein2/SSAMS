package com.ssams.auth;

import com.ssams.TestcontainersConfiguration;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(OutputCaptureExtension.class)
@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest
@DisplayName("세션 로그인 및 역할 권한 통합 테스트")
class AuthenticationIntegrationTest {

	private static final String GENERIC_LOGIN_ERROR = "아이디 또는 비밀번호를 확인해 주세요.";

	@Autowired
	MockMvc mockMvc;

	@Autowired
	AppUserRepository appUserRepository;

	@Autowired
	AccountInvitationRepository accountInvitationRepository;

	@Autowired
	ChildRepository childRepository;

	@Autowired
	PasswordEncoder passwordEncoder;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@BeforeEach
	void cleanDatabase() {
		// FK 제약을 지키기 위해 초대와 자녀를 먼저 삭제한다.
		accountInvitationRepository.deleteAllInBatch();
		childRepository.deleteAllInBatch();
		appUserRepository.deleteAllInBatch();
	}

	@Test
	@DisplayName("ACTIVE ADMIN은 BCrypt 비밀번호로 로그인하고 세션에 비밀번호를 남기지 않는다")
	void activeAdminCanLogInAndOnlyAnEncodedPasswordIsStored() throws Exception {
		// given: BCrypt로 비밀번호를 저장한 ACTIVE 관리자 계정
		String loginId = "active-admin";
		String rawPassword = "Admin-password-123!";
		AppUser admin = saveActiveAdmin(loginId, rawPassword);

		// when: 실제 DB의 password_hash 컬럼을 조회
		String storedPassword = jdbcTemplate.queryForObject(
			"SELECT password_hash FROM app_user WHERE id = ?",
			String.class,
			admin.getId()
		);

		// then: 평문이 아닌 BCrypt 해시가 저장됨
		assertThat(storedPassword)
			.isNotEqualTo(rawPassword)
			.doesNotContain(rawPassword)
			.startsWith("{bcrypt}");
		assertThat(passwordEncoder.matches(rawPassword, storedPassword)).isTrue();

		// when: 올바른 로그인 ID와 비밀번호로 로그인 요청
		MvcResult result = mockMvc.perform(post("/login")
				.with(csrf())
				.param("loginId", loginId)
				.param("password", rawPassword))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/admin"))
			.andExpect(authenticated().withUsername(loginId).withRoles("ADMIN"))
			.andReturn();

		// then: 관리자 화면으로 이동하고 세션 principal의 비밀번호 해시는 제거됨
		SsamsPrincipal principal = extractPrincipal(result);
		assertThat(principal.getUserId()).isEqualTo(admin.getId());
		assertThat(principal.getPassword()).isNull();
	}

	@Test
	@DisplayName("ACTIVE COACH는 COACH 영역만 이용할 수 있다")
	void activeCoachCanUseCoachAreaButCannotUseOtherArea() throws Exception {
		// given: ACTIVE 강사 계정
		String loginId = "active-coach";
		String rawPassword = "Coach-password-123!";
		saveActiveCoach(loginId, rawPassword);

		// when: 강사 계정으로 로그인
		MockHttpSession session = login(loginId, rawPassword, "/coach", "COACH");

		// then: 강사 화면에는 접근할 수 있음
		mockMvc.perform(get("/coach").session(session))
				.andExpect(status().isOk())
				.andExpect(content().string(containsString("<h1>홈</h1>")));

		// when: 관리자 화면에 접근
		// then: ADMIN 권한이 없어 거부됨
		mockMvc.perform(get("/admin").session(session))
				.andExpect(status().isForbidden())
				.andExpect(forwardedUrl("/access-denied"));

		// when: 학부모 화면에 접근
		// then: PARENT 권한이 없어 거부됨
		mockMvc.perform(get("/parent").session(session))
				.andExpect(status().isForbidden())
				.andExpect(forwardedUrl("/access-denied"));
	}

	@Test
	@DisplayName("ACTIVE PARENT는 PARENT 영역만 이용할 수 있다")
	void activeParentCanUseParentAreaButCannotUseOtherArea() throws Exception {
		// given: 비밀번호 설정을 완료하고 대표 자녀가 연결된 ACTIVE 학부모 계정
		String loginId = "active-parent";
		String rawPassword = "Parent-password-123!";
		AppUser parent = saveActiveParent(loginId, rawPassword);
		Child child = childRepository.saveAndFlush(Child.create(parent, "인증 테스트 학생"));

		// when: 학부모 계정으로 로그인
		MockHttpSession session = login(loginId, rawPassword, "/parent", "PARENT");

		// then: 학부모 진입 경로는 대표 자녀 홈으로 이동함
		mockMvc.perform(get("/parent").session(session))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/parent/children/" + child.getId()));
		mockMvc.perform(get("/parent/children/{childId}", child.getId()).session(session))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("인증 테스트 학생")));

		// when: 관리자 화면에 GET 요청
		// then: 권한이 없어 403 화면으로 전달됨
		mockMvc.perform(get("/admin").session(session))
			.andExpect(status().isForbidden())
			.andExpect(forwardedUrl("/access-denied"));

		// when: 유효한 CSRF 토큰으로 관리자 영역에 POST 요청
		// then: CSRF 검사는 통과하지만 ADMIN 권한이 없어 403으로 거부됨
		mockMvc.perform(post("/admin/settings").session(session).with(csrf()))
			.andExpect(status().isForbidden())
			.andExpect(forwardedUrl("/access-denied"));

		// when: 강사 화면에 GET 요청
		// then: COACH 권한이 없어 403 화면으로 전달됨
		mockMvc.perform(get("/coach").session(session))
			.andExpect(status().isForbidden())
			.andExpect(forwardedUrl("/access-denied"));
	}

	@Test
	@DisplayName("접근 거부 화면은 GET과 POST 모두 403을 반환한다")
	void accessDeniedPageSupportsGetAndPostForwards() throws Exception {
		// given: 별도의 로그인 상태가 필요 없는 공통 접근 거부 화면

		// when: GET 방식으로 접근 거부 화면 요청
		// then: 안내 문구가 포함된 403 화면이 반환됨
		mockMvc.perform(get("/access-denied"))
			.andExpect(status().isForbidden())
			.andExpect(content().string(containsString("이 화면에 접근할 권한이 없습니다.")));

		// when: 유효한 CSRF 토큰을 포함해 POST 방식으로 접근 거부 화면 요청
		// then: 원래 요청 방식이 POST여도 동일한 403 화면이 반환됨
		mockMvc.perform(post("/access-denied").with(csrf()))
			.andExpect(status().isForbidden())
			.andExpect(content().string(containsString("이 화면에 접근할 권한이 없습니다.")));
	}

	@Test
	@DisplayName("ADMIN은 PARENT 영역에 접근할 수 없다")
	void adminCannotUseParentArea() throws Exception {
		// given: ACTIVE 관리자 계정과 로그인 세션
		String loginId = "separated-admin";
		String rawPassword = "Admin-password-456!";
		saveActiveAdmin(loginId, rawPassword);

		MockHttpSession session = login(loginId, rawPassword, "/admin", "ADMIN");

		// when: 관리자가 학부모 화면에 접근
		// then: PARENT 권한이 없어 403 화면으로 전달됨
		mockMvc.perform(get("/parent").session(session))
			.andExpect(status().isForbidden())
			.andExpect(forwardedUrl("/access-denied"));
	}

	@Test
	@DisplayName("ADMIN은 COACH 영역에 접근할 수 있다")
	void adminCanUseCoachArea() throws Exception {
		// given: ACTIVE 관리자 계정과 로그인 세션
		String loginId = "admin-coach";
		String rawPassword = "Admin-password-789!";
		saveActiveAdmin(loginId, rawPassword);

		MockHttpSession session = login(loginId, rawPassword, "/admin", "ADMIN");

		// when: 관리자가 강사 화면에 접근
		// then: 강사 화면에 접근할 수 있음
		mockMvc.perform(get("/coach").session(session))
				.andExpect(status().isOk())
				.andExpect(content().string(containsString("<h1>홈</h1>")));
	}

	@Test
	@DisplayName("관리자 메뉴는 강사 경로 없이 관리자·학생 관리·일정 관리 순서를 사용한다")
	void adminNavigationOmitsCoachAndUsesRequestedLabelsAndOrder() throws Exception {
		// given: 관리자 화면에 접근할 수 있는 ACTIVE 관리자 세션
		String loginId = "navigation-admin";
		String rawPassword = "Navigation-password-123!";
		saveActiveAdmin(loginId, rawPassword);
		MockHttpSession session = login(loginId, rawPassword, "/admin", "ADMIN");

		// when: 관리자가 관리자 홈을 조회
		MvcResult result = mockMvc.perform(get("/admin").session(session))
			.andExpect(status().isOk())
			.andReturn();
		String html = result.getResponse().getContentAsString();
		int navigationStart = html.indexOf("<nav class=\"app-navigation\"");
		int navigationEnd = html.indexOf("</nav>", navigationStart);
		String navigationHtml = html.substring(navigationStart, navigationEnd);

		// then: 강사 경로 없이 관리자·학생 관리·일정 관리 순서이고 통합 목록 링크를 사용함
		int adminIndex = navigationHtml.indexOf("app-navigation-icon--admin");
		int coachIndex = navigationHtml.indexOf("app-navigation-icon--coach");
		int childrenIndex = navigationHtml.indexOf("app-navigation-icon--children");
		int lessonIndex = navigationHtml.indexOf("app-navigation-icon--schedule");
		assertThat(adminIndex).isGreaterThanOrEqualTo(0);
		assertThat(coachIndex).isEqualTo(-1);
		assertThat(childrenIndex).isGreaterThan(adminIndex);
		assertThat(lessonIndex).isGreaterThan(childrenIndex);
		assertThat(navigationHtml)
			.contains(
					"data-i18n-ko=\"관리자\" data-i18n-en=\"Admin\"",
					"data-i18n-ko=\"학생 관리\" data-i18n-en=\"Students\"",
				"data-i18n-ko=\"일정 관리\" data-i18n-en=\"Schedule\"",
				"href=\"/admin/children\"",
				"href=\"/admin/schedule\""
			)
			.doesNotContain(
					"data-i18n-ko=\"강사\" data-i18n-en=\"Coach\"",
					"href=\"/coach\"",
					"href=\"/admin/children/new\"",
				"href=\"/admin/schedule/lessons\"",
				"href=\"/admin/schedule/events\""
			);
		assertThat(html)
			.contains(
				"href=\"/css/admin-app.css\"",
				"class=\"admin-dashboard-page\"",
				"오늘의 일정",
				"출석관리"
			)
			.doesNotContain(
				"class=\"eyebrow\"",
				"class=\"admin-quick-actions\"",
				"href=\"/admin/children/new\""
			);
	}

	@Test
	@DisplayName("익명 사용자는 보호 영역 접근 시 로그인 화면으로 이동한다")
	void anonymousUsersAreRedirectedToLogin() throws Exception {
		// given: 로그인하지 않은 익명 사용자의 빈 세션
		MockHttpSession anonymousSession = new MockHttpSession();

		// when: 민감할 수 있는 쿼리와 함께 관리자 화면에 접근
		// then: 로그인 화면으로 이동하며 원래 요청은 세션에 저장되지 않음
		mockMvc.perform(get("/admin")
				.session(anonymousSession)
				.queryParam("childName", "PRIVATE-CHILD-NAME"))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/login"))
			.andExpect(unauthenticated());
		assertThat(anonymousSession.getAttribute("SPRING_SECURITY_SAVED_REQUEST")).isNull();

		// when: 세션 없이 강사 화면에 접근
		// then: 로그인 화면으로 이동함
		mockMvc.perform(get("/coach"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/login"))
				.andExpect(unauthenticated());

		// when: 세션 없이 학부모 화면에 접근
		// then: 로그인 화면으로 이동함
		mockMvc.perform(get("/parent"))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/login"))
			.andExpect(unauthenticated());
	}

	@DisplayName("ACTIVE가 아닌 계정은 로그인할 수 없다")
	@ParameterizedTest(name = "[{index}] {0} 상태 계정은 로그인에 실패한다")
	@EnumSource(value = UserStatus.class, names = {"INVITED", "SUSPENDED", "WITHDRAWN"})
	void nonActiveAccountsCannotLogIn(UserStatus status) throws Exception {
		// given: 현재 실행 차수의 비활성 상태를 가진 계정
		String loginId = "non-active-" + status.name().toLowerCase();
		String rawPassword = "Non-active-password-123!";
		saveUserWithStatus(loginId, rawPassword, status);

		// when: 올바른 비밀번호로 로그인 요청
		// then: 인증되지 않고 동일한 로그인 실패 화면으로 이동함
		mockMvc.perform(post("/login")
				.with(csrf())
				.param("loginId", loginId)
				.param("password", rawPassword))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/login?error"))
			.andExpect(unauthenticated());
	}

	@ParameterizedTest(name = "[{index}] {0} 계정의 정지된 세션은 접근이 거부된다")
	@EnumSource(UserRole.class)
	@DisplayName("로그인 후 계정이 정지되면 모든 역할의 기존 세션은 접근할 수 없다")
	void suspendedAccountCannotUseExistingSession(UserRole role) throws Exception {
		// given: 활성 계정으로 로그인한 뒤 DB에서 상태를 정지로 바꾼 기존 세션
		String loginId = "suspended-session-" + role.name().toLowerCase();
		String password = "Session-password-123!";
		AppUser user = switch (role) {
			case ADMIN -> saveActiveAdmin(loginId, password);
			case COACH -> saveActiveCoach(loginId, password);
			case PARENT -> saveActiveParent(loginId, password);
		};
		String roleHome = switch (role) {
			case ADMIN -> "/admin";
			case COACH -> "/coach";
			case PARENT -> "/parent";
		};
		MockHttpSession session = login(loginId, password, roleHome, role.name());
		user.suspend();
		appUserRepository.saveAndFlush(user);

		// when: 기존 세션으로 홈과 역할별 화면 및 설정에 접근
		// then: 세 경로 모두 상태 검사에서 403으로 거부됨
		for (String path : new String[] {"/", roleHome, "/settings"}) {
			mockMvc.perform(get(path).session(session))
				.andExpect(status().isForbidden())
				.andExpect(forwardedUrl("/access-denied"));
		}

		// when: 정지된 세션으로 로그아웃
		// then: 세션을 종료하고 로그인 화면으로 이동할 수 있음
		mockMvc.perform(post("/logout").session(session).with(csrf()))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/login?logout"));
	}

	@Test
	@DisplayName("로그인 후 탈퇴한 관리자 계정은 기존 세션으로 요청할 수 없다")
	void withdrawnAdminCannotUseExistingSession() throws Exception {
		// given: 관리자 로그인 후 DB에서 탈퇴로 바뀐 계정
		String loginId = "withdrawn-session-admin";
		String password = "Session-password-123!";
		AppUser admin = saveActiveAdmin(loginId, password);
		MockHttpSession session = login(loginId, password, "/admin", "ADMIN");
		admin.withdraw();
		appUserRepository.saveAndFlush(admin);

		// when: 기존 세션으로 관리자 화면 조회와 변경 요청을 실행
		// then: 관리자 역할이 세션에 남아 있어도 두 요청 모두 403으로 거부됨
		mockMvc.perform(get("/admin").session(session))
			.andExpect(status().isForbidden())
			.andExpect(forwardedUrl("/access-denied"));
		mockMvc.perform(post("/admin/children").session(session).with(csrf()))
			.andExpect(status().isForbidden())
			.andExpect(forwardedUrl("/access-denied"));
	}

	@Test
	@DisplayName("존재하지 않는 계정과 틀린 비밀번호는 같은 오류를 보여준다")
	void unknownAccountAndWrongPasswordUseTheSameGenericFailure() throws Exception {
		// given: DB에 존재하는 ACTIVE 관리자 계정
		String loginId = "known-admin";
		String rawPassword = "Known-password-123!";
		saveActiveAdmin(loginId, rawPassword);

		// when: 존재하는 계정에 틀린 비밀번호로 로그인
		// then: 구체적인 실패 이유 없이 공통 실패 URL로 이동함
		mockMvc.perform(post("/login")
				.with(csrf())
				.param("loginId", loginId)
				.param("password", "wrong-password"))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/login?error"))
			.andExpect(unauthenticated());

		// when: 존재하지 않는 계정으로 로그인
		// then: 틀린 비밀번호와 동일한 실패 URL로 이동함
		mockMvc.perform(post("/login")
				.with(csrf())
				.param("loginId", "unknown-account")
				.param("password", "wrong-password"))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/login?error"))
			.andExpect(unauthenticated());

		// when: 로그인 실패 화면을 조회
		// then: 계정 존재 여부나 내부 예외를 노출하지 않는 공통 문구가 표시됨
		mockMvc.perform(get("/login").queryParam("error", ""))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString(GENERIC_LOGIN_ERROR)))
			.andExpect(content().string(not(containsString("unknown-account"))))
			.andExpect(content().string(not(containsString("DisabledException"))));
	}

	@Test
	@DisplayName("로그인과 로그아웃 POST 요청은 CSRF 토큰으로 보호된다")
	void csrfProtectsLoginAndLogout() throws Exception {
		// given: ACTIVE 관리자 계정
		String loginId = "csrf-admin";
		String rawPassword = "Csrf-password-123!";
		saveActiveAdmin(loginId, rawPassword);

		// when: CSRF 토큰 없이 로그인 요청
		// then: 요청이 403으로 거부되고 인증되지 않음
		mockMvc.perform(post("/login")
				.param("loginId", loginId)
				.param("password", rawPassword))
			.andExpect(status().isForbidden())
			.andExpect(unauthenticated());

		// given: CSRF 토큰을 사용해 정상 로그인한 세션
		MockHttpSession session = login(loginId, rawPassword, "/admin", "ADMIN");

		// when: CSRF 토큰 없이 로그아웃 요청
		// then: 요청이 거부되고 기존 세션은 유지됨
		mockMvc.perform(post("/logout").session(session))
			.andExpect(status().isForbidden());
		assertThat(session.isInvalid()).isFalse();

		// when: 유효한 CSRF 토큰으로 로그아웃 요청
		// then: 로그아웃 화면으로 이동하고 세션이 무효화됨
		mockMvc.perform(post("/logout").session(session).with(csrf()))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/login?logout"))
			.andExpect(unauthenticated());
		assertThat(session.isInvalid()).isTrue();
	}

	@Test
	@DisplayName("로그인 실패 화면은 일반 오류를 두 자격증명 필드와 연결한다")
	void failedLoginConnectsGenericErrorToBothCredentialFields() throws Exception {
		// given: 자격증명 확인에 실패했다는 일반 오류 쿼리가 있는 로그인 화면 요청
		var failedLoginPage = get("/login").queryParam("error", "");

		// when: 로그인 실패 화면을 렌더링
		MvcResult result = mockMvc.perform(failedLoginPage)
			.andExpect(status().isOk())
			.andReturn();

		// then: 텍스트 오류가 두 입력 필드의 접근 가능한 오류 설명으로 연결됨
		assertThat(result.getResponse().getContentAsString())
			.contains(
				"<label for=\"loginId\"",
				"<label for=\"password\"",
				"id=\"login-error\" class=\"alert error\" role=\"alert\"",
				"data-submit-status-target=\"login-submit-status\"",
				"id=\"login-submit-status\" class=\"field-help submit-status\" role=\"status\"",
				"aria-atomic=\"true\" data-submit-status"
			)
			.containsPattern("<input[^>]+id=\"loginId\"[^>]+aria-invalid=\"true\"[^>]+aria-describedby=\"login-error\"[^>]*>")
			.containsPattern("<input[^>]+id=\"password\"[^>]+aria-invalid=\"true\"[^>]+aria-describedby=\"login-error\"[^>]*>");
	}

	@Test
	@DisplayName("로그인 화면에서 초대 코드를 받은 학부모가 계정 설정 화면으로 이동한다")
	void loginPageLinksToInvitationCompletion() throws Exception {
		// given: 관리자에게 초대 코드를 받은 익명 학부모

		// when: 사이트의 로그인 화면에 접근
		MvcResult result = mockMvc.perform(get("/login"))
			.andExpect(status().isOk())
			.andReturn();

		// then: 초대 화면으로 이동할 수 있고 언어 선택은 로그인 제목 아래에 표시됨
		String html = result.getResponse().getContentAsString();
		assertThat(html.substring(0, html.indexOf("</header>"))).doesNotContain("language-switcher");
		assertThat(html.substring(html.indexOf("id=\"auth-page-title\""), html.indexOf("action=\"/login\"")))
			.contains("class=\"language-switcher\"", ">KO</button>", ">EN</button>");
		assertThat(html)
			.contains(
				"href=\"/css/auth-app.css\"",
				"auth-app-page auth-login-page",
				"class=\"site-header\"",
				"class=\"site-logo\"",
				"alt=\"GU grow up\"",
				"초대 코드를 받으셨나요?",
				"href=\"/invitations/complete\"",
				"초대 코드로 계정 만들기"
			)
			.containsPattern("<img\\b[^>]*class=\"(?:[^\"]*\\s)?site-logo-image(?:\\s[^\"]*)?\"[^>]*>")
			.containsPattern("src=\"/images/gu-logo-[a-f0-9]{32}\\.png\"")
			.containsPattern("src=\"/images/gu-logo-dark-[a-f0-9]{32}\\.png\"")
			.doesNotContain(
				"로그인 ID와 비밀번호를 입력해 주세요.",
				"language-switcher-label",
				">SSAMS</a>"
			);
	}

	@Test
	@DisplayName("익명 사용자도 공통 헤더 로고 PNG를 조회할 수 있다")
	void anonymousUserCanLoadHeaderLogoImage() throws Exception {
		// given: 로그인하지 않은 사용자가 공통 헤더에서 요청하는 로고 이미지 경로

		// when: 인증 세션 없이 로고 이미지를 조회
		// then: 로그인 화면으로 이동하지 않고 PNG 리소스가 정상 제공됨
		mockMvc.perform(get("/images/gu-logo.png"))
			.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.IMAGE_PNG));
	}

	@Test
	@DisplayName("로그인한 사용자가 로그인 화면을 요청하면 역할별 홈 진입점으로 이동한다")
	void authenticatedUserCannotOpenLoginPageAgain() throws Exception {
		// given: 정상 로그인한 ACTIVE 관리자 세션
		String loginId = "login-page-admin";
		String rawPassword = "Login-page-password-123!";
		saveActiveAdmin(loginId, rawPassword);
		MockHttpSession session = login(loginId, rawPassword, "/admin", "ADMIN");

		// when: 인증 세션으로 로그인 화면을 다시 요청
		mockMvc.perform(get("/login").session(session))
			// then: 로그인 폼 대신 역할별 홈을 결정하는 루트 진입점으로 이동
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/"));
	}

	@Test
	@DisplayName("로그인 폼에는 CSRF 토큰이 포함된다")
	void renderedLoginFormContainsCsrfToken() throws Exception {
		// given: 별도 로그인 상태가 필요 없는 로그인 화면

		// when: 로그인 폼을 조회
		// then: 로그인 POST 대상과 자동 생성된 CSRF 필드가 포함됨
		mockMvc.perform(get("/login"))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(
				containsString("action=\"/login\""),
				containsString("name=\"_csrf\"")
				)));
	}

	@Test
	@DisplayName("관리자는 홈의 설정 링크에서 CSRF를 포함한 로그아웃 폼으로 접근한다")
	void adminHomeLinksToSettingsWithCsrfProtectedLogout() throws Exception {
		// given: ACTIVE 관리자 계정과 로그인 세션
		String loginId = "form-admin";
		String rawPassword = "Form-password-123!";
		saveActiveAdmin(loginId, rawPassword);
		MockHttpSession session = login(loginId, rawPassword, "/admin", "ADMIN");

		// when: 관리자 홈에서 설정 링크를 확인하고 설정 화면을 조회
		mockMvc.perform(get("/admin").session(session))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("href=\"/settings\"")));

		// then: 설정 화면에 로그아웃 POST 대상과 자동 생성된 CSRF 필드가 포함됨
		mockMvc.perform(get("/settings").session(session))
			.andExpect(status().isOk())
			.andExpect(content().string(allOf(
				containsString("action=\"/logout\""),
				containsString("name=\"_csrf\"")
			)));
	}

	@Test
	@DisplayName("로그인 성공 시 세션 ID를 교체한다")
	void loginChangesTheSessionIdToPreventSessionFixation() throws Exception {
		// given: ACTIVE 관리자 계정과 로그인 전 세션 ID
		String loginId = "session-admin";
		String rawPassword = "Session-password-123!";
		saveActiveAdmin(loginId, rawPassword);
		MockHttpSession session = new MockHttpSession();
		String sessionIdBeforeLogin = session.getId();

		// when: 기존 세션을 사용해 로그인
		MvcResult result = mockMvc.perform(post("/login")
				.session(session)
				.with(csrf())
				.param("loginId", loginId)
				.param("password", rawPassword))
			.andExpect(status().is3xxRedirection())
			.andExpect(authenticated())
			.andReturn();

		// then: 인증 세션의 ID가 로그인 전 ID와 다르게 교체됨
		MockHttpSession authenticatedSession =
			(MockHttpSession) result.getRequest().getSession(false);
		assertThat(authenticatedSession).isNotNull();
		assertThat(authenticatedSession.getId()).isNotEqualTo(sessionIdBeforeLogin);
	}

	@Test
	@DisplayName("보안 이벤트 로그와 오류 응답에 민감정보를 노출하지 않는다")
	void securityEventsDoNotExposeCredentialsSessionOrChildData(CapturedOutput output) throws Exception {
		// given: 로그나 응답에 절대 나타나면 안 되는 식별 가능한 테스트 값
		String loginId = "private-parent-login";
		String rawPassword = "RAW-PASSWORD-MUST-NOT-APPEAR";
		String wrongPassword = "WRONG-PASSWORD-MUST-NOT-APPEAR";
		String childName = "PRIVATE-CHILD-NAME";
		String healthNote = "PRIVATE-HEALTH-NOTE";
		String sessionIdMarker = "PRIVATE-SESSION-ID-MUST-NOT-APPEAR";
		AppUser parent = saveActiveParent(loginId, rawPassword);
		String encodedPassword = parent.getPasswordHash();

		// when: 틀린 비밀번호로 로그인을 시도해 로그인 실패 이벤트를 발생시킴
		MvcResult failure = mockMvc.perform(post("/login")
				.with(csrf())
				.param("loginId", loginId)
				.param("password", wrongPassword))
			.andExpect(status().is3xxRedirection())
			.andReturn();

		// when: 구분 가능한 세션 ID로 정상 로그인
		MockHttpSession initialSession = new MockHttpSession(null, sessionIdMarker);
		MvcResult login = mockMvc.perform(post("/login")
				.session(initialSession)
				.with(csrf())
				.param("loginId", loginId)
				.param("password", rawPassword))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/parent"))
			.andExpect(authenticated().withUsername(loginId).withRoles("PARENT"))
			.andReturn();
		MockHttpSession session = (MockHttpSession) login.getRequest().getSession(false);
		assertThat(session).isNotNull();

		// when: 자녀 개인정보를 쿼리에 넣어 권한 없는 관리자 화면에 접근
		MvcResult denial = mockMvc.perform(get("/admin")
				.session(session)
				.queryParam("childName", childName)
				.queryParam("healthNote", healthNote))
			.andExpect(status().isForbidden())
			.andReturn();

		// then: 로그에는 정규화된 보안 이벤트만 있고 민감정보는 없음
		assertThat(output.getAll())
			.contains("security_event=login_failure")
			.contains("security_event=access_denied area=admin")
			.doesNotContain(loginId)
			.doesNotContain(rawPassword)
			.doesNotContain(wrongPassword)
			.doesNotContain(encodedPassword)
			.doesNotContain(sessionIdMarker)
			.doesNotContain("JSESSIONID")
			.doesNotContain(childName)
			.doesNotContain(healthNote);

		// then: 로그인 실패 및 접근 거부 응답에도 민감정보가 없음
		assertThat(failure.getResponse().getContentAsString())
			.doesNotContain(loginId, rawPassword, wrongPassword);
		assertThat(denial.getResponse().getContentAsString())
			.doesNotContain(childName, healthNote, sessionIdMarker);
	}

	// 아래 메서드는 인증 테스트 데이터를 준비하기 위한 도우미다.
	// 실제 계정 기능에서는 계정 Service가 비밀번호 인코딩을 담당해야 한다.
	private AppUser saveActiveAdmin(String loginId, String rawPassword) {
		return appUserRepository.saveAndFlush(
			AppUser.createAdmin(loginId, passwordEncoder.encode(rawPassword), "테스트 관리자")
		);
	}

	private AppUser saveActiveCoach(String loginId, String rawPassword) {
		return appUserRepository.saveAndFlush(
				AppUser.createCoach(loginId, passwordEncoder.encode(rawPassword), "테스트 강사")
		);
	}

	private AppUser saveActiveParent(String loginId, String rawPassword) {
		// 자격증명이 없는 INVITED 학부모가 초대를 완료하는 상태 전이를 재현한다.
		AppUser parent = AppUser.createInvitedParent("테스트 학부모", null, null);
		parent.completeInvitation(loginId, passwordEncoder.encode(rawPassword));
		return appUserRepository.saveAndFlush(parent);
	}

	private AppUser saveUserWithStatus(String loginId, String rawPassword, UserStatus status) {
		// 상태별 로그인 거부를 검증할 수 있도록 요청받은 상태의 계정을 준비한다.
		String encodedPassword = passwordEncoder.encode(rawPassword);
		AppUser user;

		if (status == UserStatus.INVITED) {
			user = AppUser.createInvitedParent("초대 학부모", null, null);
		} else {
			user = AppUser.createAdmin(loginId, encodedPassword, "비활성 관리자");
			if (status == UserStatus.SUSPENDED) {
				user.suspend();
			} else if (status == UserStatus.WITHDRAWN) {
				user.withdraw();
			}
		}

		return appUserRepository.saveAndFlush(user);
	}

	private MockHttpSession 	login(
		String loginId,
		String rawPassword,
		String expectedTarget,
		String expectedRole
	) throws Exception {
		// 로그인 성공, 이동 경로와 역할을 검증한 뒤 인증된 세션을 반환한다.
		MvcResult result = mockMvc.perform(post("/login")
				.with(csrf())
				.param("loginId", loginId)
				.param("password", rawPassword))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl(expectedTarget))
			.andExpect(authenticated().withUsername(loginId).withRoles(expectedRole))
			.andReturn();

		MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
		assertThat(session).isNotNull();
		return session;
	}

	private SsamsPrincipal extractPrincipal(MvcResult result) {
		// HttpSession -> SecurityContext -> Authentication -> SsamsPrincipal 순서로 꺼낸다.
		MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
		assertThat(session).isNotNull();

		SecurityContext securityContext = (SecurityContext) session.getAttribute(
			HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY
		);
		assertThat(securityContext).isNotNull();
		assertThat(securityContext.getAuthentication().getPrincipal())
			.isInstanceOf(SsamsPrincipal.class);

		return (SsamsPrincipal) securityContext.getAuthentication().getPrincipal();
	}
}
