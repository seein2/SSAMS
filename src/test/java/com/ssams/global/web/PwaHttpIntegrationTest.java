package com.ssams.global.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserRole;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.json.JsonParserFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ssams.schedule.official-holiday.service-key=")
class PwaHttpIntegrationTest {

    @Value("${local.server.port}") int port;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;

    private final List<AppUser> createdUsers = new ArrayList<>();
    private final List<Child> createdChildren = new ArrayList<>();
    private CookieManager cookies;
    private HttpClient client;

    @BeforeEach
    void setUp() {
        cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        client = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @AfterEach
    void cleanUp() {
        client.close();
        children.deleteAll(createdChildren);
        users.deleteAll(createdUsers);
    }

    @Test
    void anonymousManifestProvidesInstallIdentityAndIconsAsRevalidatedManifestJson() throws Exception {
        // given: 로그인 세션이 없는 설치 전 HTTP 클라이언트

        // when: 설치에 사용할 Manifest를 실제 서버에서 조회
        HttpResponse<String> response = get("/manifest.webmanifest");

        // then: 인증 없이 올바른 MIME·재검증 정책과 앱 이름·실행 범위 및 용도별 아이콘 정보를 받음
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(MediaType.parseMediaType(response.headers().firstValue("Content-Type").orElseThrow()))
                .isEqualTo(MediaType.parseMediaType("application/manifest+json"));
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-cache");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        Map<String, Object> manifest = JsonParserFactory.getJsonParser().parseMap(response.body());
        assertThat(manifest).containsAllEntriesOf(Map.of(
                "id", "/", "name", "Grow Up", "short_name", "Grow Up", "start_url", "/",
                "scope", "/", "display", "standalone", "theme_color", "#2563eb",
                "background_color", "#f5f7fb"));
        assertThat(manifest.get("icons")).isInstanceOf(List.class);
        List<?> icons = (List<?>) manifest.get("icons");
        assertThat(icons).hasSize(3);
        assertThat(icons).anySatisfy(candidate -> {
            Map<?, ?> icon = (Map<?, ?>) candidate;
            assertThat(icon.get("src")).isEqualTo("/images/app-icon-192.png");
            assertThat(icon.get("sizes")).isEqualTo("192x192");
            assertThat(icon.get("type")).isEqualTo("image/png");
            assertThat(icon.get("purpose")).isEqualTo("any");
        });
        assertThat(icons).anySatisfy(candidate -> {
            Map<?, ?> icon = (Map<?, ?>) candidate;
            assertThat(icon.get("src")).isEqualTo("/images/app-icon-512.png");
            assertThat(icon.get("sizes")).isEqualTo("512x512");
            assertThat(icon.get("type")).isEqualTo("image/png");
            assertThat(icon.get("purpose")).isEqualTo("any");
        });
        assertThat(icons).anySatisfy(candidate -> {
            Map<?, ?> icon = (Map<?, ?>) candidate;
            assertThat(icon.get("src")).isEqualTo("/images/app-icon-maskable-512.png");
            assertThat(icon.get("sizes")).isEqualTo("512x512");
            assertThat(icon.get("type")).isEqualTo("image/png");
            assertThat(icon.get("purpose")).isEqualTo("maskable");
        });
    }

    @Test
    void anonymousManifestHeadReturnsTheSameMetadataWithoutABody() throws Exception {
        // given: 인증 없이 Manifest 메타데이터만 확인하는 설치 클라이언트

        // when: 실제 서버에 Manifest HEAD 요청을 전송
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(uri("/manifest.webmanifest"))
                .method("HEAD", HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());

        // then: 로그인 리다이렉트 없이 GET과 같은 MIME·재검증 정책을 본문 없이 제공
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(MediaType.parseMediaType(response.headers().firstValue("Content-Type").orElseThrow()))
                .isEqualTo(MediaType.parseMediaType("application/manifest+json"));
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-cache");
        assertThat(response.body()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "/images/app-icon-192.png, 192, true",
            "/images/app-icon-512.png, 512, true",
            "/images/app-icon-maskable-512.png, 512, false",
            "/images/apple-touch-icon.png, 180, false"
    })
    void anonymousInstallIconProvidesTheDeclaredDimensionsAndPurposeAppropriateBackground(
            String path, int size, boolean transparentBackground) throws Exception {
        // given: 일반 아이콘은 투명 배경, maskable·Apple 아이콘은 흰 불투명 배경을 요구하는 설치 리소스

        // when: 로그인 없이 실제 아이콘 바이트를 내려받고 이미지로 디코딩
        HttpResponse<byte[]> response = client.send(HttpRequest.newBuilder(uri(path)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        var image = ImageIO.read(new ByteArrayInputStream(response.body()));

        // then: 로그인 HTML 대신 선언된 크기와 용도에 맞는 배경 및 로고가 있는 재검증 가능한 PNG를 제공
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(MediaType.parseMediaType(response.headers().firstValue("Content-Type").orElseThrow()))
                .isEqualTo(MediaType.IMAGE_PNG);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-cache");
        assertThat(image).isNotNull();
        assertThat(image.getWidth()).isEqualTo(size);
        assertThat(image.getHeight()).isEqualTo(size);
        int[] pixels = image.getRGB(0, 0, size, size, null, 0, size);
        int[] corners = {image.getRGB(0, 0), image.getRGB(size - 1, 0),
                image.getRGB(0, size - 1), image.getRGB(size - 1, size - 1)};
        assertThat(Arrays.stream(pixels).anyMatch(pixel -> (pixel >>> 24) > 0
                && (pixel & 0x00ffffff) != 0x00ffffff))
                .as("아이콘에는 투명하거나 흰 배경과 구별되는 로고가 있어야 함").isTrue();
        if (transparentBackground) {
            assertThat(image.getColorModel().hasAlpha()).isTrue();
            for (int corner : corners) {
                assertThat(corner >>> 24).isZero();
            }
        } else {
            assertThat(Arrays.stream(pixels).allMatch(pixel -> (pixel >>> 24) == 255))
                    .as("maskable·Apple 아이콘의 모든 픽셀은 불투명해야 함").isTrue();
            for (int corner : corners) {
                assertThat((corner >> 16) & 0xff).isGreaterThanOrEqualTo(250);
                assertThat((corner >> 8) & 0xff).isGreaterThanOrEqualTo(250);
                assertThat(corner & 0xff).isGreaterThanOrEqualTo(250);
            }
        }
    }

    @Test
    void uncachedLoginPagePreloadsTheLightHeaderLogoWithHighPriority() throws Exception {
        // given: 로그인 세션 없이 공통 헤더가 있는 화면을 여는 클라이언트

        // when: 실제 HTTP로 로그인 화면을 렌더링
        HttpResponse<String> response = get("/login");

        // then: HTML은 저장하지 않고 라이트 헤더와 사전 로드가 같은 버전의 로고를 우선 요청함
        assertThat(response.statusCode()).isEqualTo(200);
        assertNoStore(response);
        String logoUrl = headerLogoUrl(response.body(), "light");
        assertThat(logoUrl).matches("/images/gu-logo-[a-f0-9]{32}\\.png");
        String head = response.body().substring(response.body().indexOf("<head>"),
                response.body().indexOf("</head>"));
        var preloads = Pattern.compile("<link\\b(?=[^>]*\\brel=\"preload\")"
                        + "(?=[^>]*\\bas=\"image\")[^>]*\\bhref=\"([^\"]+)\"[^>]*>")
                .matcher(head).results().toList();
        assertThat(preloads).hasSize(1);
        assertThat(preloads.getFirst().group(1)).isEqualTo(logoUrl);
        assertThat(preloads.getFirst().group()).contains("fetchpriority=\"high\"");
    }

    @ParameterizedTest
    @CsvSource({"GET, light", "HEAD, light", "GET, dark", "HEAD, dark"})
    void anonymousVersionedLogoCanBeReusedWithoutRevalidation(String method, String theme) throws Exception {
        // given: 익명 로그인 화면의 라이트 또는 다크 로고에 포함된 콘텐츠 버전 주소
        String logoUrl = headerLogoUrl(get("/login").body(), theme);

        // when: 브라우저가 사용할 로고 주소에 실제 GET 또는 HEAD 요청을 전송
        HttpResponse<byte[]> response = client.send(HttpRequest.newBuilder(uri(logoUrl))
                .method(method, HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofByteArray());

        // then: 인증 없이 PNG 메타데이터와 장기 캐시 정책을 제공하고 HEAD는 본문을 보내지 않음
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(MediaType.parseMediaType(response.headers().firstValue("Content-Type").orElseThrow()))
                .isEqualTo(MediaType.IMAGE_PNG);
        assertThat(response.headers().firstValue("Cache-Control").orElseThrow())
                .contains("max-age=31536000", "public", "immutable")
                .doesNotContain("no-store", "no-cache");
        assertThat(response.headers().firstValue("Pragma")).isEmpty();
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        if ("HEAD".equals(method)) {
            assertThat(response.body()).isEmpty();
        } else {
            assertThat(ImageIO.read(new ByteArrayInputStream(response.body()))).isNotNull();
        }
    }

    @Test
    void unversionedLogoRequiresRevalidationSoReplacementRemainsVisible() throws Exception {
        // given: 예전 화면이나 직접 입력으로 콘텐츠 버전 없는 로고 주소를 사용하는 클라이언트

        // when: 고정 로고 주소를 실제 HTTP로 조회
        HttpResponse<byte[]> response = client.send(HttpRequest.newBuilder(uri("/images/gu-logo.png"))
                .GET().build(), HttpResponse.BodyHandlers.ofByteArray());

        // then: PNG를 제공하되 같은 URL의 파일 교체를 확인하도록 재사용 전 검증을 요구함
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(MediaType.parseMediaType(response.headers().firstValue("Content-Type").orElseThrow()))
                .isEqualTo(MediaType.IMAGE_PNG);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-cache");
    }

    @Test
    void incorrectLogoVersionReturnsAnUncachedNotFoundResponse() throws Exception {
        // given: 실제 이미지 콘텐츠와 일치하지 않는 버전이 포함된 로고 주소
        String incorrectUrl = "/images/gu-logo-00000000000000000000000000000000.png";

        // when: 잘못된 버전의 로고 주소를 실제 HTTP로 조회
        HttpResponse<String> response = get(incorrectUrl);

        // then: 다른 콘텐츠를 장기 저장시키지 않고 저장 금지 404를 반환함
        assertThat(response.statusCode()).isEqualTo(404);
        assertNoStore(response);
    }

    @Test
    void firstInstalledLaunchUsesTheManifestStartUrlAndOpensAnUncachedLoginPage() throws Exception {
        // given: 처음 설치하여 로그인 세션이 없고 Manifest에서 시작 주소를 읽은 클라이언트
        String startUrl = (String) JsonParserFactory.getJsonParser()
                .parseMap(get("/manifest.webmanifest").body()).get("start_url");

        // when: 앱 아이콘에 해당하는 시작 주소를 열고 안내된 로그인 화면을 조회
        HttpResponse<String> launch = get(startUrl);
        HttpResponse<String> loginPage = get(launch.headers().firstValue("Location").orElseThrow());

        // then: 로그인 화면에 설치 메타데이터가 유지되고 세션 관련 화면은 저장하지 않음
        assertRedirect(launch, "/login");
        assertThat(loginPage.statusCode()).isEqualTo(200);
        assertAppHead(loginPage.body());
        assertNoStore(launch);
        assertNoStore(loginPage);
    }

    @ParameterizedTest
    @CsvSource({"/invitations/complete, 200", "/not-found, 404"})
    void publicPageKeepsInstallMetadataAndSensitiveCachePolicy(String path, int expectedStatus) throws Exception {
        // given: 설치 후에도 익명 사용자가 열 수 있는 초대 또는 오류 화면

        // when: 해당 공개 화면을 실제 HTTP 요청으로 렌더링
        HttpResponse<String> response = get(path);

        // then: 화면 상태 코드를 유지하면서 공통 설치 메타데이터와 저장 금지 정책을 제공
        assertThat(response.statusCode()).isEqualTo(expectedStatus);
        assertAppHead(response.body());
        assertNoStore(response);
    }

    @ParameterizedTest
    @CsvSource({"ADMIN, /admin", "COACH, /coach", "PARENT, /parent"})
    void installedRelaunchReusesTheSessionAndKeepsEachRoleHomeUncached(UserRole role, String home) throws Exception {
        // given: 역할에 맞는 계정으로 로그인한 실제 HTTP 세션과 학부모의 경우 연결된 자녀
        AppUser user = createUser(role);
        login(user);

        // when: 설치 앱을 다시 실행하듯 루트 주소를 열고 역할별 홈까지 이동
        HttpResponse<String> launch = get("/");
        HttpResponse<String> page = get(home);
        if (role == UserRole.PARENT) {
            assertRedirect(page, "/parent/children/" + createdChildren.getFirst().getId());
            page = get(page.headers().firstValue("Location").orElseThrow());
        }

        // then: 로그인 화면을 반복하지 않고 역할별 홈에 설치 메타데이터와 저장 금지 정책을 유지
        assertRedirect(launch, home);
        assertThat(page.statusCode()).isEqualTo(200);
        assertAppHead(page.body());
        assertNoStore(launch);
        assertNoStore(page);
    }

    @Test
    void authenticatedAdminKeepsTheSessionAcrossConsecutiveMenuNavigation() throws Exception {
        // given: 응답 쿠키를 자동 저장하고 다음 요청에 전송하는 클라이언트로 로그인한 관리자
        login(createUser(UserRole.ADMIN));

        // when: 로그인 직후 홈을 열고 학생 관리와 기록 관리 메뉴를 차례로 조회
        HttpResponse<String> home = get("/admin");
        HttpResponse<String> students = get("/admin/children");
        HttpResponse<String> records = get("/records/main");

        // then: 각 응답의 갱신 쿠키를 반영해도 로그인이 유지되고 보호된 화면이 정상 표시됨
        for (HttpResponse<String> response : List.of(home, students, records)) {
            assertThat(response.statusCode())
                    .as("메뉴 %s에서 인증이 유지되어야 함", response.uri().getPath()).isEqualTo(200);
            assertNoStore(response);
        }
    }

    @Test
    void parentSessionCannotOpenAnAdminPageAfterPublicInstallResourcesWereAdded() throws Exception {
        // given: 공개 설치 리소스를 조회한 뒤 로그인한 실제 학부모 세션
        get("/manifest.webmanifest");
        login(createUser(UserRole.PARENT));

        // when: 설치 앱에서 관리자 주소로 직접 이동
        HttpResponse<String> response = get("/admin");

        // then: 설치 범위가 전체 사이트여도 관리자 권한을 열지 않고 저장 금지 오류 화면을 제공
        assertThat(response.statusCode()).isEqualTo(403);
        assertAppHead(response.body());
        assertNoStore(response);
    }

    @Test
    void loggedOutInstalledAppCannotReuseItsInvalidatedSessionCookie() throws Exception {
        // given: 로그인하여 내 정보를 조회한 관리자 세션과 로그아웃 전 세션 쿠키
        login(createUser(UserRole.ADMIN));
        String csrf = csrf(get("/settings").body());
        String oldSessionId = cookies.getCookieStore().getCookies().stream()
                .filter(cookie -> cookie.getName().equals("JSESSIONID"))
                .findFirst().orElseThrow().getValue();

        // when: 실제 폼 토큰으로 로그아웃하고 서버에서 무효화된 쿠키로 앱 시작 주소에 재접근
        HttpResponse<String> logout = post("/logout", "_csrf=" + encode(csrf));
        cookies.getCookieStore().removeAll();
        HttpResponse<String> relaunch = client.send(HttpRequest.newBuilder(uri("/"))
                .header("Cookie", "JSESSIONID=" + oldSessionId).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> protectedPage = client.send(HttpRequest.newBuilder(uri("/admin"))
                .header("Cookie", "JSESSIONID=" + oldSessionId).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        // then: 만료와 동일하게 유효한 서버 세션이 없으면 시작 주소와 보호된 화면 모두 로그인으로 이동
        assertThat(logout.statusCode()).isEqualTo(302);
        assertThat(logout.headers().firstValue("Location").orElseThrow()).endsWith("/login?logout");
        assertRedirect(relaunch, "/login");
        assertRedirect(protectedPage, "/login");
        assertNoStore(relaunch);
        assertNoStore(protectedPage);
    }

    private AppUser createUser(UserRole role) {
        String loginId = "pwa-" + UUID.randomUUID();
        AppUser user = switch (role) {
            case ADMIN -> AppUser.createAdmin(loginId, "{noop}password", "설치 관리자");
            case COACH -> AppUser.createCoach(loginId, "{noop}password", "설치 강사");
            case PARENT -> {
                AppUser parent = AppUser.createInvitedParent("설치 학부모", null, null);
                parent.completeInvitation(loginId, "{noop}password");
                yield parent;
            }
        };
        createdUsers.add(users.saveAndFlush(user));
        if (role == UserRole.PARENT) {
            createdChildren.add(children.saveAndFlush(Child.create(user, "설치 학생")));
        }
        return user;
    }

    private void login(AppUser user) throws Exception {
        String token = csrf(get("/login").body());
        HttpResponse<String> response = post("/login", "loginId=" + encode(user.getLoginId())
                + "&password=password&_csrf=" + encode(token));
        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location").orElseThrow()).doesNotContain("/login");
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port).resolve(path);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String csrf(String html) {
        var matcher = Pattern.compile("<input[^>]*name=\"_csrf\"[^>]*value=\"([^\"]*)\"").matcher(html);
        if (!matcher.find()) throw new AssertionError("Expected CSRF field missing");
        return matcher.group(1);
    }

    private static String headerLogoUrl(String html, String theme) {
        var urls = Pattern.compile("<img\\b(?=[^>]*\\bclass=\"([^\"]*)\")"
                        + "[^>]*\\bsrc=\"([^\"]+)\"[^>]*>")
                .matcher(html).results()
                .filter(image -> {
                    var classes = Arrays.asList(image.group(1).split("\\s+"));
                    return classes.contains("site-logo-image") && classes.contains("site-logo-" + theme);
                })
                .map(image -> image.group(2))
                .toList();
        assertThat(urls).as("%s 테마의 헤더 로고", theme).hasSize(1);
        return urls.getFirst();
    }

    private static void assertAppHead(String html) {
        String head = html.substring(html.indexOf("<head>"), html.indexOf("</head>"));
        assertThat(head).contains("rel=\"manifest\" href=\"/manifest.webmanifest\"",
                "rel=\"apple-touch-icon\"", "href=\"/images/apple-touch-icon.png\"",
                "name=\"theme-color\" content=\"#2563eb\"");
        assertThat(Pattern.compile("rel=\"manifest\"").matcher(head).results()).hasSize(1);
    }

    private static void assertRedirect(HttpResponse<String> response, String path) {
        assertThat(response.statusCode()).isBetween(300, 399);
        assertThat(URI.create(response.headers().firstValue("Location").orElseThrow()).getPath())
                .isEqualTo(path);
    }

    private static void assertNoStore(HttpResponse<String> response) {
        assertThat(response.headers().firstValue("Cache-Control").orElseThrow()).contains("no-store");
    }
}
