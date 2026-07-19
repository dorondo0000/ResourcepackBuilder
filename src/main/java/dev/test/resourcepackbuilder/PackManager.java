package dev.test.resourcepackbuilder;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class PackManager {
    public record BuildResult(String name, Path zip, String sha1, long size) {}

    private final Path sources;
    private final Path builds;
    private final MetadataStore metadata;
    private final Set<String> running = ConcurrentHashMap.newKeySet();

    public PackManager(Path sources, Path builds, MetadataStore metadata) throws IOException {
        this.sources = sources;
        this.builds = builds;
        this.metadata = metadata;
        Files.createDirectories(sources);
        Files.createDirectories(builds);
    }

    public static boolean validName(String name) {
        return name != null && name.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    }

    public List<String> listPacks() throws IOException {
        List<String> names = new ArrayList<>();
        try (var stream = Files.list(sources)) {
            stream.filter(Files::isDirectory)
                .map(path -> path.getFileName().toString())
                .filter(PackManager::validName)
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .forEach(names::add);
        }
        return names;
    }

    public Path source(String name) { return sources.resolve(name); }
    public Path build(String name) { return builds.resolve(name + ".zip"); }
    public boolean exists(String name) { return validName(name) && Files.isDirectory(source(name)); }
    public boolean isRunning(String name) { return running.contains(name.toLowerCase(Locale.ROOT)); }

    public BuildResult buildPack(String name) throws IOException {
        if (!validName(name)) throw new IOException("잘못된 팩 이름입니다: " + name);
        Path source = source(name);
        if (!Files.isDirectory(source)) throw new IOException("리소스팩 폴더가 없습니다: " + source);
        String key = name.toLowerCase(Locale.ROOT);
        if (!running.add(key)) throw new IOException("이미 빌드 또는 업로드 중입니다: " + name);
        Path output = build(name);
        Path temporary = builds.resolve(name + ".zip.tmp");
        try {
            List<Path> paths;
            try (var stream = Files.walk(source)) {
                paths = stream.filter(path -> !path.equals(source))
                    .sorted(Comparator.comparing(path -> source.relativize(path).toString()))
                    .toList();
            }
            try (OutputStream fileOut = new BufferedOutputStream(Files.newOutputStream(temporary));
                 ZipOutputStream zip = new ZipOutputStream(fileOut)) {
                byte[] buffer = new byte[64 * 1024];
                for (Path path : paths) {
                    String entryName = source.relativize(path).toString().replace('\\', '/');
                    if (Files.isDirectory(path)) {
                        if (!entryName.endsWith("/")) entryName += "/";
                        ZipEntry entry = new ZipEntry(entryName);
                        zip.putNextEntry(entry);
                        zip.closeEntry();
                        continue;
                    }
                    if (!Files.isRegularFile(path)) continue;
                    ZipEntry entry = new ZipEntry(entryName);
                    FileTime modified = Files.getLastModifiedTime(path);
                    entry.setLastModifiedTime(modified);
                    zip.putNextEntry(entry);
                    try (InputStream in = new BufferedInputStream(Files.newInputStream(path))) {
                        int read;
                        while ((read = in.read(buffer)) >= 0) {
                            if (read > 0) zip.write(buffer, 0, read);
                        }
                    }
                    zip.closeEntry();
                }
            }
            try {
                Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING);
            }
            String sha1 = sha1(output);
            long size = Files.size(output);
            PackMetadata data = metadata.getOrCreate(name);
            data.sha1(sha1);
            data.size(size);
            data.builtAt(System.currentTimeMillis());
            metadata.save();
            return new BuildResult(name, output, sha1, size);
        } finally {
            Files.deleteIfExists(temporary);
            running.remove(key);
        }
    }

    public void lock(String name) throws IOException {
        if (!running.add(name.toLowerCase(Locale.ROOT))) {
            throw new IOException("이미 빌드 또는 업로드 중입니다: " + name);
        }
    }

    public void unlock(String name) {
        running.remove(name.toLowerCase(Locale.ROOT));
    }

    public static String sha1(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            try (InputStream in = new BufferedInputStream(Files.newInputStream(path))) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    if (read > 0) digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-1 is unavailable", impossible);
        }
    }
}
