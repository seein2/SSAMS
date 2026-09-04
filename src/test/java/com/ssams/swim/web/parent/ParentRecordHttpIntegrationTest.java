package com.ssams.swim.web.parent;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.swim.domain.IntervalRecord;
import com.ssams.swim.domain.IntervalStroke;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.repository.IntervalRecordRepository;
import com.ssams.swim.repository.SwimRecordRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@Import({TestcontainersConfiguration.class, ParentRecordHttpIntegrationTest.FixedClockConfiguration.class})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ssams.schedule.official-holiday.service-key=")
class ParentRecordHttpIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 3);

    @Value("${local.server.port}") int port;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;
    @Autowired SwimRecordRepository mainRecords;
    @Autowired IntervalRecordRepository intervalRecords;
    @Autowired JdbcTemplate jdbc;

    private HttpClient client;
    private AppUser admin;
    private AppUser parent;
    private AppUser otherParent;
    private Child activeChild;
    private Child inactiveChild;
    private Child foreignChild;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM interval_record_submission");
        intervalRecords.deleteAllInBatch();
        mainRecords.deleteAllInBatch();
        children.deleteAllInBatch();
        users.deleteAllInBatch();
        admin = users.saveAndFlush(AppUser.createAdmin("parent-record-http-admin", "{noop}test-password", "숨길 입력자"));
        parent = saveParent("parent-record-http-parent", "본인 학부모");
        otherParent = saveParent("parent-record-http-other", "다른 학부모");
        activeChild = children.saveAndFlush(Child.create(parent, "김수영"));
        inactiveChild = children.saveAndFlush(Child.create(parent, "이수영", ChildStatus.INACTIVE, SwimLevel.BLUE));
        foreignChild = children.saveAndFlush(Child.create(otherParent, "타인 전용 학생"));
        mainRecords.saveAllAndFlush(List.of(
                main(activeChild, TODAY.minusMonths(4), SwimStroke.FREESTYLE, 50, 79_120),
                main(activeChild, TODAY, SwimStroke.FREESTYLE, 50, 90_230),
                main(activeChild, TODAY, SwimStroke.BUTTERFLY, 100, 82_340),
                main(inactiveChild, TODAY, SwimStroke.BACKSTROKE, 25, 70_450),
                main(foreignChild, TODAY, SwimStroke.FREESTYLE, 50, 20_560)));
        intervalRecords.saveAllAndFlush(List.of(interval(activeChild, TODAY), interval(activeChild, TODAY)));
        client = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @AfterEach
    void closeClient() { client.close(); }

    @Test
    void realParentMenuOpensDefaultRecordsWithAllTimePbAndNoManagementInformation() throws Exception {
        // given: 3개월 밖 PB와 최근 기록·다른 조합·타인 기록이 있는 실제 학부모 로그인
        login();
        HttpResponse<String> home = get("/parent/children/" + activeChild.getId());

        // when: 홈의 현재 자녀 기록 메뉴로 기본 기록 화면을 조회
        HttpResponse<String> response = get(path(activeChild));

        // then: 자유형 50m의 과거 PB와 최근 기록을 표시하되 타인·입력자·관리용 필드는 노출하지 않음
        assertThat(home.body()).contains("href=\"" + path(activeChild) + "\"");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("1:19.12", "1:30.23", "2026-06-03", "메인 기록", "인터벌 기록")
                .doesNotContain("0:20.56", "1:22.34", "타인 전용 학생", "숨길 입력자", "다른 학부모",
                        "createdBy", "expectedVersion", "submissionToken", "/records/main/", "/records/interval/");
        assertSensitiveHeaders(response);
    }

    @Test
    void realParentSeesIdenticalAndOldIntervalRowsWithoutMixingMainPrecision() throws Exception {
        // given: 같은 날 동일한 인터벌 두 건과 3개월보다 오래된 한 건이 있는 자녀
        intervalRecords.saveAndFlush(interval(activeChild, TODAY.minusMonths(5)));
        login();

        // when: 다른 메인 필터 값을 유지한 인터벌 탭으로 전환
        HttpResponse<String> response = get(path(activeChild)
                + "?tab=interval&stroke=BUTTERFLY&distanceM=100&page=0");

        // then: 메인 필터로 인터벌을 누락시키지 않고 동일 조건 세 건을 초 단위로 각각 표시
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(Pattern.compile(">\\s*1:20\\s*<").matcher(response.body()).results()).hasSize(3);
        assertThat(response.body()).contains(TODAY.minusMonths(5).toString(), "페이스", "횟수")
                .doesNotContain("1:20.00", "1:19.12", "1:30.23", "expectedVersion", "createdBy");
        assertSensitiveHeaders(response);
    }

    @Test
    void languageChangeKeepsTabFiltersAndPageWhileChildSwitchResetsOnlyPage() throws Exception {
        // given: 인터벌 두 번째 페이지를 볼 수 있는 데이터와 실제 학부모 세션
        for (int index = 0; index < 28; index++) {
            intervalRecords.save(interval(activeChild, TODAY.minusDays(index + 1L)));
        }
        intervalRecords.flush();
        login();
        String currentPath = path(activeChild) + "?tab=interval&stroke=BACKSTROKE&distanceM=25&page=1";
        HttpResponse<String> korean = get(currentPath);

        // when: 현재 조회 URL을 유지하며 영어로 바꾸고 다른 본인 자녀 선택 링크를 확인
        HttpResponse<String> changed = post("/language", "language=en&returnTo=" + encode(currentPath)
                + "&_csrf=" + encode(input(korean.body(), "_csrf")));
        HttpResponse<String> english = get(changed.headers().firstValue("Location").orElseThrow());

        // then: 언어 변경은 페이지까지 보존하고 자녀 변경 링크만 첫 페이지로 초기화
        assertThat(changed.statusCode()).isEqualTo(303);
        assertThat(changed.headers().firstValue("Location")).contains(currentPath);
        assertThat(english.statusCode()).isEqualTo(200);
        assertThat(english.body()).contains("<html lang=\"en\"", "Pace", "Repetitions",
                "href=\"" + html(path(inactiveChild) + "?tab=interval&stroke=BACKSTROKE&distanceM=25&page=0") + "\"");
        assertSensitiveHeaders(english);
    }

    @Test
    void actualSessionReadsInactiveOwnedChildButNotForeignOrMissingChild() throws Exception {
        // given: 비활성 본인 자녀와 타인 자녀가 있는 실제 학부모 세션
        login();

        // when: 본인 비활성 자녀 조회 후 parentId 변조로 타인·미존재 자녀를 요청
        HttpResponse<String> own = get(path(inactiveChild) + "?tab=main&stroke=BACKSTROKE&distanceM=25&page=0");
        HttpResponse<String> foreign = get(path(foreignChild) + "?parentId=" + otherParent.getId());
        HttpResponse<String> missing = get("/parent/children/9223372036854775807/records");

        // then: 자기 자녀의 기록은 조회되고 나머지는 정보 없이 같은 404·보안 헤더로 거부
        assertThat(own.statusCode()).isEqualTo(200);
        assertThat(own.body()).contains("1:10.45");
        for (HttpResponse<String> denied : List.of(foreign, missing)) {
            assertThat(denied.statusCode()).isEqualTo(404);
            assertThat(denied.body()).contains("페이지를 찾을 수 없습니다")
                    .doesNotContain("타인 전용 학생", "0:20.56", "숨길 입력자", "다른 학부모");
            assertSensitiveHeaders(denied);
        }
    }

    @Test
    void existingPersonalBestDoesNotLeakIntoOutOfRangePageRedirect() throws Exception {
        // given: 전체 기간 PB와 최근 그래프는 있지만 이력이 한 페이지뿐인 실제 학부모 세션
        login();

        // when: 선택 자녀의 존재하지 않는 메인 이력 페이지를 조회
        HttpResponse<String> response = get(path(activeChild)
                + "?tab=main&stroke=FREESTYLE&distanceM=50&page=10");

        // then: 기록 값이나 모델 정보를 URL에 붙이지 않고 동일 조건의 첫 페이지로만 복귀
        assertThat(response.statusCode()).isBetween(300, 399);
        assertThat(response.headers().firstValue("Location"))
                .hasValue(uri(path(activeChild)
                        + "?tab=main&stroke=FREESTYLE&distanceM=50&page=0").toString());
        assertSensitiveHeaders(response);
    }

    @Test
    void parentCannotWriteThroughReadPageOrStaffEndpointsEvenWithValidCsrf() throws Exception {
        // given: 기록 화면에서 발급된 유효한 CSRF와 실제 학부모 세션
        login();
        String token = input(get(path(activeChild)).body(), "_csrf");
        long mainCount = mainRecords.count();
        long intervalCount = intervalRecords.count();

        // when: 읽기 전용 URL과 관리자·강사용 두 종류의 저장 URL에 직접 POST
        HttpResponse<String> parentPost = post(path(activeChild), "_csrf=" + encode(token));
        HttpResponse<String> mainPost = post("/records/main", "_csrf=" + encode(token));
        HttpResponse<String> intervalPost = post("/records/interval", "_csrf=" + encode(token));

        // then: 읽기 화면에 쓰기 핸들러가 없고 관리 역할도 거부되어 모든 저장 데이터가 유지
        assertThat(parentPost.statusCode()).isEqualTo(405);
        assertThat(mainPost.statusCode()).isEqualTo(403);
        assertThat(intervalPost.statusCode()).isEqualTo(403);
        assertThat(mainRecords.count()).isEqualTo(mainCount);
        assertThat(intervalRecords.count()).isEqualTo(intervalCount);
    }

    @Test
    void anonymousRequestDoesNotExposeAnyChildRecords() throws Exception {
        // given: 로그인하지 않은 실제 HTTP 클라이언트

        // when: 존재하는 학생의 기록 주소로 직접 접근
        HttpResponse<String> response = get(path(activeChild));

        // then: 학생·기록 내용을 전달하지 않고 로그인 화면으로 이동
        assertThat(response.statusCode()).isBetween(300, 399);
        assertThat(response.headers().firstValue("Location").orElse("")).endsWith("/login");
        assertThat(response.body()).doesNotContain("김수영", "1:19.12", "1:30.23");
    }

    private AppUser saveParent(String loginId, String name) {
        AppUser account = AppUser.createInvitedParent(name, null, null);
        account.completeInvitation(loginId, "{noop}test-password");
        return users.saveAndFlush(account);
    }

    private SwimRecord main(Child child, LocalDate date, SwimStroke stroke, int distance, int milliseconds) {
        return SwimRecord.create(child.getId(), date, stroke, distance, milliseconds, admin.getId());
    }

    private IntervalRecord interval(Child child, LocalDate date) {
        return IntervalRecord.create(child.getId(), date, IntervalStroke.FREESTYLE_KICK, 50, 80_000, 5, admin.getId());
    }

    private void login() throws Exception {
        String token = input(get("/login").body(), "_csrf");
        HttpResponse<String> response = post("/login", "loginId=" + parent.getLoginId()
                + "&password=test-password&_csrf=" + encode(token));
        assertThat(response.statusCode()).isBetween(300, 399);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(20)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(30))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) { return URI.create("http://localhost:" + port + path); }
    private String path(Child child) { return "/parent/children/" + child.getId() + "/records"; }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static String html(String value) { return value.replace("&", "&amp;"); }

    private static String input(String html, String name) {
        var matcher = Pattern.compile("<input[^>]*name=\"" + Pattern.quote(name)
                + "\"[^>]*value=\"([^\"]*)\"").matcher(html);
        if (!matcher.find()) throw new AssertionError("Expected form field missing: " + name);
        return matcher.group(1).replace("&amp;", "&");
    }

    private static void assertSensitiveHeaders(HttpResponse<String> response) {
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(response.headers().firstValue("Referrer-Policy")).contains("no-referrer");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(response.headers().firstValue("X-Robots-Tag").orElse("")).contains("noindex");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean @Primary
        Clock parentRecordHttpClock() {
            return Clock.fixed(Instant.parse("2026-09-03T01:00:00Z"), ZoneOffset.UTC);
        }
    }
}
