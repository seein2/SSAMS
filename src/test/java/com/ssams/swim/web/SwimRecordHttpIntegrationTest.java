package com.ssams.swim.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.swim.application.SwimRecordService;
import com.ssams.swim.repository.SwimRecordRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ssams.schedule.official-holiday.service-key=")
class SwimRecordHttpIntegrationTest {

    @Value("${local.server.port}")
    private int port;

    @Autowired
    AppUserRepository users;
    @Autowired
    ChildRepository children;
    @Autowired
    SwimRecordRepository records;
    @Autowired
    SwimRecordService recordService;

    private HttpClient client;
    private AppUser parent;

    @BeforeEach
    void setUp() {
        records.deleteAllInBatch();
        children.deleteAllInBatch();
        users.deleteAllInBatch();
        users.saveAndFlush(AppUser.createAdmin("http-record-admin", "{noop}test-password", "테스트 관리자"));
        parent = users.saveAndFlush(AppUser.createInvitedParent("테스트 학부모", null, null));
        client = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @AfterEach
    void closeClient() {
        client.close();
    }

    @Test
    void realTomcatAcceptsThreeHundredStudentRowsWithoutDroppingParameters() throws Exception {
        // given: 실제 Tomcat 서버에 로그인한 관리자와 같은 종목을 측정한 300명의 학생
        List<Child> students = new ArrayList<>();
        for (int index = 0; index < 300; index++) {
            students.add(Child.create(parent, "테스트 학생 " + index));
        }
        students = children.saveAllAndFlush(students);
        String body = batchBody(loginAndReadCsrf(), students);

        // when: 공통 조건과 학생당 네 필드를 실제 HTTP 폼으로 일괄 전송
        HttpResponse<String> response = post("/records/main", body);

        // then: 기본 파라미터 한도나 256행 바인딩 제한에 잘리지 않고 전체 300행을 저장
        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(records.count()).isEqualTo(300);
        assertThat(records.findAll()).allSatisfy(record -> assertThat(record.getElapsedMs()).isEqualTo(80_120));
    }

    @Test
    void excessHttpParametersRejectTheWholeBatchBeforeAnyRecordIsSaved() throws Exception {
        // given: 정상 기록 행을 본문 앞에 두고 50,000개 제한을 넘긴 인증된 폼 요청
        Child student = children.saveAndFlush(Child.create(parent, "초과 요청 테스트 학생"));
        StringBuilder body = new StringBuilder(batchBody(loginAndReadCsrf(), List.of(student)));
        for (int index = 0; index < 50_000; index++) {
            body.append("&extra").append(index).append("=x");
        }

        // when: 실제 Tomcat 파라미터 파서가 처리하도록 한도 초과 요청을 전송
        HttpResponse<String> response = post("/records/main", body.toString());

        // then: 앞부분의 정상 행도 저장하지 않고 요청 전체를 400으로 거부
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(records.count()).isZero();
    }

    private String loginAndReadCsrf() throws Exception {
        String loginToken = csrf(get("/login").body());
        HttpResponse<String> login = post("/login", "loginId=http-record-admin&password=test-password&_csrf="
                + encode(loginToken));
        assertThat(login.statusCode()).isBetween(300, 399);
        HttpResponse<String> register = get("/records/main");
        assertThat(register.statusCode()).isEqualTo(200);
        return csrf(register.body());
    }

    private String batchBody(String token, List<Child> students) {
        StringBuilder body = new StringBuilder("_csrf=").append(encode(token))
                .append("&measuredOn=").append(recordService.today())
                .append("&stroke=FREESTYLE&distanceM=50");
        for (int index = 0; index < students.size(); index++) {
            String prefix = "entries[" + index + "].";
            body.append('&').append(encode(prefix + "childId")).append('=').append(students.get(index).getId())
                    .append('&').append(encode(prefix + "recordId")).append('=')
                    .append('&').append(encode(prefix + "expectedVersion")).append('=')
                    .append('&').append(encode(prefix + "time")).append("=1%3A20.12");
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

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private static String csrf(String html) {
        var matcher = Pattern.compile("<input[^>]*name=\"_csrf\"[^>]*value=\"([^\"]+)\"").matcher(html);
        if (!matcher.find()) {
            throw new AssertionError("CSRF field missing");
        }
        return matcher.group(1);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
