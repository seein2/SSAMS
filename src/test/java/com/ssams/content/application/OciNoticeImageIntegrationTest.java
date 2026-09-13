package com.ssams.content.application;

import com.oracle.bmc.model.BmcException;
import com.oracle.bmc.objectstorage.ObjectStorage;
import com.oracle.bmc.objectstorage.requests.DeleteObjectRequest;
import com.oracle.bmc.objectstorage.requests.GetObjectRequest;
import com.oracle.bmc.objectstorage.requests.ListObjectsRequest;
import com.oracle.bmc.objectstorage.requests.PutObjectRequest;
import com.oracle.bmc.objectstorage.responses.DeleteObjectResponse;
import com.oracle.bmc.objectstorage.responses.GetObjectResponse;
import com.oracle.bmc.objectstorage.responses.PutObjectResponse;
import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.content.domain.Notice;
import com.ssams.content.domain.NoticeImage;
import com.ssams.content.repository.NoticeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "ssams.notice.images.storage=oci",
        "ssams.notice.images.oci.namespace=test-namespace",
        "ssams.notice.images.oci.bucket=private-photos",
        "ssams.notice.images.oci.region=ap-chuncheon-1"
})
class OciNoticeImageIntegrationTest {

    @Autowired
    AdminNoticeService noticeService;

    @Autowired
    NoticeImageService imageService;

    @Autowired
    NoticeImageCleanup imageCleanup;

    @Autowired
    NoticeRepository noticeRepository;

    @Autowired
    AppUserRepository userRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    TransactionTemplate transactions;

    @MockitoBean
    ObjectStorage client;

    private final Map<String, byte[]> objects = new HashMap<>();
    private boolean deletionDenied;

    @BeforeEach
    void cleanNoticesAndConfigureObjectStorage() {
        jdbcTemplate.update("DELETE FROM notice");
        jdbcTemplate.update("DELETE FROM notice_image_deletion");
        objects.clear();
        deletionDenied = false;
        when(client.putObject(any(PutObjectRequest.class))).thenAnswer(invocation -> {
            PutObjectRequest request = invocation.getArgument(0);
            objects.put(request.getObjectName(), request.getPutObjectBody().readAllBytes());
            return PutObjectResponse.builder().build();
        });
        when(client.getObject(any(GetObjectRequest.class))).thenAnswer(invocation -> {
            GetObjectRequest request = invocation.getArgument(0);
            byte[] bytes = objects.get(request.getObjectName());
            if (bytes == null) throw notAuthorizedOrNotFound();
            return GetObjectResponse.builder()
                    .inputStream(new ByteArrayInputStream(bytes))
                    .contentLength((long) bytes.length)
                    .build();
        });
        when(client.deleteObject(any(DeleteObjectRequest.class))).thenAnswer(invocation -> {
            if (deletionDenied) throw notAuthorizedOrNotFound();
            DeleteObjectRequest request = invocation.getArgument(0);
            objects.remove(request.getObjectName());
            return DeleteObjectResponse.builder().build();
        });
    }

    @Test
    void committedNoticeUsesItsPersistedStorageKeyToReadThePrivateObject() {
        // given: 활성 관리자와 비공개 OCI 저장소에 게시할 정상 PNG 사진
        AppUser admin = saveAdmin();

        // when: 사진 공지를 커밋한 뒤 관리자가 공개 사진 ID로 사진을 조회
        long noticeId = create(admin);
        NoticeImage image = snapshot(noticeId).images().getFirst();
        NoticeImageService.ImageFile downloaded = imageService.read(
                admin.getId(), null, noticeId, image.getId());

        // then: DB의 내부 저장 키가 OCI 객체와 연결되며 접근 허용 후 해당 사진 바이트를 반환
        assertThat(noticeRepository.count()).isEqualTo(1);
        assertThat(objects).containsOnlyKeys(image.getStorageKey());
        assertThat(image.getStorageKey()).doesNotContain(image.getId());
        assertThat(downloaded.bytes()).isEqualTo(objects.get(image.getStorageKey()));
        assertThat(downloaded.format()).isEqualTo("image/png");
        assertThat(image.getSizeBytes()).isEqualTo(downloaded.bytes().length);
        assertThat(pendingKeys()).isEmpty();
        verify(client).putObject(any(PutObjectRequest.class));
        verify(client).getObject(any(GetObjectRequest.class));
        verify(client, never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void enclosingTransactionRollbackRemovesTheUploadedObjectAndDatabaseRows() {
        // given: 활성 관리자와 외부 트랜잭션 안에서 OCI에 업로드할 새 사진
        AppUser admin = saveAdmin();

        // when: 사진 업로드와 공지 저장이 성공한 뒤 호출자 트랜잭션을 롤백
        transactions.executeWithoutResult(status -> {
            create(admin);
            assertThat(objects).hasSize(1);
            status.setRollbackOnly();
        });

        // then: DB 롤백 시 새 OCI 객체도 보상 삭제하고 삭제 대기 행을 남기지 않음
        assertThat(noticeRepository.count()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notice_image", Long.class)).isZero();
        assertThat(objects).isEmpty();
        assertThat(pendingKeys()).isEmpty();
        verify(client).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void permission404KeepsCommittedDeletionQueuedUntilPermissionsRecover() {
        // given: 기존 사진의 OCI 삭제와 부재 확인 목록 조회가 모두 권한 오류로 실패하는 상황
        AppUser admin = saveAdmin();
        long noticeId = create(admin);
        Snapshot original = snapshot(noticeId);
        String key = original.images().getFirst().getStorageKey();
        deletionDenied = true;
        when(client.listObjects(any(ListObjectsRequest.class))).thenThrow(notAuthorizedOrNotFound());

        // when: 사진 제거를 커밋하고 삭제 대기를 확인한 뒤 권한 복구 후 재시도
        noticeService.update(admin.getId(), noticeId, original.version(), command(),
                new NoticeImageCommand(List.of(), List.of()));
        assertThat(snapshot(noticeId).images()).isEmpty();
        assertThat(objects).containsOnlyKeys(key);
        assertThat(pendingKeys()).containsExactly(key);
        verify(client).listObjects(any(ListObjectsRequest.class));
        deletionDenied = false;
        imageCleanup.retryPendingDeletions();

        // then: 권한 오류를 객체 부재로 오인하지 않으며 복구 후 실제 객체와 삭제 대기를 제거
        assertThat(objects).isEmpty();
        assertThat(pendingKeys()).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notice_image", Long.class)).isZero();
    }

    @Test
    void suspendedAdministratorIsRejectedBeforeReadingTheOciObject() {
        // given: 기존 사진의 공지 ID와 공개 사진 ID를 알고 있지만 정지된 관리자
        AppUser admin = saveAdmin();
        long noticeId = create(admin);
        String imageId = snapshot(noticeId).images().getFirst().getId();
        admin.suspend();
        userRepository.saveAndFlush(admin);

        // when: 정지된 관리자가 기존 사진을 조회
        // then: 사진 존재 여부를 노출하지 않고 OCI 다운로드 호출 전에 접근을 거절
        assertThatThrownBy(() -> imageService.read(admin.getId(), null, noticeId, imageId))
                .isInstanceOf(NoticeNotFoundException.class);
        verify(client, never()).getObject(any(GetObjectRequest.class));
        assertThat(objects).hasSize(1);
    }

    private long create(AppUser admin) {
        return noticeService.create(admin.getId(), command(), new NoticeImageCommand(List.of(png()), null));
    }

    private Snapshot snapshot(long noticeId) {
        return transactions.execute(status -> {
            Notice notice = noticeRepository.findById(noticeId).orElseThrow();
            return new Snapshot(notice.getVersion(), notice.getImages());
        });
    }

    private List<String> pendingKeys() {
        return jdbcTemplate.queryForList("SELECT storage_key FROM notice_image_deletion", String.class);
    }

    private AppUser saveAdmin() {
        return userRepository.saveAndFlush(AppUser.createAdmin(
                "oci-photo-admin-" + UUID.randomUUID(), "{noop}password", "OCI 사진 관리자"));
    }

    private static NoticeCommand command() {
        return new NoticeCommand("OCI 사진 공지", null, Notice.Audience.ALL, List.of(), false);
    }

    private static byte[] png() {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            BufferedImage image = new BufferedImage(8, 6, BufferedImage.TYPE_INT_ARGB);
            image.setRGB(0, 0, 0xff2468ac);
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
    }

    private static BmcException notAuthorizedOrNotFound() {
        return new BmcException(404, "NotAuthorizedOrNotFound", "test permission failure", "test-request");
    }

    private record Snapshot(long version, List<NoticeImage> images) { }
}
