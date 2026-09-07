package com.ssams.content.application;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import static com.ssams.content.application.NoticeValidationException.Reason.IMAGE_STORAGE_FAILED;
import static com.ssams.content.application.NoticeValidationException.Reason.INVALID_IMAGES;

@Component
public class NoticeImageStorage {

    private static final int MAX_IMAGES = 5;
    private static final int MAX_UPLOAD_BYTES = 5 * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 25L * 1024 * 1024;
    private static final long MAX_PIXELS = 20_000_000L;
    private static final int MAX_DIMENSION = 2048;
    private static final int MAX_STORED_BYTES = MAX_DIMENSION * MAX_DIMENSION * 4 + 65536;
    private static final Pattern STORAGE_KEY = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(jpg|png)"
    );

    private final Path directory;

    public NoticeImageStorage(
            @Value("${ssams.notice.images.directory:${user.home}/.ssams/notice-images}")
            String directory
    ) {
        try {
            Path configured = Path.of(directory).toAbsolutePath().normalize();
            if (Files.isSymbolicLink(configured)) {
                throw new IllegalArgumentException("notice image directory is invalid");
            }
            this.directory = resolveExistingParents(configured);
            requirePrivateDirectory(this.directory);
        } catch (IOException | RuntimeException exception) {
            throw new IllegalArgumentException("notice image directory is invalid");
        }
    }

    public List<PreparedImage> prepare(List<byte[]> uploads) {
        if (uploads == null || uploads.size() > MAX_IMAGES) {
            throw new NoticeValidationException(INVALID_IMAGES);
        }
        long totalBytes = 0;
        for (byte[] upload : uploads) {
            if (upload == null || upload.length == 0 || upload.length > MAX_UPLOAD_BYTES) {
                throw new NoticeValidationException(INVALID_IMAGES);
            }
            totalBytes += upload.length;
        }
        if (totalBytes > MAX_TOTAL_BYTES) {
            throw new NoticeValidationException(INVALID_IMAGES);
        }

        List<PreparedImage> prepared = new ArrayList<>(uploads.size());
        for (byte[] upload : uploads) {
            prepared.add(prepareImage(upload));
        }
        return List.copyOf(prepared);
    }

    public String store(PreparedImage image) {
        return store(image, ignored -> { });
    }

    public String store(PreparedImage image, Consumer<String> onCreated) {
        String suffix = switch (image.format()) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            default -> throw new NoticeValidationException(INVALID_IMAGES);
        };
        Path file = directory.resolve(UUID.randomUUID() + suffix);
        boolean created = false;
        try {
            ensureDirectory();
            try (FileChannel channel = FileChannel.open(
                    file,
                    Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                            LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
            )) {
                created = true;
                onCreated.accept(file.getFileName().toString());
                ByteBuffer bytes = ByteBuffer.wrap(image.bytes);
                while (bytes.hasRemaining()) {
                    channel.write(bytes);
                }
                channel.force(true);
            }
            return file.getFileName().toString();
        } catch (IOException | RuntimeException exception) {
            if (created) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException | RuntimeException ignored) {
                    // 저장 키가 공개되기 전에 가능한 부분 파일을 보상 제거한다.
                }
            }
            throw new NoticeValidationException(IMAGE_STORAGE_FAILED);
        }
    }

    public byte[] read(String key) {
        try {
            Path file = filePath(key);
            requireUnchangedDirectory();
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new NoticeNotFoundException();
            }
            try (InputStream stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = stream.readNBytes(MAX_STORED_BYTES + 1);
                if (bytes.length == 0 || bytes.length > MAX_STORED_BYTES) {
                    throw new NoticeNotFoundException();
                }
                return bytes;
            }
        } catch (IOException | RuntimeException exception) {
            throw new NoticeNotFoundException();
        }
    }

    public void delete(String key) {
        try {
            Path file = filePath(key);
            if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            requireUnchangedDirectory();
            if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("notice image deletion failed");
            }
            Files.deleteIfExists(file);
        } catch (IOException | RuntimeException exception) {
            throw new IllegalStateException("notice image deletion failed");
        }
    }

    private static PreparedImage prepareImage(byte[] bytes) {
        try (MemoryCacheImageInputStream input = new MemoryCacheImageInputStream(
                new ByteArrayInputStream(bytes)
        )) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new NoticeValidationException(INVALID_IMAGES);
            }
            ImageReader reader = readers.next();
            try {
                String format = reader.getFormatName();
                boolean png = "png".equalsIgnoreCase(format);
                if (!png && !"jpeg".equalsIgnoreCase(format)) {
                    throw new NoticeValidationException(INVALID_IMAGES);
                }
                int orientation = png ? requireCompletePng(bytes) : jpegOrientation(bytes);
                AtomicBoolean decoderWarning = new AtomicBoolean();
                reader.addIIOReadWarningListener((source, warning) -> decoderWarning.set(true));
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS) {
                    throw new NoticeValidationException(INVALID_IMAGES);
                }
                BufferedImage decoded = reader.read(0);
                if (decoded == null || decoderWarning.get()
                        || decoded.getWidth() != width || decoded.getHeight() != height) {
                    throw new NoticeValidationException(INVALID_IMAGES);
                }
                int orientedWidth = orientation >= 5 ? height : width;
                int orientedHeight = orientation >= 5 ? width : height;
                double scale = Math.min(1.0, (double) MAX_DIMENSION / Math.max(width, height));
                int outputWidth = Math.max(1, (int) Math.round(orientedWidth * scale));
                int outputHeight = Math.max(1, (int) Math.round(orientedHeight * scale));
                BufferedImage normalized = new BufferedImage(
                        outputWidth,
                        outputHeight,
                        png ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB
                );
                Graphics2D graphics = normalized.createGraphics();
                try {
                    graphics.setRenderingHint(
                            RenderingHints.KEY_INTERPOLATION,
                            RenderingHints.VALUE_INTERPOLATION_BICUBIC
                    );
                    graphics.scale((double) outputWidth / orientedWidth,
                            (double) outputHeight / orientedHeight);
                    graphics.transform(orientationTransform(orientation, width, height));
                    graphics.drawImage(decoded, 0, 0, null);
                } finally {
                    graphics.dispose();
                    decoded.flush();
                }
                try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    if (!ImageIO.write(normalized, png ? "png" : "jpeg", output)) {
                        throw new NoticeValidationException(INVALID_IMAGES);
                    }
                    return new PreparedImage(
                            output.toByteArray(),
                            png ? "image/png" : "image/jpeg",
                            outputWidth,
                            outputHeight
                    );
                } finally {
                    normalized.flush();
                }
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException exception) {
            throw new NoticeValidationException(INVALID_IMAGES);
        }
    }

    private static int requireCompletePng(byte[] bytes) {
        int cursor = 8;
        while (cursor <= bytes.length - 12) {
            long length = Integer.toUnsignedLong(ByteBuffer.wrap(bytes).getInt(cursor));
            if (length > bytes.length - cursor - 12) {
                throw new NoticeValidationException(INVALID_IMAGES);
            }
            if (bytes[cursor + 4] == 'I' && bytes[cursor + 5] == 'E'
                    && bytes[cursor + 6] == 'N' && bytes[cursor + 7] == 'D') {
                if (length != 0) throw new NoticeValidationException(INVALID_IMAGES);
                return 1;
            }
            cursor += (int) length + 12;
        }
        throw new NoticeValidationException(INVALID_IMAGES);
    }

    private static int jpegOrientation(byte[] bytes) {
        if (bytes.length < 4 || unsigned(bytes[0]) != 0xff || unsigned(bytes[1]) != 0xd8
                || unsigned(bytes[bytes.length - 2]) != 0xff
                || unsigned(bytes[bytes.length - 1]) != 0xd9) {
            throw new NoticeValidationException(INVALID_IMAGES);
        }
        int orientation = 1;
        boolean hasExif = false;
        int cursor = 2;
        while (cursor < bytes.length - 2) {
            if (unsigned(bytes[cursor++]) != 0xff) throw new NoticeValidationException(INVALID_IMAGES);
            while (cursor < bytes.length && unsigned(bytes[cursor]) == 0xff) cursor++;
            if (cursor >= bytes.length) throw new NoticeValidationException(INVALID_IMAGES);
            int marker = unsigned(bytes[cursor++]);
            if (marker == 0x01) continue;
            if (marker == 0 || marker >= 0xd0 && marker <= 0xd9 || cursor > bytes.length - 2) {
                throw new NoticeValidationException(INVALID_IMAGES);
            }
            int length = unsigned(bytes[cursor]) * 256 + unsigned(bytes[cursor + 1]);
            if (length < 2 || length > bytes.length - cursor - 2) {
                throw new NoticeValidationException(INVALID_IMAGES);
            }
            int payload = cursor + 2;
            if (marker == 0xe1 && length >= 8
                    && bytes[payload] == 'E' && bytes[payload + 1] == 'x'
                    && bytes[payload + 2] == 'i' && bytes[payload + 3] == 'f'
                    && bytes[payload + 4] == 0 && bytes[payload + 5] == 0) {
                if (hasExif) throw new NoticeValidationException(INVALID_IMAGES);
                hasExif = true;
                orientation = exifOrientation(bytes, payload + 6, length - 8);
            }
            if (marker == 0xda) return orientation;
            cursor += length;
        }
        throw new NoticeValidationException(INVALID_IMAGES);
    }

    private static int exifOrientation(byte[] bytes, int offset, int length) {
        if (length < 8) throw new NoticeValidationException(INVALID_IMAGES);
        ByteBuffer tiff = ByteBuffer.wrap(bytes, offset, length).slice();
        if (tiff.get(0) == 'I' && tiff.get(1) == 'I') {
            tiff.order(ByteOrder.LITTLE_ENDIAN);
        } else if (tiff.get(0) == 'M' && tiff.get(1) == 'M') {
            tiff.order(ByteOrder.BIG_ENDIAN);
        } else {
            throw new NoticeValidationException(INVALID_IMAGES);
        }
        if (Short.toUnsignedInt(tiff.getShort(2)) != 42) {
            throw new NoticeValidationException(INVALID_IMAGES);
        }
        long directoryOffset = Integer.toUnsignedLong(tiff.getInt(4));
        if (directoryOffset < 8 || directoryOffset > length - 2) {
            throw new NoticeValidationException(INVALID_IMAGES);
        }
        int count = Short.toUnsignedInt(tiff.getShort((int) directoryOffset));
        if (directoryOffset + 2 + (long) count * 12 + 4 > length) {
            throw new NoticeValidationException(INVALID_IMAGES);
        }
        int orientation = 1;
        boolean found = false;
        for (int index = 0; index < count; index++) {
            int entry = (int) directoryOffset + 2 + index * 12;
            if (Short.toUnsignedInt(tiff.getShort(entry)) != 0x0112) continue;
            if (found || Short.toUnsignedInt(tiff.getShort(entry + 2)) != 3
                    || Integer.toUnsignedLong(tiff.getInt(entry + 4)) != 1) {
                throw new NoticeValidationException(INVALID_IMAGES);
            }
            found = true;
            orientation = Short.toUnsignedInt(tiff.getShort(entry + 8));
            if (orientation < 1 || orientation > 8) throw new NoticeValidationException(INVALID_IMAGES);
        }
        return orientation;
    }

    private static AffineTransform orientationTransform(int orientation, int width, int height) {
        return switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, width, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, width, height);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, height);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, height, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, height, width);
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, width);
            default -> new AffineTransform();
        };
    }

    private static int unsigned(byte value) {
        return Byte.toUnsignedInt(value);
    }

    private void ensureDirectory() throws IOException {
        if (Files.isSymbolicLink(directory)) {
            throw new IOException("notice image directory is invalid");
        }
        Files.createDirectories(
                directory,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
        );
        requireUnchangedDirectory();
    }

    private void requireUnchangedDirectory() throws IOException {
        if (Files.isSymbolicLink(directory)
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                || !directory.toRealPath().equals(directory)) {
            throw new IOException("notice image directory is invalid");
        }
    }

    private Path filePath(String key) {
        if (key == null || !STORAGE_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("notice image key is invalid");
        }
        return directory.resolve(key);
    }

    private static Path resolveExistingParents(Path path) throws IOException {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return path.toRealPath();
        }
        Path parent = path.getParent();
        if (parent == null) {
            throw new IOException("notice image directory is invalid");
        }
        return resolveExistingParents(parent).resolve(path.getFileName());
    }

    private static void requirePrivateDirectory(Path directory) throws IOException {
        Path workingDirectory = Path.of(System.getProperty("user.dir")).toRealPath();
        if (directory.startsWith(workingDirectory) || workingDirectory.startsWith(directory)) {
            throw new IOException("notice image directory must be external");
        }
        for (Path ancestor = directory; ancestor != null; ancestor = ancestor.getParent()) {
            if (Files.exists(ancestor.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("notice image directory must be outside a repository");
            }
        }
        ClassLoader loader = NoticeImageStorage.class.getClassLoader();
        for (String publicRoot : List.of("static", "public", "META-INF/resources")) {
            Enumeration<URL> resources = loader.getResources(publicRoot);
            while (resources.hasMoreElements()) {
                URL resource = resources.nextElement();
                if ("file".equals(resource.getProtocol())) {
                    try {
                        Path publicDirectory = Path.of(resource.toURI()).toRealPath();
                        if (directory.startsWith(publicDirectory) || publicDirectory.startsWith(directory)) {
                            throw new IOException("notice image directory must be private");
                        }
                    } catch (java.net.URISyntaxException exception) {
                        throw new IOException("notice image directory is invalid");
                    }
                }
            }
        }
    }

    public record PreparedImage(byte[] bytes, String format, int width, int height) {
        public PreparedImage {
            bytes = Arrays.copyOf(bytes, bytes.length);
        }

        @Override
        public byte[] bytes() {
            return Arrays.copyOf(bytes, bytes.length);
        }

        @Override
        public String toString() {
            return "PreparedImage{content=[REDACTED], format=" + format
                    + ", width=" + width + ", height=" + height + '}';
        }
    }
}
