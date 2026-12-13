package com.ssams.swim.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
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
        client = newClient();
    }

    @AfterEach
    void closeClient() {
        client.close();
    }

    @Test
    void realTimerJsonReplaySavesOneSessionWithMeasuredRounds() throws Exception {
        // given: 실제 관리자 세션과 회차 기록을 남길 두 학생
        Child first = children.saveAndFlush(Child.create(parent, "홍길동"));
        Child second = children.saveAndFlush(Child.create(parent, "김수영"));
        login("interval-http-admin");
        String timerPage = get("/records/interval/session").body();
        String payload = payload(first.getId(), second.getId());

        // when: 같은 완료 세션 JSON을 두 번 저장
        HttpResponse<String> firstSave = postResult(timerPage, payload);
        HttpResponse<String> replay = postResult(timerPage, payload);

        // then: 학생별 두 행만 저장되며 같은 결과 주소를 반환하고 실제 기록을 다시 조회 가능
        assertThat(firstSave.statusCode()).isEqualTo(200);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(firstSave.body());
        assertThat(records.count()).isEqualTo(2);
        HttpResponse<String> detail = get(resultUrl(firstSave.body()));
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(detail.body()).contains("홍길동", "김수영", "00:45.6", "미출발", "미완주");
        assertThat(detail.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
    }

    @Test
    void anotherCoachCanFindAndOpenAdministratorResults() throws Exception {
        // given: 관리자가 저장한 두 학생의 세션과 별도 강사 계정
        Child first = children.saveAndFlush(Child.create(parent, "홍길동"));
        Child second = children.saveAndFlush(Child.create(parent, "김수영"));
        users.saveAndFlush(AppUser.createCoach("interval-http-coach", "{noop}test-password", "다른 강사"));
        login("interval-http-admin");
        String saved = postResult(get("/records/interval/session").body(), payload(first.getId(), second.getId())).body();
        client.close();
        client = newClient();
        login("interval-http-coach");

        // when: 다른 강사가 학생 이름으로 검색한 뒤 관리자가 저장한 결과를 조회
        HttpResponse<String> history = get("/records/interval?performedOn=2026-09-03&childName=" + encode("김수영"));
        HttpResponse<String> detail = get(resultUrl(saved));

        // then: 작성 계정과 관계없이 전체 세션과 학생별 회차 기록을 공유
        assertThat(history.statusCode()).isEqualTo(200);
        assertThat(history.body()).contains(resultUrl(saved), "2명").doesNotContain("저장한 결과");
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(detail.body()).contains("홍길동", "김수영", "00:45.6", "미출발", "미완주");
    }

    private static String payload(long... childIds) {
        long completedAt = Instant.parse("2026-09-03T01:00:00Z").toEpochMilli();
        String students = java.util.Arrays.stream(childIds).mapToObj(id -> "{\"id\":\"" + id
                + "\",\"records\":[{\"status\":\"complete\",\"start\":" + (completedAt - 45_678)
                + ",\"finish\":" + completedAt + "},{\"status\":\"dns\",\"start\":null,\"finish\":null},"
                + "{\"status\":\"dnf\",\"start\":" + completedAt + ",\"finish\":null}]}")
                .collect(java.util.stream.Collectors.joining(","));
        return "{\"clientSessionId\":\"aaaaaaaa-aaaa-4aaa-aaaa-aaaaaaaaaaaa\",\"completedAt\":" + completedAt
                + ",\"config\":{\"distance\":50,\"stroke\":\"자유형\",\"interval\":90000,\"repetitions\":3},"
                + "\"students\":[" + students + "]}";
    }

    private HttpResponse<String> postResult(String timerPage, String payload) throws Exception {
        var token = Pattern.compile("<meta name=\"_csrf\" content=\"([^\"]+)\"").matcher(timerPage);
        assertThat(token.find()).as("타이머가 사용하는 CSRF 메타 태그").isTrue();
        return client.send(HttpRequest.newBuilder(uri("/records/interval")).timeout(Duration.ofSeconds(30))
                        .header("Content-Type", "application/json")
                        .header("X-CSRF-TOKEN", token.group(1))
                        .POST(HttpRequest.BodyPublishers.ofString(payload)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String resultUrl(String json) {
        var matcher = Pattern.compile("\"url\":\"([^\"]+)\"").matcher(json);
        if (!matcher.find()) throw new IllegalStateException("Saved result URL is missing");
        return matcher.group(1);
    }

    private static HttpClient newClient() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    private void login(String loginId) throws Exception {
        String csrf = input(get("/login").body(), "_csrf");
        HttpResponse<String> response = post("/login", "loginId=" + loginId
                + "&password=test-password&_csrf=" + encode(csrf));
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
