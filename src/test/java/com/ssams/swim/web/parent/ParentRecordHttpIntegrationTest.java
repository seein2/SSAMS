package com.ssams.swim.web.parent;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.swim.application.IntervalRecordService;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.repository.IntervalRecordRepository;
import com.ssams.swim.repository.SwimRecordRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import java.time.ZoneId;
import java.util.List;
import java.util.ArrayList;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@Import({TestcontainersConfiguration.class, ParentRecordHttpIntegrationTest.FixedClockConfiguration.class})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"ssams.schedule.official-holiday.service-key=", "ssams.parent-record.interval-visible=true"})
class ParentRecordHttpIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 3);

    @Value("${local.server.port}") int port;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;
    @Autowired SwimRecordRepository mainRecords;
    @Autowired IntervalRecordRepository intervalRecords;
    @Autowired IntervalRecordService intervalManagement;
    @Autowired JdbcTemplate jdbc;

    private HttpClient client;
    private CookieManager cookies;
    private AppUser admin;
    private AppUser coach;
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
        coach = users.saveAndFlush(AppUser.createCoach("parent-record-http-coach", "{noop}test-password", "숨길 강사"));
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
        saveInterval(TODAY, activeChild, foreignChild);
        saveInterval(TODAY, activeChild, foreignChild);
        cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        client = HttpClient.newBuilder()
                .cookieHandler(cookies)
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
    void realParentSeesOwnRoundsGroupedByDateWithOnlyFirstSessionExpanded() throws Exception {
        // given: 타인의 자녀와 함께한 타이머 세션 두 건과 과거 개별 세션 한 건이 있는 자녀
        saveInterval(TODAY.minusMonths(5), activeChild);
        login();

        // when: 다른 메인 필터 값을 유지한 인터벌 탭으로 전환
        HttpResponse<String> response = get(path(activeChild)
                + "?tab=interval&stroke=BUTTERFLY&distanceM=100&page=0");

        // then: 같은 날 훈련은 날짜 하나로 묶고 첫 세션만 펼치며 타인 정보·실제 시각을 노출하지 않음
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(Pattern.compile(">\\s*1:20\\s*<").matcher(response.body()).results()).hasSize(3);
        assertThat(Pattern.compile("datetime=\"" + TODAY + "\"").matcher(response.body()).results()).hasSize(1);
        assertThat(Pattern.compile("datetime=\"" + TODAY.minusMonths(5) + "\"").matcher(response.body()).results()).hasSize(1);
        List<String> disclosures = Pattern.compile("<details\\b[^>]*>").matcher(response.body()).results()
                .map(result -> result.group()).toList();
        assertThat(disclosures).hasSize(3);
        assertThat(disclosures.getFirst()).contains("open");
        assertThat(disclosures.subList(1, disclosures.size())).allSatisfy(tag -> assertThat(tag).doesNotContain("open"));
        assertThat(response.body()).contains(TODAY.minusMonths(5).toString(), "목표 인터벌", "반복 횟수",
                        "00:45.2", "미완주", "미출발", "평균")
                .doesNotContain("1:20.00", "1:19.12", "1:30.23", "expectedVersion", "createdBy",
                        "타인 전용 학생", "00:20.1", "숨길 입력자", "숨길 강사", "1788361200000",
                        "최근 훈련부터 자녀의 회차별 측정 결과를 확인할 수 있습니다.");
        assertSensitiveHeaders(response);
    }

    @Test
    void datePaginationKeepsEachTrainingDayTogetherAfterChangingLanguageInSettings() throws Exception {
        // given: 7개 날짜의 인터벌과 두 페이지 경계 날짜마다 여러 세션이 있는 실제 학부모 세션
        for (int index = 1; index <= 6; index++) {
            saveInterval(TODAY.minusDays(index), activeChild);
        }
        saveInterval(TODAY.minusDays(4), activeChild);
        saveInterval(TODAY.minusDays(4), activeChild);
        saveInterval(TODAY.minusDays(5), activeChild);
        login();
        String firstPath = path(activeChild) + "?tab=interval&stroke=BACKSTROKE&distanceM=25&page=0";
        String currentPath = path(activeChild) + "?tab=interval&stroke=BACKSTROKE&distanceM=25&page=1";
        String settingsPath = "/settings?childId=" + activeChild.getId();

        // when: 첫·둘째 페이지를 조회하고 내 정보에서 영어로 바꾼 뒤 같은 기록 주소를 다시 엶
        HttpResponse<String> firstPage = get(firstPath);
        HttpResponse<String> korean = get(currentPath);
        String settings = get(settingsPath).body();
        HttpResponse<String> changed = post("/language", "language=en&returnTo=" + encode(input(settings, "returnTo"))
                + "&_csrf=" + encode(input(settings, "_csrf")));
        HttpResponse<String> english = get(currentPath);

        // then: 하루의 세션을 분리하지 않고 5일·2일로 나누며 언어 전환과 자녀 선택의 페이지 규칙을 유지
        assertThat(firstPage.statusCode()).isEqualTo(200);
        assertThat(korean.statusCode()).isEqualTo(200);
        for (int day = 0; day < 5; day++) {
            assertThat(Pattern.compile("datetime=\"" + TODAY.minusDays(day) + "\"")
                    .matcher(firstPage.body()).results()).hasSize(1);
            assertThat(korean.body()).doesNotContain("datetime=\"" + TODAY.minusDays(day) + "\"");
        }
        assertThat(firstPage.body()).doesNotContain(TODAY.minusDays(5).toString(), TODAY.minusDays(6).toString());
        assertThat(Pattern.compile("<details\\b[^>]*>").matcher(firstPage.body()).results()).hasSize(8);
        assertThat(Pattern.compile("<details\\b[^>]*>").matcher(korean.body()).results()).hasSize(3);
        assertThat(firstPage.body()).contains("href=\"" + html(currentPath) + "\"");
        assertThat(korean.body()).contains("href=\"" + html(firstPath) + "\"");
        assertThat(changed.statusCode()).isEqualTo(303);
        assertThat(changed.headers().firstValue("Location")).contains(settingsPath);
        assertThat(english.statusCode()).isEqualTo(200);
        assertThat(english.body()).contains("<html lang=\"en\"", "Target interval", "Repetitions",
                TODAY.minusDays(5).toString(), TODAY.minusDays(6).toString(),
                "href=\"" + html(path(inactiveChild) + "?tab=interval&stroke=BACKSTROKE&distanceM=25&page=0") + "\"");
        assertThat(Pattern.compile("<details\\b[^>]*>").matcher(english.body()).results()).hasSize(3);
        assertSensitiveHeaders(firstPage);
        assertSensitiveHeaders(korean);
        assertSensitiveHeaders(english);
    }

    @ParameterizedTest
    @ValueSource(strings = {"main", "interval"})
    void actualSessionReadsInactiveOwnedChildButNotForeignOrMissingChild(String tab) throws Exception {
        // given: 과거 메인·인터벌 기록이 있는 비활성 본인 자녀와 타인 자녀, 실제 학부모 세션
        saveInterval(TODAY.minusDays(1), inactiveChild);
        login();

        // when: 본인 비활성 자녀 조회 후 parentId 변조로 타인·미존재 자녀를 요청
        HttpResponse<String> own = get(path(inactiveChild) + "?tab=" + tab + "&stroke=BACKSTROKE&distanceM=25&page=0");
        HttpResponse<String> foreign = get(path(foreignChild) + "?tab=" + tab + "&parentId=" + otherParent.getId());
        HttpResponse<String> missing = get("/parent/children/9223372036854775807/records?tab=" + tab);

        // then: 자기 자녀의 기록은 조회되고 나머지는 정보 없이 같은 404·보안 헤더로 거부
        assertThat(own.statusCode()).isEqualTo(200);
        assertThat(own.body()).contains(tab.equals("main") ? "1:10.45" : "00:45.2");
        for (HttpResponse<String> denied : List.of(foreign, missing)) {
            assertThat(denied.statusCode()).isEqualTo(404);
            assertThat(denied.body()).contains("페이지를 찾을 수 없습니다")
                    .doesNotContain("타인 전용 학생", "0:20.56", "00:20.1", "숨길 입력자", "다른 학부모");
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
        // given: 내 정보에서 발급된 유효한 CSRF와 실제 학부모 세션
        login();
        String token = input(get("/settings").body(), "_csrf");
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

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void eitherStaffRoleCorrectsTheOtherRolesBatchAndParentSeesCurrentMainRecords(boolean adminCreates)
            throws Exception {
        // given: 실제 ADMIN 또는 COACH 세션에서 두 학생의 배영 100m 기록을 일괄 저장한 상태
        AppUser creator = adminCreates ? admin : coach;
        AppUser editor = adminCreates ? coach : admin;
        LocalDate measuredOn = TODAY.minusDays(1);
        login(creator);
        String form = mainRegister(measuredOn);
        HttpResponse<String> created = post("/records/main", batchBody(form, measuredOn,
                activeChild, "0:50.12", foreignChild, "1:00.23"));
        assertThat(created.statusCode()).isEqualTo(302);
        String storedForm = mainRegister(measuredOn);
        String recordId = input(storedForm, rowPrefix(storedForm, activeChild) + "recordId");
        login();
        HttpResponse<String> before = get(mainPath(activeChild));
        assertThat(mainSection(before, "parent-record-pb-heading")).contains("0:50.12");

        // when: 반대 역할이 실제 수정 폼으로 날짜·시간을 정정한 뒤 기존 학부모가 다시 조회
        login(editor);
        String editPath = "/records/main/" + recordId + "/edit";
        HttpResponse<String> editForm = get(editPath);
        assertThat(editForm.statusCode()).isEqualTo(200);
        HttpResponse<String> corrected = post(editPath, identityBody(editForm.body())
                + "&measuredOn=" + TODAY + "&stroke=BACKSTROKE&distanceM=100&time=0%3A35.67");
        login();
        HttpResponse<String> after = get(mainPath(activeChild));

        // then: 최초 입력자를 유지하며 학부모 PB·그래프·이력 모두 정정값만 표시하고 다른 학생 기록은 보존
        assertThat(corrected.statusCode()).isEqualTo(302);
        assertThat(mainSection(after, "parent-record-pb-heading"))
                .contains("0:35.67").doesNotContain("0:50.12", "1:00.23");
        assertThat(mainSection(after, "parent-record-graph-heading"))
                .containsPattern("<time datetime=\"" + TODAY + "\">[^<]+</time>\\s*<span>0:35\\.67</span>")
                .doesNotContain("0:50.12", "1:00.23");
        assertThat(mainSection(after, "parent-record-main-history-heading"))
                .contains(TODAY.toString(), "0:35.67").doesNotContain(measuredOn.toString(), "0:50.12", "1:00.23");
        assertThat(mainRecords.findById(Long.parseLong(recordId)).orElseThrow().getCreatedBy())
                .isEqualTo(creator.getId());
        assertSensitiveHeaders(after);
        login(otherParent);
        HttpResponse<String> unaffected = get(mainPath(foreignChild));
        assertThat(mainSection(unaffected, "parent-record-main-history-heading"))
                .contains(measuredOn.toString(), "1:00.23").doesNotContain("0:35.67", "0:50.12");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void adminDeletesEitherStaffRolesBestAndParentSeesTheNextBest(boolean adminCreates)
            throws Exception {
        // given: 관리자 또는 강사가 두 날짜에 두 학생을 일괄 등록하고 학부모가 빠른 기록을 PB로 확인
        AppUser creator = adminCreates ? admin : coach;
        LocalDate bestDate = TODAY.minusDays(1);
        LocalDate remainingDate = TODAY.minusDays(2);
        login(creator);
        assertThat(post("/records/main", batchBody(mainRegister(bestDate), bestDate,
                activeChild, "0:35.11", foreignChild, "0:41.22")).statusCode()).isEqualTo(302);
        assertThat(post("/records/main", batchBody(mainRegister(remainingDate), remainingDate,
                activeChild, "0:45.33", foreignChild, "0:51.44")).statusCode()).isEqualTo(302);
        String storedForm = mainRegister(bestDate);
        String recordId = input(storedForm, rowPrefix(storedForm, activeChild) + "recordId");
        login();
        assertThat(mainSection(get(mainPath(activeChild)), "parent-record-pb-heading")).contains("0:35.11");

        // when: 관리자가 작성자와 관계없이 삭제 확인 화면에서 PB 기록을 삭제한 뒤 학부모가 재조회
        login(admin);
        String deletePath = "/records/main/" + recordId + "/delete";
        HttpResponse<String> confirmation = get(deletePath);
        assertThat(confirmation.statusCode()).isEqualTo(200);
        assertThat(mainRecords.existsById(Long.parseLong(recordId))).isTrue();
        HttpResponse<String> deleted = post(deletePath, identityBody(confirmation.body()));
        login();
        HttpResponse<String> after = get(mainPath(activeChild));

        // then: 확인 GET은 삭제하지 않고 POST만 해당 행을 제거하며 다음 PB·그래프·이력과 다른 학생은 정확히 유지
        assertThat(deleted.statusCode()).isEqualTo(302);
        assertThat(mainRecords.existsById(Long.parseLong(recordId))).isFalse();
        assertThat(mainSection(after, "parent-record-pb-heading"))
                .contains("0:45.33").doesNotContain("0:35.11");
        assertThat(mainSection(after, "parent-record-graph-heading"))
                .containsPattern("<time datetime=\"" + remainingDate + "\">[^<]+</time>\\s*<span>0:45\\.33</span>")
                .doesNotContain("0:35.11");
        assertThat(mainSection(after, "parent-record-main-history-heading"))
                .contains(remainingDate.toString(), "0:45.33").doesNotContain(bestDate.toString(), "0:35.11");
        assertSensitiveHeaders(after);
        login(otherParent);
        HttpResponse<String> unaffected = get(mainPath(foreignChild));
        assertThat(mainSection(unaffected, "parent-record-main-history-heading"))
                .contains("0:41.22", "0:51.44").doesNotContain("0:35.11", "0:45.33");
    }

    @Test
    void rejectedCoachDeletionKeepsParentsPersonalBestAndHistory() throws Exception {
        // given: 학부모가 확인한 자녀의 PB·차순위 기록과 유효한 수정 폼을 조회한 강사
        SwimRecord best = mainRecords.saveAndFlush(main(activeChild, TODAY.minusDays(1),
                SwimStroke.BACKSTROKE, 100, 35_110));
        mainRecords.saveAndFlush(main(activeChild, TODAY.minusDays(2), SwimStroke.BACKSTROKE, 100, 45_330));
        login();
        List<String> before = mainSections(get(mainPath(activeChild)));
        assertThat(before.getFirst()).contains("0:35.11");
        long storedCount = mainRecords.count();
        login(coach);
        HttpResponse<String> editForm = get("/records/main/" + best.getId() + "/edit");
        assertThat(editForm.statusCode()).isEqualTo(200);

        // when: 강사가 유효한 CSRF·학생·버전으로 삭제를 직접 요청한 뒤 학부모가 재조회
        HttpResponse<String> rejected = post("/records/main/" + best.getId() + "/delete",
                identityBody(editForm.body()));
        login();
        HttpResponse<String> after = get(mainPath(activeChild));

        // then: 403으로 삭제를 거부하고 저장된 PB 기록과 학부모의 PB·그래프·이력을 그대로 보존
        assertThat(rejected.statusCode()).isEqualTo(403);
        assertThat(mainRecords.count()).isEqualTo(storedCount);
        assertThat(mainRecords.existsById(best.getId())).isTrue();
        assertThat(mainSections(after)).isEqualTo(before);
        assertSensitiveHeaders(after);
    }

    @Test
    void replayedMainBatchDoesNotDuplicateRecordsOrChangeParentSummaries() throws Exception {
        // given: ADMIN의 두 학생 일괄 입력이 저장되고 두 학부모가 각각 자기 자녀 결과를 조회
        LocalDate measuredOn = TODAY.minusDays(1);
        login(admin);
        String body = batchBody(mainRegister(measuredOn), measuredOn,
                activeChild, "0:40.12", foreignChild, "0:45.23");
        assertThat(post("/records/main", body).statusCode()).isEqualTo(302);
        login();
        List<String> before = mainSections(get(mainPath(activeChild)));
        login(otherParent);
        List<String> otherBefore = mainSections(get(mainPath(foreignChild)));
        long storedCount = mainRecords.count();

        // when: ADMIN이 새 세션의 CSRF만 갱신하고 기존 신규 행 식별자를 가진 같은 배치를 재전송
        login(admin);
        String csrf = input(mainRegister(measuredOn), "_csrf");
        HttpResponse<String> replay = post("/records/main", body.replaceFirst("_csrf=[^&]*", "_csrf=" + encode(csrf)));
        login();
        HttpResponse<String> after = get(mainPath(activeChild));
        login(otherParent);
        HttpResponse<String> otherAfter = get(mainPath(foreignChild));

        // then: 업무 키 충돌을 409로 알리고 중복·부분 갱신 없이 두 학부모의 PB·그래프·이력이 그대로 유지
        assertThat(replay.statusCode()).isEqualTo(409);
        assertThat(mainRecords.count()).isEqualTo(storedCount);
        assertThat(mainSections(after)).isEqualTo(before);
        assertThat(mainSections(otherAfter)).isEqualTo(otherBefore);
        assertSensitiveHeaders(replay);
        assertSensitiveHeaders(after);
    }

    @Test
    void invalidStudentInMainBatchLeavesEveryParentsSummaryUnchanged() throws Exception {
        // given: 기존 메인 기록 한 건과 새 기록을 받을 활성 학생 및 신규 입력이 금지된 비활성 학생
        LocalDate measuredOn = TODAY.minusDays(1);
        mainRecords.saveAndFlush(main(activeChild, measuredOn, SwimStroke.BACKSTROKE, 100, 50_120));
        login();
        List<String> before = mainSections(get(mainPath(activeChild)));
        login(otherParent);
        List<String> otherBefore = mainSections(get(mainPath(foreignChild)));
        long storedCount = mainRecords.count();
        login(coach);
        String body = batchBody(mainRegister(measuredOn), measuredOn,
                activeChild, "0:30.12", foreignChild, "0:35.23")
                + entryBody(2, inactiveChild.getId(), "", "", "0:40.34");

        // when: COACH가 정상 수정·신규 행 뒤에 비활성 학생 신규 행을 섞어 실제 일괄 저장을 요청
        HttpResponse<String> rejected = post("/records/main", body);
        login();
        HttpResponse<String> after = get(mainPath(activeChild));
        login(otherParent);
        HttpResponse<String> otherAfter = get(mainPath(foreignChild));

        // then: 비활성 학생 오류로 전체를 거부하고 앞선 정상 행도 저장하지 않아 부모 조회값과 빈 상태가 유지
        assertThat(rejected.statusCode()).isEqualTo(400);
        assertThat(rejected.body()).contains("비활성 학생에게 새 기록을 추가할 수 없습니다.",
                "0:30.12", "0:35.23", "0:40.34");
        assertThat(mainRecords.count()).isEqualTo(storedCount);
        assertThat(mainSections(after)).isEqualTo(before);
        assertThat(mainSections(otherAfter)).isEqualTo(otherBefore);
        assertSensitiveHeaders(rejected);
        assertSensitiveHeaders(after);
    }

    private AppUser saveParent(String loginId, String name) {
        AppUser account = AppUser.createInvitedParent(name, null, null);
        account.completeInvitation(loginId, "{noop}test-password");
        return users.saveAndFlush(account);
    }

    private SwimRecord main(Child child, LocalDate date, SwimStroke stroke, int distance, int milliseconds) {
        return SwimRecord.create(child.getId(), date, stroke, distance, milliseconds, admin.getId());
    }

    private void saveInterval(LocalDate date, Child... students) {
        long start = date.atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli();
        List<IntervalRecordService.StudentCommand> entries = new ArrayList<>();
        for (int index = 0; index < students.length; index++) {
            long elapsed = index == 0 ? 45_250 : 20_110;
            entries.add(new IntervalRecordService.StudentCommand(students[index].getId().toString(), List.of(
                    new IntervalRecordService.RoundCommand("complete", start, start + elapsed),
                    new IntervalRecordService.RoundCommand("dnf", start + 80_000, null),
                    new IntervalRecordService.RoundCommand("dns", null, null))));
        }
        intervalManagement.save(admin.getId(), new IntervalRecordService.SaveCommand(UUID.randomUUID().toString(),
                start + 180_000, new IntervalRecordService.Config(50, "자유형 발차기", 80_000, 3), entries));
    }

    private void login() throws Exception {
        login(parent);
    }

    private void login(AppUser account) throws Exception {
        cookies.getCookieStore().removeAll();
        String token = input(get("/login").body(), "_csrf");
        HttpResponse<String> response = post("/login", "loginId=" + account.getLoginId()
                + "&password=test-password&_csrf=" + encode(token));
        assertThat(response.statusCode()).isBetween(300, 399);
        assertThat(response.headers().firstValue("Location").orElseThrow()).doesNotContain("/login?error");
    }

    private String mainRegister(LocalDate measuredOn) throws Exception {
        HttpResponse<String> response = get("/records/main?measuredOn=" + measuredOn
                + "&stroke=BACKSTROKE&distanceM=100");
        assertThat(response.statusCode()).isEqualTo(200);
        return response.body();
    }

    private static String batchBody(String form, LocalDate measuredOn,
                                    Child first, String firstTime, Child second, String secondTime) {
        String firstPrefix = rowPrefix(form, first);
        String secondPrefix = rowPrefix(form, second);
        return "_csrf=" + encode(input(form, "_csrf")) + "&measuredOn=" + measuredOn
                + "&stroke=BACKSTROKE&distanceM=100"
                + entryBody(0, first.getId(), input(form, firstPrefix + "recordId"),
                        input(form, firstPrefix + "expectedVersion"), firstTime)
                + entryBody(1, second.getId(), input(form, secondPrefix + "recordId"),
                        input(form, secondPrefix + "expectedVersion"), secondTime);
    }

    private static String entryBody(int index, long childId, String recordId, String version, String time) {
        String prefix = "entries[" + index + "].";
        return "&" + encode(prefix + "childId") + "=" + childId
                + "&" + encode(prefix + "recordId") + "=" + encode(recordId)
                + "&" + encode(prefix + "expectedVersion") + "=" + encode(version)
                + "&" + encode(prefix + "time") + "=" + encode(time);
    }

    private static String rowPrefix(String form, Child child) {
        var matcher = Pattern.compile("<input[^>]*name=\"(entries\\[[0-9]+]\\.)childId\"[^>]*value=\""
                + child.getId() + "\"").matcher(form);
        if (!matcher.find()) throw new AssertionError("Expected student form row missing");
        return matcher.group(1);
    }

    private static String identityBody(String form) {
        return "_csrf=" + encode(input(form, "_csrf")) + "&childId=" + input(form, "childId")
                + "&expectedVersion=" + input(form, "expectedVersion");
    }

    private String mainPath(Child child) {
        return path(child) + "?tab=main&stroke=BACKSTROKE&distanceM=100&page=0";
    }

    private static List<String> mainSections(HttpResponse<String> response) {
        return List.of(mainSection(response, "parent-record-pb-heading"),
                mainSection(response, "parent-record-graph-heading"),
                mainSection(response, "parent-record-main-history-heading"));
    }

    private static String mainSection(HttpResponse<String> response, String heading) {
        assertThat(response.statusCode()).isEqualTo(200);
        var matcher = Pattern.compile("<section[^>]*aria-labelledby=\"" + Pattern.quote(heading)
                + "\"[^>]*>.*?</section>", Pattern.DOTALL).matcher(response.body());
        if (!matcher.find()) throw new AssertionError("Expected parent record section missing: " + heading);
        return matcher.group();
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
