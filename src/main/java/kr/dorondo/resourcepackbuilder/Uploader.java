package kr.dorondo.resourcepackbuilder;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.function.DoubleConsumer;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 폴더를 zip 으로 묶어 GitHub 릴리즈에 올린다(Bukkit 없이 동작).
 * 릴리즈가 없으면 만들고(Latest 표시는 가져가지 않음), 그 릴리즈 안에서 "릴리즈이름-" 으로 시작하는 파일만 바꾼다.
 */
final class Uploader {
    record Result(String url, String sha1, long size) {}

    private static final String API = "https://api.github.com";
    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20)).build();

    /** 내용이 previousSha1 과 같으면 null(올리지 않음). progress 는 0~1. */
    Result publish(String repo, String release, Path folder, String token, String previousSha1, DoubleConsumer progress) throws Exception {
        byte[] zip = zip(folder, f -> progress.accept(0.4 * f));
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(zip));
        if (hash.equals(previousSha1)) return null;

        HttpResponse<String> r = api("GET", "/repos/" + repo + "/releases/tags/" + enc(release), null, token);
        if (r.statusCode() == 404) {
            JsonObject body = new JsonObject();
            body.addProperty("tag_name", release);
            body.addProperty("name", release);
            body.addProperty("make_latest", "false");
            r = api("POST", "/repos/" + repo + "/releases", body.toString(), token);
            if (r.statusCode() != 201) throw new IOException("릴리즈 만들기 실패: HTTP " + r.statusCode() + " " + message(r));
        } else if (r.statusCode() != 200) {
            throw new IOException("릴리즈 확인 실패: HTTP " + r.statusCode() + " " + message(r));
        }
        JsonObject rel = JsonParser.parseString(r.body()).getAsJsonObject();

        String name = release + "-" + hash.substring(0, 10) + ".zip";
        // 같은 내용이 이미 올라가 있으면(다른 서버 폴더에서 올렸거나 state.yml 을 지웠을 때) 그대로 쓴다
        for (JsonElement a : rel.getAsJsonArray("assets")) {
            JsonObject o = a.getAsJsonObject();
            if (o.get("name").getAsString().equals(name) && o.get("size").getAsLong() == zip.length) {
                progress.accept(1);
                return new Result(o.get("browser_download_url").getAsString(), hash, zip.length);
            }
        }
        String uploadUrl = rel.get("upload_url").getAsString().replaceAll("\\{.*}", "") + "?name=" + enc(name);
        // 64KB 씩 보내면서 보낸 만큼 진행도를 올린다
        Iterable<byte[]> pieces = () -> new Iterator<>() {
            int pos;

            public boolean hasNext() { return pos < zip.length; }

            public byte[] next() {
                byte[] b = Arrays.copyOfRange(zip, pos, Math.min(zip.length, pos + 65536));
                pos += b.length;
                progress.accept(0.4 + 0.58 * pos / zip.length);
                return b;
            }
        };
        HttpResponse<String> up = http.send(HttpRequest.newBuilder(URI.create(uploadUrl)).timeout(Duration.ofMinutes(10))
                .header("Authorization", "Bearer " + token).header("Accept", "application/vnd.github+json")
                .header("Content-Type", "application/zip")
                .POST(HttpRequest.BodyPublishers.fromPublisher(HttpRequest.BodyPublishers.ofByteArrays(pieces), zip.length)).build(),
                HttpResponse.BodyHandlers.ofString());
        if (up.statusCode() != 201) throw new IOException("올리기 실패: HTTP " + up.statusCode() + " " + message(up));
        String url = JsonParser.parseString(up.body()).getAsJsonObject().get("browser_download_url").getAsString();

        // 이 릴리즈 안의 옛 파일(같은 이름 앞부분)만 지운다
        for (JsonElement a : rel.getAsJsonArray("assets")) {
            JsonObject o = a.getAsJsonObject();
            String n = o.get("name").getAsString();
            if (n.startsWith(release + "-") && !n.equals(name)) api("DELETE", "/repos/" + repo + "/releases/assets/" + o.get("id").getAsLong(), null, token);
        }
        progress.accept(1);
        return new Result(url, hash, zip.length);
    }

    /**
     * 폴더 → zip. 파일 순서와 시각을 고정해 내용이 같으면 해시도 같다.
     * 이미 압축된 파일(ogg·png 등, 리소스팩 대부분)은 다시 압축해도 안 줄어서 그대로 넣고(빠름), 글자 파일만 압축한다.
     */
    static byte[] zip(Path folder, DoubleConsumer progress) throws IOException {
        List<Path> files;
        try (var walk = Files.walk(folder)) {
            files = walk.filter(Files::isRegularFile).sorted().toList();
        }
        long total = 0, done = 0;
        for (Path f : files) total += Files.size(f);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream((int) Math.min(Integer.MAX_VALUE - 8, total + 65536));
        try (ZipOutputStream z = new ZipOutputStream(bytes)) {
            z.setLevel(Deflater.BEST_SPEED);
            for (Path f : files) {
                byte[] data = Files.readAllBytes(f);
                String name = folder.relativize(f).toString().replace('\\', '/');
                ZipEntry e = new ZipEntry(name);
                e.setTime(1_700_000_000_000L);
                if (stored(name)) {
                    CRC32 crc = new CRC32();
                    crc.update(data);
                    e.setMethod(ZipEntry.STORED);
                    e.setSize(data.length);
                    e.setCompressedSize(data.length);
                    e.setCrc(crc.getValue());
                }
                z.putNextEntry(e);
                z.write(data);
                z.closeEntry();
                done += data.length;
                progress.accept(total == 0 ? 1 : (double) done / total);
            }
        }
        return bytes.toByteArray();
    }

    private static boolean stored(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".ogg") || n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".zip") || n.endsWith(".mp3") || n.endsWith(".webp");
    }

    private HttpResponse<String> api(String method, String path, String json, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(API + path)).timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + token).header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28");
        b.method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        if (json != null) b.header("Content-Type", "application/json");
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String message(HttpResponse<String> r) {
        try {
            return JsonParser.parseString(r.body()).getAsJsonObject().get("message").getAsString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"); }
}
