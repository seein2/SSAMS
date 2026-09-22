package com.ssams.content.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.content.application.AdminNoticeService;
import com.ssams.content.application.NoticeCommand;
import com.ssams.content.application.NoticeImageCommand;
import com.ssams.content.domain.Notice;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class NoticeImageWebIntegrationTest {

    @TempDir
    static Path directory;

    @DynamicPropertySource
    static void imageDirectory(DynamicPropertyRegistry registry) {
        registry.add("ssams.notice.images.directory", () -> directory.toString());
    }

    @Autowired MockMvc mvc;
    @Autowired AdminNoticeService noticeService;
    @Autowired AppUserRepository userRepository;
    @Autowired ChildRepository childRepository;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void clearNotices() throws Exception {
        jdbc.update("DELETE FROM notice");
        jdbc.update("DELETE FROM notice_image_deletion");
        try (var files = Files.list(directory)) {
            for (Path file : files.toList()) Files.delete(file);
        }
    }

    @Test
    void adminMultipartUsesActualImageBytesAndDoesNotExposePrivateNames() throws Exception {
        // given: MIME·파일명은 텍스트처럼 위장했지만 실제 바이트는 정상 PNG인 관리자 업로드
        AppUser admin = admin();
        String originalName = "학생-실명-GPS.txt";
        MockMultipartFile upload = new MockMultipartFile("images", originalName, "text/plain", png());

        // when: CSRF를 포함해 공지를 게시하고 상세·수정·목록·이미지를 조회
        MvcResult created = mvc.perform(multipart("/admin/notices").file(upload)
                        .with(user(SsamsPrincipal.from(admin))).with(csrf().asHeader())
                        .param("title", "사진 공지").param("audience", "ALL"))
                .andExpect(status().is3xxRedirection()).andReturn();
        long noticeId = Long.parseLong(created.getResponse().getRedirectedUrl().replace("/admin/notices/", ""));
        String path = imagePath(noticeId);
        String detail = mvc.perform(get("/admin/notices/" + noticeId).with(user(SsamsPrincipal.from(admin))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String edit = mvc.perform(get("/admin/notices/" + noticeId + "/edit").with(user(SsamsPrincipal.from(admin))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String list = mvc.perform(get("/admin/notices").with(user(SsamsPrincipal.from(admin))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 상세·수정 화면에 이미지를 표시하고 목록·화면·URL에 원본명·저장 키를 노출하지 않음
        mvc.perform(get(path).with(user(SsamsPrincipal.from(admin))))
                .andExpect(status().isOk()).andExpect(content().contentType("image/png"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, no-store, max-age=0"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
        String key = storageKey(noticeId);
        assertThat(detail).contains(path).doesNotContain(originalName, key);
        assertThat(edit).containsPattern("<img[^>]*src=\"" + path + "\"")
                .contains("alt=\"사진 1\"").doesNotContain(originalName, key);
        assertThat(list).contains("사진 1장").doesNotContain("/notice-images/", originalName, key);
        assertThat(noticeService.findAll(0).getContent().getFirst().imageCount()).isEqualTo(1);
    }

    @Test
    void invalidEditRendersThumbnailsInSubmittedOrderWithoutRemovedImages() throws Exception {
        // given: 기존 사진 세 장에서 둘째를 제거하고 셋째·새 사진·첫째 순서로 바꾼 수정 요청
        AppUser admin = admin();
        long noticeId = createWithImages(admin, 3);
        var notice = noticeService.find(noticeId);
        String firstId = notice.images().getFirst().id();
        String thirdId = notice.images().getLast().id();

        // when: 새 사진과 함께 필수 제목을 비운 채 제출해 수정 화면을 재표시
        String html = mvc.perform(multipart("/admin/notices/" + noticeId)
                        .file(new MockMultipartFile("images", "photo.png", "image/png", png()))
                        .with(user(SsamsPrincipal.from(admin))).with(csrf().asHeader())
                        .param("title", "").param("audience", "ALL")
                        .param("expectedVersion", Long.toString(notice.version()))
                        .param("imageOrderPresent", "true")
                        .param("imageOrder", "existing:" + thirdId, "new:0", "existing:" + firstId))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 남긴 기존 사진의 미리보기만 요청 순서로 표시하고 새 사진 재선택을 안내하며 저장하지 않음
        var previewPaths = Pattern.compile("<img[^>]*src=\"(/notice-images/[^\"]+)\"")
                .matcher(html).results().map(match -> match.group(1)).toList();
        assertThat(previewPaths).containsExactly(
                "/notice-images/" + noticeId + "/" + thirdId,
                "/notice-images/" + noticeId + "/" + firstId
        );
        assertThat(html).contains("alt=\"사진 1\"", "alt=\"사진 2\"", "새로 선택한 사진은 다시 선택해 주세요.");
        assertThat(noticeService.find(noticeId).images()).isEqualTo(notice.images());
    }

    @Test
    void childContextAndActiveAccountsAreRecheckedForEachImageRequest() throws Exception {
        // given: 같은 학부모의 형제 중 첫째에게만 공개한 사진과 다른 학부모·정지된 강사
        AppUser admin = admin();
        AppUser parent = parent();
        AppUser outsider = parent();
        AppUser coach = userRepository.saveAndFlush(AppUser.createCoach(unique(), "{noop}password", "코치"));
        jdbc.update("UPDATE app_user SET status = 'SUSPENDED' WHERE id = ?", coach.getId());
        Child target = childRepository.saveAndFlush(Child.create(parent, "대상 자녀"));
        Child sibling = childRepository.saveAndFlush(Child.create(parent, "미대상 형제"));
        long noticeId = noticeService.create(admin.getId(), new NoticeCommand("선택 사진", null,
                Notice.Audience.SELECTED_CHILDREN, List.of(target.getId()), false),
                new NoticeImageCommand(List.of(png()), null));
        String path = imagePath(noticeId);

        // when: 허용된 자녀 컨텍스트와 익명·정지된 강사·타인·형제·잘못된 공지 소속으로 사진을 요청
        mvc.perform(get(path).param("childId", target.getId().toString()).with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk());
        MvcResult anonymous = deny(get(path));
        MvcResult coachResult = deny(get(path).param("childId", target.getId().toString())
                .with(user(SsamsPrincipal.from(coach))));
        MvcResult outsiderResult = deny(get(path).param("childId", target.getId().toString())
                .with(user(SsamsPrincipal.from(outsider))));
        MvcResult siblingResult = deny(get(path).param("childId", sibling.getId().toString())
                .with(user(SsamsPrincipal.from(parent))));
        MvcResult missing = deny(get("/notice-images/999999/" + UUID.randomUUID())
                .with(user(SsamsPrincipal.from(admin))));

        // then: 거부 사유가 달라도 본문·캐시·보안 헤더는 같은 404이며 HEAD도 권한을 검증
        for (MvcResult result : List.of(coachResult, outsiderResult, siblingResult, missing)) {
            assertThat(result.getResponse().getContentAsByteArray()).isEqualTo(anonymous.getResponse().getContentAsByteArray());
            assertThat(result.getResponse().getHeaderNames()).containsAll(anonymous.getResponse().getHeaderNames());
        }
        deny(head(path));
        mvc.perform(head(path).param("childId", target.getId().toString()).with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk()).andExpect(content().bytes(new byte[0]));
        jdbc.update("UPDATE app_user SET status = 'SUSPENDED' WHERE id = ?", parent.getId());
        deny(get(path).param("childId", target.getId().toString()).with(user(SsamsPrincipal.from(parent))));
        jdbc.update("UPDATE app_user SET status = 'SUSPENDED' WHERE id = ?", admin.getId());
        deny(get(path).with(user(SsamsPrincipal.from(admin))));
    }

    @Test
    void activeCoachReadsEveryNoticeImageWithoutChildContext() throws Exception {
        // given: 전체 공개 사진 공지와 개별 학생에게만 공개한 사진 공지 및 활성 강사
        AppUser admin = admin();
        AppUser coach = userRepository.saveAndFlush(AppUser.createCoach(unique(), "{noop}password", "강사"));
        Child target = childRepository.saveAndFlush(Child.create(parent(), "개별 공지 학생"));
        long allNoticeId = createWithImages(admin, 1);
        long selectedNoticeId = noticeService.create(admin.getId(),
                new NoticeCommand("개별 사진 공지", "개별 본문", Notice.Audience.SELECTED_CHILDREN,
                        List.of(target.getId()), false), new NoticeImageCommand(List.of(png()), null));

        // when: 강사가 두 공지의 상세와 사진을 자녀 식별자 없이 요청
        // then: 공용 상세에 사진이 표시되고 GET·HEAD가 허용되며 저장 키·관리 동작은 노출되지 않음
        for (long noticeId : List.of(allNoticeId, selectedNoticeId)) {
            String path = imagePath(noticeId);
            String html = mvc.perform(get("/coach/notices/" + noticeId).with(user(SsamsPrincipal.from(coach))))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(html).contains("src=\"" + path + "\"")
                    .doesNotContain(storageKey(noticeId), "/admin/notices", "childId=");
            mvc.perform(get(path).with(user(SsamsPrincipal.from(coach))))
                    .andExpect(status().isOk()).andExpect(content().contentType("image/png"))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, no-store, max-age=0"));
            mvc.perform(head(path).with(user(SsamsPrincipal.from(coach))))
                    .andExpect(status().isOk()).andExpect(content().bytes(new byte[0]));
        }
    }

    @Test
    void changedAudienceAndPermanentDeletionImmediatelyRevokeImageUrls() throws Exception {
        // given: 두 자녀 모두 보던 ALL 사진 공지와 이미지 URL
        AppUser admin = admin();
        AppUser parent = parent();
        Child first = childRepository.saveAndFlush(Child.create(parent, "첫째"));
        Child second = childRepository.saveAndFlush(Child.create(parent, "둘째"));
        long noticeId = createWithImages(admin, 1);
        String path = imagePath(noticeId);

        // when: 첫째에게만 공개하도록 바꾸고 이후 공지를 영구 삭제
        noticeService.update(admin.getId(), noticeId, noticeService.find(noticeId).version(),
                new NoticeCommand("선택 전환", null, Notice.Audience.SELECTED_CHILDREN, List.of(first.getId()), false));
        deny(get(path).param("childId", second.getId().toString()).with(user(SsamsPrincipal.from(parent))));
        mvc.perform(get(path).param("childId", first.getId().toString()).with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk());
        noticeService.delete(admin.getId(), noticeId, noticeService.find(noticeId).version());

        // then: 예전 URL은 관리자·학부모 모두 404이고 사진 레코드와 파일은 제거됨
        deny(get(path).param("childId", first.getId().toString()).with(user(SsamsPrincipal.from(parent))));
        deny(get(path).with(user(SsamsPrincipal.from(admin))));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notice_image", Integer.class)).isZero();
        try (var files = Files.list(directory)) { assertThat(files).isEmpty(); }
    }

    @Test
    void parentDetailRendersOrderedImagesWithoutChildSelectorAndListsOnlyCounts() throws Exception {
        // given: 자녀가 둘인 학부모에게 공개된 사진 5장 공지
        AppUser admin = admin();
        AppUser parent = parent();
        Child first = childRepository.saveAndFlush(Child.create(parent, "첫째"));
        childRepository.saveAndFlush(Child.create(parent, "둘째"));
        long noticeId = createWithImages(admin, 5);

        // when: 학부모 공지 상세와 목록을 조회
        String detail = mvc.perform(get("/parent/children/" + first.getId() + "/notices/" + noticeId)
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String list = mvc.perform(get("/parent/children/" + first.getId() + "/notices")
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 상세의 사진은 저장 순서이며 첫 장 이외 lazy, 자녀 선택은 없고 목록은 개수만 표시
        assertThat(detail).doesNotContain("child-selector", "자녀 선택");
        assertThat(detail.split("loading=\"eager\"", -1)).hasSize(2);
        assertThat(detail.split("loading=\"lazy\"", -1)).hasSize(5);
        int previous = -1;
        for (var image : noticeService.find(noticeId).images()) {
            int current = detail.indexOf("/notice-images/" + noticeId + "/" + image.id());
            assertThat(current).isGreaterThan(previous);
            previous = current;
        }
        assertThat(list).contains("사진 5장").doesNotContain("/notice-images/");
    }

    @Test
    void invalidImageAmongMultipartFilesRejectsNoticeAndAllFiles() throws Exception {
        // given: 정상 사진 네 장과 JPEG라고 위장한 HTML 한 장이 포함된 관리자 요청
        AppUser admin = admin();
        var request = multipart("/admin/notices");
        for (int index = 0; index < 4; index++) request.file(new MockMultipartFile("images", "photo.png", "image/png", png()));
        request.file(new MockMultipartFile("images", "secret-name.jpg", "image/jpeg", "<script>alert(1)</script>".getBytes()));

        // when: 다섯 파일을 한 번에 공지와 함께 제출
        String html = mvc.perform(request.with(user(SsamsPrincipal.from(admin))).with(csrf().asHeader())
                        .param("title", "잘못된 사진").param("audience", "ALL"))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn().getResponse().getContentAsString();

        // then: 안전한 검증 오류를 보여주며 공지·이미지 행·파일이 하나도 남지 않음
        assertThat(html).doesNotContain("secret-name", "<script>alert(1)</script>");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notice", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notice_image", Integer.class)).isZero();
        try (var files = Files.list(directory)) { assertThat(files).isEmpty(); }
    }

    @Test
    void imageReorderAndRemovalRequireAdminAndCsrf() throws Exception {
        // given: 사진이 있는 공지와 순서 제거를 시도할 관리자·코치
        AppUser admin = admin();
        long noticeId = createWithImages(admin, 1);
        long version = noticeService.find(noticeId).version();

        // when: CSRF 없는 관리자와 CSRF가 있는 코치가 사진을 제거하려고 요청
        mvc.perform(post("/admin/notices/" + noticeId).with(user(SsamsPrincipal.from(admin)))
                        .param("title", "수정").param("audience", "ALL")
                        .param("expectedVersion", Long.toString(version)).param("imageOrderPresent", "true"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/notices/" + noticeId).with(user("coach").roles("COACH")).with(csrf())
                        .param("title", "수정").param("audience", "ALL")
                        .param("expectedVersion", Long.toString(version)).param("imageOrderPresent", "true"))
                .andExpect(status().isForbidden());

        // then: 권한과 CSRF 검사를 통과하지 않은 요청은 이미지와 버전을 바꾸지 않음
        assertThat(noticeService.find(noticeId).version()).isEqualTo(version);
        assertThat(noticeService.find(noticeId).images()).hasSize(1);
    }

    @Test
    void invalidImageIdentifiersReturnTheSamePrivateNotFound() throws Exception {
        // given: 현재 ACTIVE 관리자와 구문이 잘못된 공지·사진·자녀 식별자
        AppUser admin = admin();

        // when: 잘못된 식별자를 직접 이미지 URL로 요청
        MvcResult badNotice = deny(get("/notice-images/not-a-number/" + UUID.randomUUID()).with(user(SsamsPrincipal.from(admin))));
        MvcResult badImage = deny(get("/notice-images/1/not-an-image").with(user(SsamsPrincipal.from(admin))));
        MvcResult badChild = deny(get("/notice-images/1/" + UUID.randomUUID()).param("childId", "invalid")
                .with(user(SsamsPrincipal.from(admin))));

        // then: 식별자 유형과 무관하게 동일한 빈 404 응답을 반환
        assertThat(badNotice.getResponse().getContentAsByteArray()).isEmpty();
        assertThat(badImage.getResponse().getContentAsByteArray()).isEmpty();
        assertThat(badChild.getResponse().getContentAsByteArray()).isEmpty();
    }

    private MvcResult deny(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andExpect(status().isNotFound())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, no-store, max-age=0"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn();
    }

    private AppUser admin() {
        return userRepository.saveAndFlush(AppUser.createAdmin(unique(), "{noop}password", "사진 관리자"));
    }

    private AppUser parent() {
        AppUser parent = AppUser.createInvitedParent("사진 학부모", null, null);
        parent.completeInvitation(unique(), "{noop}password");
        return userRepository.saveAndFlush(parent);
    }

    private static String unique() { return "image-" + UUID.randomUUID(); }

    private long createWithImages(AppUser admin, int count) throws Exception {
        return noticeService.create(admin.getId(), new NoticeCommand("사진 공지", null,
                Notice.Audience.ALL, List.of(), false),
                new NoticeImageCommand(java.util.Collections.nCopies(count, png()), null));
    }

    private String imagePath(long noticeId) {
        return "/notice-images/" + noticeId + "/" + noticeService.find(noticeId).images().getFirst().id();
    }

    private String storageKey(long noticeId) {
        return jdbc.queryForObject("SELECT storage_key FROM notice_image WHERE notice_id = ? ORDER BY display_order LIMIT 1",
                String.class, noticeId);
    }

    private static byte[] png() throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 10, BufferedImage.TYPE_INT_RGB), "png", output);
        return output.toByteArray();
    }
}
