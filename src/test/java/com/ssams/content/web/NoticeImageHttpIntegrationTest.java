package com.ssams.content.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.content.repository.NoticeRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ssams.schedule.official-holiday.service-key=")
@DisplayName("실제 Tomcat 공지 사진 업로드 통합 테스트")
class NoticeImageHttpIntegrationTest {

    private static final String BOUNDARY = "ssams-notice-photo-boundary";

    @TempDir
    static Path directory;

    @DynamicPropertySource
    static void imageDirectory(DynamicPropertyRegistry registry) {
        registry.add("ssams.notice.images.directory", () -> directory.toString());
    }

    @Value("${local.server.port}") int port;
    @Autowired AppUserRepository users;
    @Autowired NoticeRepository notices;
    @Autowired JdbcTemplate jdbc;

    private HttpClient client;
    private String loginId;

    @BeforeEach
    void setUp() throws Exception {
        jdbc.update("DELETE FROM notice");
        jdbc.update("DELETE FROM notice_image_deletion");
        try (var files = Files.list(directory)) {
            for (Path file : files.toList()) Files.delete(file);
        }
        loginId = "notice-http-" + UUID.randomUUID();
        users.saveAndFlush(AppUser.createAdmin(loginId, "{noop}password", "사진 HTTP 관리자"));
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
    @DisplayName("실제 브라우저 폼의 query CSRF로 multipart 공지와 사진을 저장한다")
    void realTomcatAcceptsPhotoWithFormQueryCsrf() throws Exception {
        // given: 실제 HTTP 로그인 세션과 작성 폼이 제공한 query CSRF, 정상 PNG 사진
        String action = loginAndReadAction();
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 10, BufferedImage.TYPE_INT_RGB), "png", output);

        // when: 실제 Tomcat multipart 파서가 처리하도록 공지와 사진을 전송
        HttpResponse<String> response = multipart(action, output.toByteArray());

        // then: 공지 상세로 PRG하고 이미지 한 장을 실제로 저장
        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location").orElseThrow()).contains("/admin/notices/");
        assertThat(notices.count()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notice_image", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("실제 5MiB 초과 multipart는 CSRF 검사 이후 안전한 413 화면으로 거부한다")
    void oversizedPhotoRendersSafeUncachedErrorAfterCsrfCheck() throws Exception {
        // given: 실제 HTTP 로그인 세션과 유효한 query CSRF, 파일 한도를 1바이트 넘긴 사진
        String action = loginAndReadAction();
        byte[] oversized = new byte[5 * 1024 * 1024 + 1];

        // when: 실제 Tomcat에 파일 크기 한도를 넘는 multipart를 제출
        HttpResponse<String> response = multipart(action, oversized);

        // then: 413과 no-store 오류 안내를 반환하고 파일명·예외 원문·공지 저장 결과는 남지 않음
        assertThat(response.statusCode()).isEqualTo(413);
        assertThat(response.headers().firstValue("Cache-Control").orElseThrow()).contains("no-store");
        assertThat(response.body()).contains("사진을 첨부하지 못했습니다", "입력 내용은 저장되지 않았습니다")
                .doesNotContain("private-student-name", "IllegalStateException", "FileSizeLimitExceededException");
        assertThat(notices.count()).isZero();
        try (var files = Files.list(directory)) { assertThat(files).isEmpty(); }
    }

    @Test
    @DisplayName("없는·중복·잘못된 query CSRF는 초과 용량 본문 파싱 전에 403으로 거부한다")
    void invalidQueryTokensRejectOversizedMultipartBeforeBodyParsing() throws Exception {
        // given: 실제 로그인 세션과 없는·중복·잘못된 CSRF query, 파일 한도를 넘겨 파싱하면 실패하는 본문
        String action = loginAndReadAction();
        String query = action.substring(action.indexOf('?') + 1);
        List<String> paths = List.of("/admin/notices", action + "&" + query,
                "/admin/notices?_csrf=not-a-csrf-token");
        byte[] oversized = new byte[5 * 1024 * 1024 + 1];

        // when: 각 잘못된 token 요청을 실제 Tomcat에 초과 용량 multipart로 제출
        for (String path : paths) {
            HttpResponse<String> response = multipart(path, oversized);

            // then: 파일 크기 오류인 413 대신 CSRF 거부 403을 반환하며 공지는 저장하지 않음
            assertThat(response.statusCode()).isEqualTo(403);
        }
        assertThat(notices.count()).isZero();
    }

    private String loginAndReadAction() throws Exception {
        String token = csrf(get("/login").body());
        HttpResponse<String> login = client.send(HttpRequest.newBuilder(uri("/login"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString("loginId=" + encode(loginId)
                                + "&password=password&_csrf=" + encode(token))).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(login.statusCode()).isEqualTo(302);
        HttpResponse<String> form = get("/admin/notices/new");
        assertThat(form.statusCode()).isEqualTo(200);
        var action = Pattern.compile("<form[^>]*id=\"noticeForm\"[^>]*action=\"([^\"]+)\"").matcher(form.body());
        assertThat(action.find()).isTrue();
        return action.group(1).replace("&amp;", "&");
    }

    private HttpResponse<String> multipart(String action, byte[] photo) throws Exception {
        var body = new ByteArrayOutputStream();
        body.write(("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"title\"\r\n\r\n사진 HTTP 공지\r\n"
                + "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"audience\"\r\n\r\nALL\r\n"
                + "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"images\"; filename=\"private-student-name.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(photo);
        body.write(("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return sendMultipart(action, body.toByteArray());
    }

    private HttpResponse<String> sendMultipart(String path, byte[] body) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(30))
                        .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                        .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(20)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) { return URI.create("http://localhost:" + port + path); }

    private static String csrf(String html) {
        var matcher = Pattern.compile("<input[^>]*name=\"_csrf\"[^>]*value=\"([^\"]+)\"").matcher(html);
        if (!matcher.find()) throw new AssertionError("CSRF field missing");
        return matcher.group(1);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
