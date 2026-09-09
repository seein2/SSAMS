package com.ssams.content.application;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

final class LocalNoticeImageFiles implements NoticeImageFiles {

    private final Path directory;

    LocalNoticeImageFiles(String directory) {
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

    @Override
    public void write(String key, byte[] bytes, String contentType, Consumer<String> onCreated) throws IOException {
        Path file = directory.resolve(key);
        boolean created = false;
        try {
            ensureDirectory();
            try (FileChannel channel = FileChannel.open(
                    file,
                    Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
            )) {
                created = true;
                onCreated.accept(key);
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
        } catch (IOException | RuntimeException exception) {
            if (created) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException | RuntimeException ignored) {
                    // Service의 롤백 정리와 삭제 재시도 큐에서 다시 처리한다.
                }
            }
            throw exception;
        }
    }

    @Override
    public InputStream open(String key) throws IOException {
        Path file = directory.resolve(key);
        requireUnchangedDirectory();
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("notice image file is unavailable");
        }
        return Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
    }

    @Override
    public void delete(String key) throws IOException {
        Path file = directory.resolve(key);
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
        requireUnchangedDirectory();
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("notice image deletion failed");
        }
        Files.deleteIfExists(file);
    }

    private void ensureDirectory() throws IOException {
        if (Files.isSymbolicLink(directory)) throw new IOException("notice image directory is invalid");
        Files.createDirectories(directory,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        requireUnchangedDirectory();
    }

    private void requireUnchangedDirectory() throws IOException {
        if (Files.isSymbolicLink(directory)
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                || !directory.toRealPath().equals(directory)) {
            throw new IOException("notice image directory is invalid");
        }
    }

    private static Path resolveExistingParents(Path path) throws IOException {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return path.toRealPath();
        Path parent = path.getParent();
        if (parent == null) throw new IOException("notice image directory is invalid");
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
        ClassLoader loader = LocalNoticeImageFiles.class.getClassLoader();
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
}
