package com.ssams.swim.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.swim.application.IntervalRecordService;
import com.ssams.swim.repository.IntervalRecordRepository;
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
import java.time.ZoneOffset;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@Import({TestcontainersConfiguration.class, IntervalRecordHttpIntegrationTest.FixedClockConfiguration.class})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ssams.schedule.official-holiday.service-key=")
class IntervalRecordHttpIntegrationTest {

    @Value("${local.server.port}") int port;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;
    @Autowired IntervalRecordRepository records;
    @Autowired IntervalRecordService service;
    @Autowired JdbcTemplate jdbc;

    private HttpClient client;
    private AppUser admin;
    private AppUser parent;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM interval_record");
        jdbc.update("DELETE FROM interval_record_submission");
        children.deleteAllInBatch();
        users.deleteAllInBatch();
        admin = users.saveAndFlush(AppUser.createAdmin("interval-http-admin", "{noop}test-password", "관리자"));
        parent = AppUser.createInvitedParent("학부모", null, null);
        parent.completeInvitation("interval-http-parent", "{noop}test-password");
        parent = users.saveAndFlush(parent);
        client = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @AfterEach
    void closeClient() {
        client.close();
    }

    @Test
    void realFormReplaySavesOnceButNewFormAllowsIdenticalTraining() throws Exception {
        // given: 실제 로그인 세션과 공통 50m 자유형 발차기·1:20·5회 대상 두 학생
        Child first = children.saveAndFlush(Child.create(parent, "홍길동"));
        Child second = children.saveAndFlush(Child.create(parent, "김수영"));
        login("interval-http-admin");
        HttpResponse<String> form = get("/records/interval");
        assertThat(form.statusCode()).isEqualTo(200);
        String firstToken = input(form.body(), "submissionToken");
        String body = batchBody(form.body(), "1:20", first.getId(), second.getId());

        // when: 같은 HTML 폼 요청을 재전송하고 새로 연 폼으로 같은 훈련을 다시 등록
        HttpResponse<String> firstSave = post("/records/interval", body + "&createdBy=" + parent.getId());
        HttpResponse<String> replay = post("/records/interval", body);
        assertThat(records.count()).isEqualTo(2);
        HttpResponse<String> nextForm = get("/records/interval");
        HttpResponse<String> newSave = post("/records/interval",
                batchBody(nextForm.body(), "1:20", first.getId(), second.getId()));
        HttpResponse<String> history = get("/records/interval/history");

        // then: 재전송만 제거하며 새 훈련은 복수 보존하고 시간·입력자·캐시 경계도 정확
        assertThat(firstSave.statusCode()).isBetween(300, 399);
        assertThat(replay.statusCode()).isBetween(300, 399);
        assertThat(newSave.statusCode()).isBetween(300, 399);
        assertThat(input(nextForm.body(), "submissionToken")).isNotEqualTo(firstToken);
        assertThat(records.count()).isEqualTo(4);
        assertThat(records.findAll()).allSatisfy(record -> {
            assertThat(record.getTargetIntervalMs()).isEqualTo(80_000);
            assertThat(record.getCreatedBy()).isEqualTo(admin.getId());
        });
        assertThat(history.statusCode()).isEqualTo(200);
        assertThat(history.body()).contains("1:20").doesNotContain("1:20.00");
        assertThat(form.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(history.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
    }

    @Test
    void invalidCommonInputKeepsTokenValuesAndSelectionForCorrection() throws Exception {
        // given: 학생 선택과 공통 조건을 입력한 실제 관리자 폼
        Child student = children.saveAndFlush(Child.create(parent, "오류 후 유지할 학생"));
        login("interval-http-admin");
        String form = get("/records/interval").body();
        String token = input(form, "submissionToken");

        // when: 허용하지 않는 소수 주기를 입력한 뒤 오류 화면에서 주기만 수정해 재제출
        HttpResponse<String> failed = post("/records/interval", batchBody(form, "1:20.00", student.getId()));
        assertThat(failed.statusCode()).isEqualTo(400);
        assertThat(records.count()).isZero();
        HttpResponse<String> corrected = post("/records/interval",
                batchBody(failed.body(), "1:20", student.getId()));

        // then: 입력과 토큰이 보존되고 실패 요청은 토큰을 소비하지 않아 정상 정정 가능
        assertThat(input(failed.body(), "submissionToken")).isEqualTo(token);
        assertThat(input(failed.body(), "targetInterval")).isEqualTo("1:20.00");
        assertThat(failed.body()).contains("오류 후 유지할 학생", "checked=")
                .doesNotContain("Failed to convert", "java.lang.");
        assertThat(corrected.statusCode()).isBetween(300, 399);
        assertThat(records.count()).isEqualTo(1);
        assertThat(failed.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
    }

    @Test
    void actualParentSessionCannotViewOrWriteIntervalManagement() throws Exception {
        // given: 실제 로그인에 성공한 활성 학부모 세션과 자녀
        Child student = children.saveAndFlush(Child.create(parent, "보호할 학생"));
        login("interval-http-parent");
        String parentPage = get("/parent/children/" + student.getId()).body();

        // when: 관리 이력과 유효한 CSRF가 포함된 인터벌 신규 등록을 직접 요청
        HttpResponse<String> history = get("/records/interval/history");
        HttpResponse<String> save = post("/records/interval", "_csrf=" + encode(input(parentPage, "_csrf"))
                + "&submissionToken=aaaaaaaa-aaaa-4aaa-aaaa-aaaaaaaaaaaa&performedOn=" + service.today()
                + "&stroke=FREESTYLE_KICK&distanceM=50&targetInterval=1%3A20&plannedRepetitions=5&childIds="
                + student.getId());

        // then: 실제 세션 역할을 확인해 조회와 쓰기를 모두 차단하며 기록 없음
        assertThat(history.statusCode()).isEqualTo(403);
        assertThat(save.statusCode()).isEqualTo(403);
        assertThat(records.count()).isZero();
    }

    @Test
    void administratorPostWithoutCsrfCannotConsumeSubmission() throws Exception {
        // given: 실제 로그인 관리자와 신규 등록 폼
        Child student = children.saveAndFlush(Child.create(parent, "CSRF 보호"));
        login("interval-http-admin");
        String form = get("/records/interval").body();
        String body = batchBody(form, "1:20", student.getId()).replaceFirst("_csrf=[^&]*&", "");

        // when: CSRF 필드만 제거한 나머지 유효 요청을 전송
        HttpResponse<String> response = post("/records/interval", body);

        // then: 서비스에 도달하지 않아 기록 및 제출 표식을 만들지 않음
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(records.count()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM interval_record_submission", Long.class)).isZero();
    }

    private void login(String loginId) throws Exception {
        String csrf = input(get("/login").body(), "_csrf");
        HttpResponse<String> response = post("/login", "loginId=" + loginId
                + "&password=test-password&_csrf=" + encode(csrf));
        assertThat(response.statusCode()).isBetween(300, 399);
    }

    private String batchBody(String form, String interval, Long... studentIds) {
        StringBuilder body = new StringBuilder("_csrf=").append(encode(input(form, "_csrf")))
                .append("&submissionToken=").append(encode(input(form, "submissionToken")))
                .append("&performedOn=").append(service.today())
                .append("&stroke=FREESTYLE_KICK&distanceM=50&targetInterval=").append(encode(interval))
                .append("&plannedRepetitions=5");
        for (long id : studentIds) {
            body.append("&childIds=").append(id);
        }
        return body.toString();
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

    private static String input(String html, String name) {
        var matcher = Pattern.compile("<input[^>]*name=\"" + Pattern.quote(name)
                + "\"[^>]*value=\"([^\"]*)\"").matcher(html);
        if (!matcher.find()) {
            throw new IllegalStateException("expected form field is missing: " + name);
        }
        return matcher.group(1);
    }

    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean @Primary
        Clock intervalHttpClock() {
            return Clock.fixed(Instant.parse("2026-09-03T01:00:00Z"), ZoneOffset.UTC);
        }
    }
}
