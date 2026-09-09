package com.ssams.content.application;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32;

import static com.ssams.content.application.NoticeValidationException.Reason.IMAGE_STORAGE_FAILED;
import static com.ssams.content.application.NoticeValidationException.Reason.INVALID_IMAGES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class NoticeImageStorageTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void emptyUploadListDoesNotCreateAStorageDirectory() {
        // given: 아직 존재하지 않는 외부 이미지 디렉터리와 첨부 없는 공지
        Path images = temporaryDirectory.resolve("images");
        NoticeImageStorage storage = new NoticeImageStorage(new LocalNoticeImageFiles(images.toString()));

        // when: 첨부 파일이 없는 요청을 준비
        List<NoticeImageStorage.PreparedImage> prepared = storage.prepare(List.of());

        // then: 빈 결과만 반환하고 디렉터리나 파일을 생성하지 않음
        assertThat(prepared).isEmpty();
        assertThat(images).doesNotExist();
    }

    @Test
    void pngIsResizedTo2048PixelsAndPreservesTransparency() throws Exception {
        // given: 긴 변 3000픽셀과 반투명 픽셀을 가진 PNG 바이트
        NoticeImageStorage storage = storage();
        byte[] upload = image("png", 3000, 1500, new Color(60, 90, 120, 100));

        // when: 업로드 바이트를 안전한 이미지로 변환
        NoticeImageStorage.PreparedImage prepared = storage.prepare(List.of(upload)).getFirst();
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(prepared.bytes()));

        // then: 비율을 유지한 2048×1024 PNG가 되고 투명도도 유지
        assertThat(prepared.format()).isEqualTo("image/png");
        assertThat(prepared.width()).isEqualTo(2048);
        assertThat(prepared.height()).isEqualTo(1024);
        assertThat(decoded.getColorModel().hasAlpha()).isTrue();
        assertThat(new Color(decoded.getRGB(100, 100), true).getAlpha()).isEqualTo(100);
    }

    @Test
    void jpegIsReencodedWithoutExifOrUpscaling() throws Exception {
        // given: EXIF APP1 세그먼트와 작은 원본 크기를 가진 JPEG
        NoticeImageStorage storage = storage();
        byte[] original = image("jpeg", 40, 20, Color.BLUE);
        byte[] exif = new byte[]{'E', 'x', 'i', 'f', 0, 0, 'I', 'I', 42, 0,
                8, 0, 0, 0, 0, 0, 0, 0, 0, 0};
        byte[] uploaded = addExif(original, exif);

        // when: 메타데이터가 있는 JPEG를 새 이미지에 그려 다시 인코딩
        NoticeImageStorage.PreparedImage prepared = storage.prepare(List.of(uploaded))
                .getFirst();

        // then: MIME과 크기를 유지하며 EXIF를 제거하고 다시 디코딩 가능한 JPEG만 반환
        assertThat(prepared.format()).isEqualTo("image/jpeg");
        assertThat(prepared.width()).isEqualTo(40);
        assertThat(prepared.height()).isEqualTo(20);
        assertThat(new String(prepared.bytes(), StandardCharsets.ISO_8859_1)).doesNotContain("Exif");
        assertThat(ImageIO.read(new ByteArrayInputStream(prepared.bytes()))).isNotNull();
    }

    @Test
    void exifOrientationSixRotatesPhonePhotoBeforeRemovingMetadata() throws Exception {
        // given: 왼쪽은 빨강·오른쪽은 파랑이고 EXIF로 시계방향 90도 회전을 지정한 휴대폰 사진
        NoticeImageStorage storage = storage();
        BufferedImage original = new BufferedImage(80, 40, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = original.createGraphics();
        graphics.setColor(Color.RED);
        graphics.fillRect(0, 0, 40, 40);
        graphics.setColor(Color.BLUE);
        graphics.fillRect(40, 0, 40, 40);
        graphics.dispose();
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        ImageIO.write(original, "jpeg", jpeg);
        byte[] uploaded = addExif(jpeg.toByteArray(), orientationExif(6));

        // when: EXIF 방향을 실제 픽셀에 반영한 뒤 새 JPEG로 변환
        NoticeImageStorage.PreparedImage prepared = storage.prepare(List.of(uploaded)).getFirst();
        BufferedImage result = ImageIO.read(new ByteArrayInputStream(prepared.bytes()));

        // then: 세로 사진의 위쪽은 빨강·아래쪽은 파랑이고 EXIF는 결과에 남지 않음
        assertThat(prepared.width()).isEqualTo(40);
        assertThat(prepared.height()).isEqualTo(80);
        assertThat(new Color(result.getRGB(20, 20)).getRed()).isGreaterThan(220);
        assertThat(new Color(result.getRGB(20, 60)).getBlue()).isGreaterThan(220);
        assertThat(new String(prepared.bytes(), StandardCharsets.ISO_8859_1)).doesNotContain("Exif");
    }

    @Test
    void malformedExifDirectoryOffsetIsRejectedWithoutReadingOutsideSegment() throws Exception {
        // given: APP1 세그먼트 바깥의 거대한 TIFF 디렉터리 오프셋을 선언한 JPEG
        NoticeImageStorage storage = storage();
        byte[] exif = orientationExif(6);
        ByteBuffer.wrap(exif).order(ByteOrder.LITTLE_ENDIAN).putInt(10, -16);
        byte[] uploaded = addExif(image("jpeg", 10, 10, Color.BLUE), exif);

        // when: EXIF 구조의 범위를 벗어난 파일을 준비
        // then: 배열 범위 예외나 원문 노출 없이 이미지 검증 오류로 거부
        assertInvalid(() -> storage.prepare(List.of(uploaded)));
    }

    @Test
    void truncatedJpegAndMissingPngEndChunkAreRejected() throws Exception {
        // given: JPEG 종료 마커를 자른 파일과 PNG IEND 청크가 없는 파일
        NoticeImageStorage storage = storage();
        byte[] jpeg = image("jpeg", 10, 10, Color.BLUE);
        byte[] png = image("png", 10, 10, Color.BLUE);

        // when: 디코더가 일부 픽셀을 복구할 수 있어도 완성되지 않은 파일을 준비
        // then: 두 파일 모두 완료 마커 검증으로 거부
        assertInvalid(() -> storage.prepare(List.of(Arrays.copyOf(jpeg, jpeg.length - 2))));
        assertInvalid(() -> storage.prepare(List.of(Arrays.copyOf(png, png.length - 12))));
    }

    @Test
    void jpegWithTruncatedScanAndRestoredEndMarkerIsRejectedOnDecoderWarning() throws Exception {
        // given: 스캔 데이터 일부를 잘라내고 종료 마커만 다시 붙인 JPEG
        NoticeImageStorage storage = storage();
        byte[] jpeg = image("jpeg", 128, 128, Color.BLUE);
        byte[] corrupted = Arrays.copyOf(jpeg, jpeg.length - 20);
        corrupted[corrupted.length - 2] = (byte) 0xff;
        corrupted[corrupted.length - 1] = (byte) 0xd9;

        // when: 헤더·종료 마커는 있지만 디코더 경고가 발생하는 첨부를 준비
        // then: 불완전한 이미지를 정상 파일로 재저장하지 않고 검증 오류로 거부
        assertInvalid(() -> storage.prepare(List.of(corrupted)));
    }

    @Test
    void unsupportedImageTypeAndForgedImageBytesAreRejected() throws Exception {
        // given: JPEG·PNG 외 형식인 GIF와 실제 픽셀이 없는 위조 PNG 바이트
        NoticeImageStorage storage = storage();
        byte[] gif = image("gif", 8, 8, Color.GREEN);
        byte[] forgedPng = new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10, 0};

        // when: 각 바이트를 첨부 이미지로 준비
        // then: 브라우저의 파일명·MIME에 의존하지 않고 실제 형식과 디코딩으로 거부
        assertInvalid(() -> storage.prepare(List.of(gif)));
        assertInvalid(() -> storage.prepare(List.of(forgedPng)));
    }

    @Test
    void pixelLimitIsCheckedWithLongArithmeticBeforeDecoding() throws Exception {
        // given: 25억 픽셀을 선언하지만 실제 데이터는 작은 PNG 헤더
        NoticeImageStorage storage = storage();
        byte[] inflatedHeader = image("png", 1, 1, Color.BLACK);
        ByteBuffer.wrap(inflatedHeader).putInt(16, 50_000).putInt(20, 50_000);
        CRC32 crc = new CRC32();
        crc.update(inflatedHeader, 12, 17);
        ByteBuffer.wrap(inflatedHeader).putInt(29, (int) crc.getValue());

        // when: 정수 곱셈이 넘칠 크기의 헤더를 가진 파일을 준비
        // then: 픽셀 버퍼를 디코딩하기 전에 업로드 검증 오류로 거부
        assertInvalid(() -> storage.prepare(List.of(inflatedHeader)));
    }

    @Test
    void emptyOversizedAndTooManyUploadsAreRejectedWithoutWritingFiles() throws Exception {
        // given: 0바이트 파일과 5MiB 초과 파일 및 6개 이미지 목록
        Path images = temporaryDirectory.resolve("images");
        NoticeImageStorage storage = new NoticeImageStorage(new LocalNoticeImageFiles(images.toString()));
        byte[] png = image("png", 1, 1, Color.BLACK);

        // when: 요청 파일 크기·개수 제한을 각각 위반
        // then: 모든 요청을 검증 오류로 거부하고 저장 디렉터리도 만들지 않음
        assertInvalid(() -> storage.prepare(List.of(new byte[0])));
        assertInvalid(() -> storage.prepare(List.of(new byte[5 * 1024 * 1024 + 1])));
        assertInvalid(() -> storage.prepare(List.of(png, png, png, png, png, png)));
        assertThat(images).doesNotExist();
    }

    @Test
    void fiveValidImagesAtTheByteLimitAreAccepted() throws Exception {
        // given: PNG 이미지 뒤 여유 바이트를 붙인 각 5MiB 파일 5개로 구성된 25MiB 요청
        NoticeImageStorage storage = storage();
        byte[] maximumUpload = Arrays.copyOf(image("png", 1, 1, Color.BLACK), 5 * 1024 * 1024);

        // when: 파일당 크기와 합계 크기의 허용 상한을 동시에 만족하는 요청을 준비
        List<NoticeImageStorage.PreparedImage> prepared = storage.prepare(List.of(
                maximumUpload, maximumUpload, maximumUpload, maximumUpload, maximumUpload
        ));

        // then: 5개 이미지를 허용하되 이미지가 아닌 뒤쪽 바이트는 재인코딩으로 제거
        assertThat(prepared).hasSize(5);
        assertThat(prepared).allSatisfy(image -> assertThat(image.bytes().length).isLessThan(1024));
    }

    @Test
    void invalidLastUploadDoesNotPersistEarlierValidImages() throws Exception {
        // given: 정상 PNG 다음에 잘못된 바이트를 넣은 한 번의 첨부 요청
        Path images = temporaryDirectory.resolve("images");
        NoticeImageStorage storage = new NoticeImageStorage(new LocalNoticeImageFiles(images.toString()));
        byte[] png = image("png", 5, 5, Color.RED);

        // when: 전체 첨부 이미지를 저장 전에 준비
        // then: 마지막 파일 검증 실패 시 앞의 정상 이미지도 디스크에 남기지 않음
        assertInvalid(() -> storage.prepare(List.of(png, new byte[]{1, 2, 3})));
        assertThat(images).doesNotExist();
    }

    @Test
    void storedImageUsesGeneratedKeyAndSupportsIdempotentDeletion() throws Exception {
        // given: 저장 준비를 마친 실제 PNG 이미지
        NoticeImageStorage storage = storage();
        NoticeImageStorage.PreparedImage prepared = storage.prepare(List.of(
                image("png", 5, 5, Color.MAGENTA)
        )).getFirst();

        // when: 새 키로 파일을 저장하고 읽은 뒤 같은 키를 두 번 삭제
        String key = storage.store(prepared);
        byte[] stored = storage.read(key);
        storage.delete(key);
        storage.delete(key);

        // then: 생성한 UUID 키로만 읽을 수 있고 재시도 삭제도 성공하며 이후 조회는 404
        assertThat(key).matches("[0-9a-f-]{36}\\.png");
        assertThat(stored).isEqualTo(prepared.bytes());
        assertThatThrownBy(() -> storage.read(key)).isInstanceOf(NoticeNotFoundException.class);
    }

    @Test
    void newlyCreatedFileKeyIsTrackedBeforeAWriteFailureAndPartialFileIsRemoved() throws Exception {
        // given: 생성 키를 기록한 직후 오류를 발생시켜 첫 쓰기 전에 실패시키는 콜백
        NoticeImageStorage storage = storage();
        NoticeImageStorage.PreparedImage prepared = storage.prepare(List.of(
                image("png", 5, 5, Color.MAGENTA)
        )).getFirst();
        AtomicReference<String> trackedKey = new AtomicReference<>();

        // when: 파일 생성 직후 전달받은 키를 보상 목록에 기록하고 저장 실패를 발생
        // then: 실패 전에 생성 키가 전달되며 자체 보상 삭제로 부분 파일은 남지 않음
        assertThatThrownBy(() -> storage.store(prepared, key -> {
            trackedKey.set(key);
            throw new IllegalStateException("simulated failure before writing image bytes");
        })).isInstanceOfSatisfying(NoticeValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(IMAGE_STORAGE_FAILED));
        assertThat(trackedKey.get()).matches("[0-9a-f-]{36}\\.png");
        assertThat(temporaryDirectory.resolve("images").resolve(trackedKey.get())).doesNotExist();
    }

    @Test
    void pathTraversalAndSymlinkedFilesCannotReadOrDeleteOutsideStorage() throws Exception {
        // given: 저장 디렉터리 밖 파일과 그 파일을 가리키는 이미지 이름의 심볼릭 링크
        Path images = Files.createDirectory(temporaryDirectory.resolve("images"));
        Path outside = temporaryDirectory.resolve("private-secret");
        Files.writeString(outside, "private bytes");
        String key = "11111111-1111-1111-1111-111111111111.png";
        Files.createSymbolicLink(images.resolve(key), outside);
        NoticeImageStorage storage = new NoticeImageStorage(new LocalNoticeImageFiles(images.toString()));

        // when: 상위 경로와 심볼릭 링크로 읽기·삭제를 시도
        // then: 저장소 외부 접근은 모두 거부하며 원본 외부 파일은 그대로 유지
        assertThatThrownBy(() -> storage.read("../private-secret"))
                .isInstanceOf(NoticeNotFoundException.class);
        assertThatThrownBy(() -> storage.read(key)).isInstanceOf(NoticeNotFoundException.class);
        assertThatThrownBy(() -> storage.delete("../private-secret"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> storage.delete(key)).isInstanceOf(IllegalStateException.class);
        assertThat(Files.readString(outside)).isEqualTo("private bytes");
    }

    @Test
    void repositoryAndSymlinkRootsAreRejectedWithoutExposingPaths() throws Exception {
        // given: Git 저장소 내부 경로와 외부 디렉터리를 가리키는 심볼릭 링크
        Path repository = Files.createDirectory(temporaryDirectory.resolve("repository"));
        Files.createDirectory(repository.resolve(".git"));
        Path link = temporaryDirectory.resolve("linked-images");
        Files.createSymbolicLink(link, temporaryDirectory);

        // when: 공개될 수 있는 저장소 경로와 심볼릭 링크를 저장루트로 설정
        // then: 두 설정 모두 실제 경로를 포함하지 않는 설정 오류로 거부
        assertThatThrownBy(() -> new LocalNoticeImageFiles(repository.resolve("images").toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("notice image directory is invalid")
                .hasNoCause();
        assertThatThrownBy(() -> new LocalNoticeImageFiles(link.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("notice image directory is invalid")
                .hasNoCause();
    }

    @Test
    void directoryReplacementWithSymlinkPreventsWrites() throws Exception {
        // given: 정상 경로로 설정한 뒤 외부 디렉터리를 가리키는 링크로 바뀐 저장루트
        Path images = temporaryDirectory.resolve("images");
        NoticeImageStorage storage = new NoticeImageStorage(new LocalNoticeImageFiles(images.toString()));
        Path outside = Files.createDirectory(temporaryDirectory.resolve("outside"));
        Files.createSymbolicLink(images, outside);
        NoticeImageStorage.PreparedImage prepared = storage.prepare(List.of(
                image("jpeg", 5, 5, Color.BLUE)
        )).getFirst();

        // when: 설정 이후 교체된 저장루트에 파일을 저장
        // then: 안전한 저장 오류만 반환하고 외부 디렉터리에 파일을 남기지 않음
        assertThatThrownBy(() -> storage.store(prepared))
                .isInstanceOfSatisfying(NoticeValidationException.class,
                        exception -> assertThat(exception.getReason()).isEqualTo(IMAGE_STORAGE_FAILED));
        try (var files = Files.list(outside)) {
            assertThat(files).isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 16_842_752, 16_842_754})
    void readsOnlyNonemptyBoundedObjectsAndAlwaysClosesTheStream(int byteCount) throws Exception {
        // given: 저장소가 빈 객체·정상 객체·허용 한도 초과 객체 중 하나의 스트림을 반환
        int maximumBytes = 2048 * 2048 * 4 + 65536;
        AtomicBoolean closed = new AtomicBoolean();
        ByteArrayInputStream stream = new ByteArrayInputStream(new byte[byteCount]) {
            @Override
            public void close() {
                closed.set(true);
            }
        };
        NoticeImageFiles files = mock(NoticeImageFiles.class);
        String key = "11111111-1111-1111-1111-111111111111.png";
        when(files.open(key)).thenReturn(stream);
        NoticeImageStorage storage = new NoticeImageStorage(files);

        // when: 서버 저장소에서 객체 내용을 읽음
        // then: 정상 크기만 반환하고 최대 한도+1 바이트까지만 소비한 뒤 스트림을 닫음
        if (byteCount == 0 || byteCount > maximumBytes) {
            assertThatThrownBy(() -> storage.read(key)).isInstanceOf(NoticeNotFoundException.class).hasNoCause();
        } else {
            assertThat(storage.read(key)).hasSize(byteCount);
        }
        assertThat(stream.available()).isEqualTo(Math.max(0, byteCount - maximumBytes - 1));
        assertThat(closed).isTrue();
    }

    @Test
    void interruptedReadClosesTheRemoteStreamAndHidesInternalDetails() throws Exception {
        // given: 읽는 도중 내부 주소를 포함한 네트워크 오류가 발생하는 스트림
        AtomicBoolean closed = new AtomicBoolean();
        InputStream stream = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("private remote diagnostics");
            }

            @Override
            public void close() {
                closed.set(true);
            }
        };
        NoticeImageFiles files = mock(NoticeImageFiles.class);
        String key = "11111111-1111-1111-1111-111111111111.png";
        when(files.open(key)).thenReturn(stream);
        NoticeImageStorage storage = new NoticeImageStorage(files);

        // when: 원격 스트림을 읽다가 통신이 끊김
        // then: 내부 예외 원문을 노출하지 않고 스트림도 닫음
        assertThatThrownBy(() -> storage.read(key)).isInstanceOf(NoticeNotFoundException.class).hasNoCause();
        assertThat(closed).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"../secret", "https://example.com/image.png", "_connection-test/file.txt"})
    void invalidKeysAreRejectedBeforeAnyStorageAccess(String key) {
        // given: 서버가 생성한 이미지 키가 아닌 경로·URL·누락 값
        NoticeImageFiles files = mock(NoticeImageFiles.class);
        NoticeImageStorage storage = new NoticeImageStorage(files);

        // when: 잘못된 키로 사진 조회 또는 삭제를 요청
        // then: 저장소에 전달하지 않고 안전한 실패만 반환
        assertThatThrownBy(() -> storage.read(key)).isInstanceOf(NoticeNotFoundException.class);
        assertThatThrownBy(() -> storage.delete(key)).isInstanceOf(IllegalStateException.class).hasNoCause();
        verifyNoInteractions(files);
    }

    private NoticeImageStorage storage() {
        return new NoticeImageStorage(new LocalNoticeImageFiles(temporaryDirectory.resolve("images").toString()));
    }

    private static void assertInvalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(NoticeValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(INVALID_IMAGES));
    }

    private static byte[] orientationExif(int orientation) {
        return ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
                .put(new byte[]{'E', 'x', 'i', 'f', 0, 0, 'I', 'I'})
                .putShort((short) 42).putInt(8)
                .putShort((short) 1)
                .putShort((short) 0x0112).putShort((short) 3).putInt(1)
                .putShort((short) orientation).putShort((short) 0).putInt(0)
                .array();
    }

    private static byte[] addExif(byte[] jpeg, byte[] exif) throws Exception {
        int insertion = 2;
        if (Byte.toUnsignedInt(jpeg[2]) == 0xff && Byte.toUnsignedInt(jpeg[3]) == 0xe0) {
            insertion = 4 + Byte.toUnsignedInt(jpeg[4]) * 256 + Byte.toUnsignedInt(jpeg[5]);
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(jpeg, 0, insertion);
        output.write(new byte[]{(byte) 0xff, (byte) 0xe1,
                (byte) ((exif.length + 2) >>> 8), (byte) (exif.length + 2)});
        output.write(exif);
        output.write(jpeg, insertion, jpeg.length - insertion);
        return output.toByteArray();
    }

    private static byte[] image(String format, int width, int height, Color color) throws Exception {
        BufferedImage image = new BufferedImage(width, height,
                format.equals("png") ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(color);
        graphics.fillRect(0, 0, width, height);
        graphics.dispose();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertThat(ImageIO.write(image, format, output)).isTrue();
        image.flush();
        return output.toByteArray();
    }
}
