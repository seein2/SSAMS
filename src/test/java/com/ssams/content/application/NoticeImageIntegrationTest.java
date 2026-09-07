package com.ssams.content.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.content.domain.Notice;
import com.ssams.content.domain.NoticeImage;
import com.ssams.content.repository.NoticeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static com.ssams.content.application.NoticeValidationException.Reason.IMAGE_STORAGE_FAILED;
import static com.ssams.content.application.NoticeValidationException.Reason.INVALID_IMAGES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class NoticeImageIntegrationTest {

    @TempDir
    static Path imageDirectory;

    @DynamicPropertySource
    static void imageStorageProperties(DynamicPropertyRegistry registry) {
        registry.add("ssams.notice.images.directory", () -> imageDirectory.toString());
    }

    @Autowired
    AdminNoticeService noticeService;

    @Autowired
    NoticeImageService imageService;

    @MockitoSpyBean
    NoticeRepository noticeRepository;

    @MockitoSpyBean
    NoticeImageStorage storage;

    @Autowired
    AppUserRepository userRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    TransactionTemplate transactions;

    @BeforeEach
    void cleanNoticesAndImages() throws IOException {
        jdbcTemplate.update("DELETE FROM notice");
        jdbcTemplate.update("DELETE FROM notice_image_deletion");
        try (var files = Files.list(imageDirectory)) {
            for (Path file : files.toList()) {
                Files.delete(file);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 5})
    void createAcceptsZeroThroughFiveImagesAndPersistsMatchingFiles(int count) {
        // given: 활성 관리자와 최대 다섯 장 이내의 유효한 PNG·JPEG 업로드
        AppUser admin = saveAdmin();
        List<byte[]> uploads = uploads(count);

        // when: 공지와 이미지를 하나의 게시 요청으로 저장
        long noticeId = noticeService.create(admin.getId(), command("사진 공지"),
                new NoticeImageCommand(uploads, null));
        Snapshot stored = snapshot(noticeId);

        // then: 사진 수·순서·메타데이터와 실제 파일이 모두 일치하며 외부 ID와 저장 키는 분리
        assertThat(stored.images()).hasSize(count);
        assertThat(imageCount(noticeId)).isEqualTo(count);
        assertThat(stored.images()).extracting(NoticeImage::getDisplayOrder)
                .containsExactlyElementsOf(IntStream.range(0, count).boxed().toList());
        assertThat(stored.images()).allSatisfy(image -> {
            assertThat(UUID.fromString(image.getId()).toString()).isEqualTo(image.getId());
            assertThat(image.getStorageKey()).doesNotContain(image.getId());
            assertThat(image.getFormat()).isEqualTo(image.getDisplayOrder() % 2 == 0
                    ? "image/png" : "image/jpeg");
            assertThat(image.getWidth()).isEqualTo(8);
            assertThat(image.getHeight()).isEqualTo(6);
            assertThat(image.getSizeBytes()).isEqualTo(storage.read(image.getStorageKey()).length);
        });
        assertThat(storedFiles()).hasSize(count);
        assertThat(pendingDeletions()).isZero();
    }

    @Test
    void sixImagesRejectTheEntireCreateBeforeAnyFileRemains() {
        // given: 이미지 수 제한을 넘긴 여섯 장의 정상 사진과 활성 관리자
        AppUser admin = saveAdmin();

        // when: 여섯 장을 한 공지에 첨부해 게시
        // then: 이미지 검증 오류를 반환하고 공지·사진 행·파일을 남기지 않음
        assertReason(() -> noticeService.create(admin.getId(), command("초과 사진"),
                new NoticeImageCommand(uploads(6), null)), INVALID_IMAGES);
        assertNoNoticeOrImageFiles();
    }

    @Test
    void invalidImageAmongFiveRejectsEveryImageAndNotice() {
        // given: 정상 PNG 네 장 뒤에 이미지가 아닌 바이트가 섞인 업로드
        AppUser admin = saveAdmin();
        List<byte[]> uploads = List.of(png(), png(), png(), png(), new byte[]{1, 2, 3});

        // when: 다섯 장 중 마지막 파일을 해석할 수 없는 공지를 게시
        // then: 정상 파일만 부분 저장하지 않고 전체 게시를 취소
        assertReason(() -> noticeService.create(admin.getId(), command("혼합 파일"),
                new NoticeImageCommand(uploads, null)), INVALID_IMAGES);
        assertNoNoticeOrImageFiles();
    }

    @Test
    void addingSixthImageRejectsUpdateAndPreservesTheExistingFive() {
        // given: 이미 사진 다섯 장이 첨부된 공지와 추가할 정상 사진 한 장
        AppUser admin = saveAdmin();
        long noticeId = create(admin, 5);
        Snapshot original = snapshot(noticeId);

        // when: 기존 사진을 모두 유지하면서 여섯 번째 사진을 추가
        // then: 최종 사진 수 초과로 수정을 거부하고 기존 다섯 사진과 파일을 보존
        assertReason(() -> noticeService.update(admin.getId(), noticeId, original.version(),
                command("여섯 번째 사진"), new NoticeImageCommand(uploads(1), null)), INVALID_IMAGES);
        assertThat(snapshot(noticeId).images()).extracting(NoticeImage::getId)
                .containsExactlyElementsOf(original.images().stream().map(NoticeImage::getId).toList());
        assertThat(imageCount(noticeId)).isEqualTo(5);
        assertThat(storedFiles()).hasSize(5);
    }

    @Test
    void secondFileStorageFailureCompensatesTheFirstFileAndDatabaseRows() {
        // given: 첫 파일은 저장되지만 두 번째 파일 저장이 실패하는 저장소
        AppUser admin = saveAdmin();
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            if (calls.incrementAndGet() == 2) {
                throw new NoticeValidationException(IMAGE_STORAGE_FAILED);
            }
            return invocation.callRealMethod();
        }).when(storage).store(any(NoticeImageStorage.PreparedImage.class), any());

        // when: 정상 사진 두 장을 공지와 함께 게시
        // then: 저장 실패를 반환하고 먼저 쓴 파일도 보상 삭제하여 부분 게시를 방지
        assertReason(() -> noticeService.create(admin.getId(), command("저장 실패"),
                new NoticeImageCommand(uploads(2), null)), IMAGE_STORAGE_FAILED);
        assertNoNoticeOrImageFiles();
    }

    @Test
    void partialFileDeletionFailureAfterStorageErrorIsQueuedAndRetried() {
        // given: 부분 파일 생성 직후 저장이 실패하고 롤백 보상 삭제도 실패하는 저장소
        AppUser admin = saveAdmin();
        String key = UUID.randomUUID() + ".png";
        doAnswer(invocation -> {
            Files.write(imageDirectory.resolve(key), new byte[]{1, 2, 3},
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            Consumer<String> onCreated = invocation.getArgument(1);
            onCreated.accept(key);
            throw new NoticeValidationException(IMAGE_STORAGE_FAILED);
        }).when(storage).store(any(NoticeImageStorage.PreparedImage.class), any());
        doThrow(new IllegalStateException("test partial file deletion failure"))
                .when(storage).delete(key);

        // when: 게시 실패 후 남은 부분 파일의 삭제 대기를 확인하고 저장소 복구 후 재시도
        assertReason(() -> noticeService.create(admin.getId(), command("부분 파일 저장 실패"),
                new NoticeImageCommand(uploads(1), null)), IMAGE_STORAGE_FAILED);
        assertThat(noticeRepository.count()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notice_image", Long.class)).isZero();
        assertThat(storedFiles()).containsExactly(key);
        assertThat(jdbcTemplate.queryForList(
                "SELECT storage_key FROM notice_image_deletion", String.class)).containsExactly(key);
        doCallRealMethod().when(storage).delete(key);
        imageService.retryPendingDeletions();

        // then: 저장 반환값이 없었던 부분 파일도 추적하여 파일과 삭제 대기를 모두 제거
        assertNoNoticeOrImageFiles();
    }

    @Test
    void enclosingTransactionRollbackCompensatesNewlyStoredFiles() {
        // given: 활성 관리자와 외부 트랜잭션 안에서 저장할 새 사진
        AppUser admin = saveAdmin();

        // when: 게시 Service가 성공한 뒤 호출자 트랜잭션을 롤백
        transactions.executeWithoutResult(status -> {
            noticeService.create(admin.getId(), command("호출자 롤백"),
                    new NoticeImageCommand(uploads(1), null));
            assertThat(storedFiles()).hasSize(1);
            status.setRollbackOnly();
        });

        // then: DB 롤백과 함께 새 실제 파일도 제거
        assertNoNoticeOrImageFiles();
    }

    @Test
    void imageOnlyReorderPreservesPublicIdsAndIncrementsNoticeVersionAndAudit() {
        // given: 세 장이 게시되어 있고 마지막 수정 시각이 과거인 공지
        AppUser admin = saveAdmin();
        long noticeId = create(admin, 3);
        jdbcTemplate.update("UPDATE notice SET updated_at = '2000-01-01 00:00:00' WHERE id = ?", noticeId);
        Snapshot original = snapshot(noticeId);
        List<NoticeImage> images = original.images();

        // when: 제목·본문·공개 범위는 유지하고 마지막 사진을 맨 앞으로 이동
        noticeService.update(admin.getId(), noticeId, original.version(), command("사진 공지"),
                new NoticeImageCommand(List.of(), List.of(
                        existing(images.get(2)), existing(images.get(0)), existing(images.get(1)))));
        Snapshot reordered = snapshot(noticeId);

        // then: 사진 외부 ID와 파일을 유지하면서 표시 순서·공지 버전·수정 시각만 갱신
        assertThat(reordered.images()).extracting(NoticeImage::getId)
                .containsExactly(images.get(2).getId(), images.get(0).getId(), images.get(1).getId());
        assertThat(reordered.images()).extracting(NoticeImage::getDisplayOrder).containsExactly(0, 1, 2);
        assertThat(reordered.images()).extracting(NoticeImage::getStorageKey)
                .containsExactlyInAnyOrderElementsOf(images.stream().map(NoticeImage::getStorageKey).toList());
        assertThat(reordered.version()).isGreaterThan(original.version());
        assertThat(reordered.updatedAt()).isAfter(original.updatedAt());
        assertThat(imageCount(noticeId)).isEqualTo(3);
        assertThat(storedFiles()).hasSize(3);
    }

    @Test
    void omittedOrderRetainsExistingImagesAndAppendsUploads() {
        // given: 한 장이 첨부된 기존 공지와 순서 입력을 생략한 새 업로드
        AppUser admin = saveAdmin();
        long noticeId = create(admin, 1);
        Snapshot original = snapshot(noticeId);

        // when: 명시적인 순서 변경 없이 사진 한 장을 추가
        noticeService.update(admin.getId(), noticeId, original.version(), command("사진 추가"),
                new NoticeImageCommand(uploads(1), null));
        Snapshot updated = snapshot(noticeId);

        // then: 원래 사진을 첫 번째로 보존하고 새 사진을 그 뒤에 저장
        assertThat(updated.images()).hasSize(2);
        assertThat(updated.images().getFirst().getId()).isEqualTo(original.images().getFirst().getId());
        assertThat(updated.images()).extracting(NoticeImage::getDisplayOrder).containsExactly(0, 1);
        assertThat(imageCount(noticeId)).isEqualTo(2);
        assertThat(storedFiles()).hasSize(2);
    }

    @Test
    void crossNoticeImageIdRejectsUpdateWithoutChangingEitherNotice() {
        // given: 서로 다른 사진을 가진 공지 두 건과 다른 공지의 사진 ID
        AppUser admin = saveAdmin();
        long firstId = create(admin, 1);
        long otherId = create(admin, 1);
        Snapshot first = snapshot(firstId);
        Snapshot other = snapshot(otherId);

        // when: 첫 공지의 순서 입력에 다른 공지의 사진 ID를 삽입
        // then: 변경을 거부하고 두 공지의 사진 관계와 실제 파일을 모두 보존
        assertReason(() -> noticeService.update(admin.getId(), firstId, first.version(),
                command("변조 요청"), new NoticeImageCommand(List.of(),
                        List.of(existing(other.images().getFirst())))), INVALID_IMAGES);
        assertThat(snapshot(firstId).images()).extracting(NoticeImage::getId)
                .containsExactly(first.images().getFirst().getId());
        assertThat(snapshot(otherId).images()).extracting(NoticeImage::getId)
                .containsExactly(other.images().getFirst().getId());
        assertThat(storedFiles()).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"duplicate-existing", "duplicate-new", "missing-upload", "out-of-range", "malformed"})
    void invalidOrderTokensRejectUpdateAndPreserveOldImage(String invalidCase) {
        // given: 기존 사진 한 장과 새 업로드 한 장에 중복·누락·범위 초과·형식 오류가 있는 순서
        AppUser admin = saveAdmin();
        long noticeId = create(admin, 1);
        Snapshot original = snapshot(noticeId);
        String old = existing(original.images().getFirst());
        List<String> order = switch (invalidCase) {
            case "duplicate-existing" -> List.of(old, old, "new:0");
            case "duplicate-new" -> List.of("new:0", "new:0");
            case "missing-upload" -> List.of(old);
            case "out-of-range" -> List.of("new:1");
            default -> List.of("new:0/../file");
        };

        // when: 잘못된 순서 토큰으로 기존 사진과 새 사진을 저장
        // then: 요청 전체를 거부하고 공지 버전·기존 사진·기존 파일을 그대로 보존
        assertReason(() -> noticeService.update(admin.getId(), noticeId, original.version(),
                command("잘못된 순서"), new NoticeImageCommand(uploads(1), order)), INVALID_IMAGES);
        Snapshot stored = snapshot(noticeId);
        assertThat(stored.version()).isEqualTo(original.version());
        assertThat(stored.images()).extracting(NoticeImage::getId)
                .containsExactly(original.images().getFirst().getId());
        assertThat(storedFiles()).hasSize(1);
    }

    @Test
    void explicitEmptyOrderRemovesFilesOnlyAfterCommit() {
        // given: 한 장이 첨부된 공지와 해당 파일의 내부 저장 키
        AppUser admin = saveAdmin();
        long noticeId = create(admin, 1);
        Snapshot original = snapshot(noticeId);
        String key = original.images().getFirst().getStorageKey();

        // when: 외부 트랜잭션 안에서 빈 순서로 사진을 모두 제거하고 커밋
        transactions.executeWithoutResult(status -> {
            noticeService.update(admin.getId(), noticeId, original.version(), command("사진 제거"),
                    new NoticeImageCommand(List.of(), List.of()));
            assertThat(Files.exists(imageDirectory.resolve(key))).isTrue();
        });

        // then: 커밋 전까지 파일을 보존하고 커밋 후 사진 행·실제 파일·삭제 대기를 모두 제거
        assertThat(snapshot(noticeId).images()).isEmpty();
        assertThat(imageCount(noticeId)).isZero();
        assertThat(storedFiles()).isEmpty();
        assertThat(pendingDeletions()).isZero();
    }

    @Test
    void replacementRollbackPreservesOldFileAndRemovesNewFile() {
        // given: 한 장이 첨부된 기존 공지와 교체할 새 사진
        AppUser admin = saveAdmin();
        long noticeId = create(admin, 1);
        Snapshot original = snapshot(noticeId);
        String key = original.images().getFirst().getStorageKey();

        // when: 기존 사진을 새 업로드로 교체한 후 외부 트랜잭션을 롤백
        transactions.executeWithoutResult(status -> {
            noticeService.update(admin.getId(), noticeId, original.version(), command("교체 후 롤백"),
                    new NoticeImageCommand(uploads(1), List.of("new:0")));
            assertThat(Files.exists(imageDirectory.resolve(key))).isTrue();
            status.setRollbackOnly();
        });

        // then: 원래 공지·사진·파일을 복구하고 새 파일과 삭제 대기 행은 남기지 않음
        assertThat(snapshot(noticeId).images()).extracting(NoticeImage::getId)
                .containsExactly(original.images().getFirst().getId());
        assertThat(storedFiles()).containsExactly(key);
        assertThat(pendingDeletions()).isZero();
    }

    @Test
    void databaseFailureDuringReplacementPreservesOldFileAndCompensatesNewFile() {
        // given: 기존 사진 공지를 수정할 때 DB flush가 실패하는 상황
        AppUser admin = saveAdmin();
        long noticeId = create(admin, 1);
        Snapshot original = snapshot(noticeId);
        String oldKey = original.images().getFirst().getStorageKey();
        doThrow(new DataIntegrityViolationException("test database failure"))
                .when(noticeRepository).flush();

        // when: 사진을 교체하여 실제 파일 저장 후 DB 반영을 시도
        // then: DB 오류로 전체 수정을 롤백하고 기존 파일만 보존
        assertThatThrownBy(() -> noticeService.update(admin.getId(), noticeId, original.version(),
                command("DB 실패"), new NoticeImageCommand(uploads(1), List.of("new:0"))))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot(noticeId).title()).isEqualTo(original.title());
        assertThat(snapshot(noticeId).images()).extracting(NoticeImage::getId)
                .containsExactly(original.images().getFirst().getId());
        assertThat(storedFiles()).containsExactly(oldKey);
        assertThat(pendingDeletions()).isZero();
    }

    @Test
    void failedCommittedFileDeletionRemainsQueuedUntilSuccessfulRetry() {
        // given: 기존 사진 파일의 삭제만 일시적으로 실패하는 공지
        AppUser admin = saveAdmin();
        long noticeId = create(admin, 1);
        Snapshot original = snapshot(noticeId);
        String key = original.images().getFirst().getStorageKey();
        doThrow(new IllegalStateException("test deletion failure")).when(storage).delete(key);

        // when: 사진을 제거해 커밋하고 삭제 실패 상태를 확인한 뒤 저장소 복구 후 재시도
        noticeService.update(admin.getId(), noticeId, original.version(), command("사진 제거"),
                new NoticeImageCommand(List.of(), List.of()));
        assertThat(snapshot(noticeId).images()).isEmpty();
        assertThat(storedFiles()).containsExactly(key);
        assertThat(pendingDeletions()).isEqualTo(1);
        doCallRealMethod().when(storage).delete(key);
        imageService.retryPendingDeletions();

        // then: 사용자에게 제거된 사진은 재노출하지 않고 재시도에서 파일과 대기 행을 제거
        assertThat(storedFiles()).isEmpty();
        assertThat(pendingDeletions()).isZero();
    }

    @Test
    void permanentNoticeDeletionRemovesImageRowsAndFiles() {
        // given: 사진 두 장이 첨부된 공지와 최신 버전
        AppUser admin = saveAdmin();
        long noticeId = create(admin, 2);
        Snapshot original = snapshot(noticeId);

        // when: 관리자가 공지를 영구 삭제
        noticeService.delete(admin.getId(), noticeId, original.version());

        // then: 공지·사진 레코드와 실제 파일을 모두 제거하여 고아 파일을 남기지 않음
        assertNoNoticeOrImageFiles();
    }

    @Test
    void permanentNoticeDeletionRollbackPreservesImagesAndFiles() {
        // given: 사진 한 장이 첨부된 공지와 최신 버전
        AppUser admin = saveAdmin();
        long noticeId = create(admin, 1);
        Snapshot original = snapshot(noticeId);
        String key = original.images().getFirst().getStorageKey();

        // when: 공지를 영구 삭제한 호출자 트랜잭션을 커밋하지 않고 롤백
        transactions.executeWithoutResult(status -> {
            noticeService.delete(admin.getId(), noticeId, original.version());
            status.setRollbackOnly();
        });

        // then: 삭제가 확정되지 않은 공지의 사진 레코드와 실제 파일을 모두 유지
        assertThat(snapshot(noticeId).images()).extracting(NoticeImage::getId)
                .containsExactly(original.images().getFirst().getId());
        assertThat(storedFiles()).containsExactly(key);
        assertThat(pendingDeletions()).isZero();
    }

    private long create(AppUser admin, int imageCount) {
        return noticeService.create(admin.getId(), command("사진 공지"),
                new NoticeImageCommand(uploads(imageCount), null));
    }

    private Snapshot snapshot(long noticeId) {
        return transactions.execute(status -> {
            Notice notice = noticeRepository.findById(noticeId).orElseThrow();
            return new Snapshot(notice.getTitle(), notice.getVersion(), notice.getUpdatedAt(), notice.getImages());
        });
    }

    private int imageCount(long noticeId) {
        return jdbcTemplate.queryForObject("SELECT image_count FROM notice WHERE id = ?", Integer.class, noticeId);
    }

    private long pendingDeletions() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notice_image_deletion", Long.class);
    }

    private List<String> storedFiles() {
        try (var files = Files.list(imageDirectory)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
    }

    private void assertNoNoticeOrImageFiles() {
        assertThat(noticeRepository.count()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notice_image", Long.class)).isZero();
        assertThat(storedFiles()).isEmpty();
        assertThat(pendingDeletions()).isZero();
    }

    private AppUser saveAdmin() {
        return userRepository.saveAndFlush(AppUser.createAdmin(
                "notice-image-admin-" + UUID.randomUUID(), "{noop}password", "사진 관리자"));
    }

    private static String existing(NoticeImage image) {
        return "existing:" + image.getId();
    }

    private static NoticeCommand command(String title) {
        return new NoticeCommand(title, null, Notice.Audience.ALL, List.of(), false);
    }

    private static List<byte[]> uploads(int count) {
        return IntStream.range(0, count).mapToObj(index -> image(index % 2 == 0 ? "png" : "jpeg")).toList();
    }

    private static byte[] png() {
        return image("png");
    }

    private static byte[] image(String format) {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            BufferedImage image = new BufferedImage(8, 6,
                    format.equals("png") ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
            image.setRGB(0, 0, 0xff2468ac);
            ImageIO.write(image, format, output);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
    }

    private static void assertReason(Runnable action, NoticeValidationException.Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(NoticeValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(reason));
    }

    private record Snapshot(String title, long version, Instant updatedAt, List<NoticeImage> images) {
    }
}
