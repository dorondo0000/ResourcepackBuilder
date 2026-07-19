package dev.test.resourcepackbuilder;

import org.bukkit.configuration.file.FileConfiguration;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Locale;

public final class DropboxUploader {
    public record UploadResult(String path, String sharedUrl) {}

    private static final long SIMPLE_UPLOAD_LIMIT = 150L * 1024L * 1024L;
    private final ResourcepackBuilderPlugin plugin;
    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(20))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();
    private volatile String cachedToken;
    private volatile long tokenExpiresAt;

    public DropboxUploader(ResourcepackBuilderPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("dropbox.enabled", false);
    }

    public UploadResult upload(String packName, Path zip) throws IOException, InterruptedException {
        if (!enabled()) throw new IOException("config.yml에서 dropbox.enabled가 꺼져 있습니다.");
        if (!Files.isRegularFile(zip)) throw new IOException("먼저 팩을 빌드해야 합니다: " + packName);
        String token = accessToken();
        String folder = plugin.getConfig().getString("dropbox.destination-folder", "/resourcepacks");
        if (folder == null || folder.isBlank() || folder.equals("/")) folder = "";
        if (!folder.isEmpty() && !folder.startsWith("/")) folder = "/" + folder;
        while (folder.endsWith("/")) folder = folder.substring(0, folder.length() - 1);
        String destination = folder + "/" + packName + ".zip";

        if (Files.size(zip) <= SIMPLE_UPLOAD_LIMIT) {
            simpleUpload(token, destination, zip);
        } else {
            sessionUpload(token, destination, zip);
        }
        String url = getOrCreateSharedLink(token, destination);
        return new UploadResult(destination, directDownloadUrl(url));
    }

    private String accessToken() throws IOException, InterruptedException {
        FileConfiguration config = plugin.getConfig();
        String staticToken = trim(config.getString("dropbox.access-token", ""));
        if (!staticToken.isEmpty()) return staticToken;
        if (cachedToken != null && System.currentTimeMillis() < tokenExpiresAt) return cachedToken;

        String appKey = trim(config.getString("dropbox.app-key", ""));
        String appSecret = trim(config.getString("dropbox.app-secret", ""));
        String refreshToken = trim(config.getString("dropbox.refresh-token", ""));
        if (appKey.isEmpty() || appSecret.isEmpty() || refreshToken.isEmpty()) {
            throw new IOException("Dropbox app-key, app-secret, refresh-token 또는 access-token을 설정하세요.");
        }
        String body = "grant_type=refresh_token&refresh_token=" + encode(refreshToken)
            + "&client_id=" + encode(appKey) + "&client_secret=" + encode(appSecret);
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.dropboxapi.com/oauth2/token"))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        requireSuccess(response, "Dropbox 토큰 갱신");
        String token = jsonString(response.body(), "access_token");
        long expiresIn = jsonLong(response.body(), "expires_in", 14400);
        if (token.isEmpty()) throw new IOException("Dropbox 응답에 access_token이 없습니다.");
        cachedToken = token;
        tokenExpiresAt = System.currentTimeMillis() + Math.max(60, expiresIn - 120) * 1000L;
        return token;
    }

    private void simpleUpload(String token, String destination, Path zip) throws IOException, InterruptedException {
        String argument = commitArgument(destination);
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://content.dropboxapi.com/2/files/upload"))
            .timeout(Duration.ofMinutes(15))
            .header("Authorization", "Bearer " + token)
            .header("Dropbox-API-Arg", argument)
            .header("Content-Type", "application/octet-stream")
            .POST(HttpRequest.BodyPublishers.ofFile(zip))
            .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        requireSuccess(response, "Dropbox 업로드");
    }

    private void sessionUpload(String token, String destination, Path zip) throws IOException, InterruptedException {
        int configured = plugin.getConfig().getInt("dropbox.chunk-size-mib", 8);
        int chunkSize = Math.max(4, Math.min(128, configured)) * 1024 * 1024;
        HttpRequest start = HttpRequest.newBuilder(URI.create("https://content.dropboxapi.com/2/files/upload_session/start"))
            .timeout(Duration.ofMinutes(2))
            .header("Authorization", "Bearer " + token)
            .header("Dropbox-API-Arg", "{\"close\":false}")
            .header("Content-Type", "application/octet-stream")
            .POST(HttpRequest.BodyPublishers.noBody())
            .build();
        HttpResponse<String> startResponse = client.send(start, HttpResponse.BodyHandlers.ofString());
        requireSuccess(startResponse, "Dropbox 분할 업로드 시작");
        String sessionId = jsonString(startResponse.body(), "session_id");
        if (sessionId.isEmpty()) throw new IOException("Dropbox 응답에 session_id가 없습니다.");

        long fileSize = Files.size(zip);
        long offset = 0;
        try (FileChannel channel = FileChannel.open(zip, StandardOpenOption.READ)) {
            while (offset < fileSize) {
                int length = (int) Math.min(chunkSize, fileSize - offset);
                byte[] bytes = new byte[length];
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    if (channel.read(buffer) < 0) throw new IOException("ZIP을 읽는 중 예상치 못한 EOF가 발생했습니다.");
                }
                boolean last = offset + length >= fileSize;
                String endpoint;
                String argument;
                if (last) {
                    endpoint = "https://content.dropboxapi.com/2/files/upload_session/finish";
                    argument = "{\"cursor\":{\"session_id\":\"" + jsonEscape(sessionId)
                        + "\",\"offset\":" + offset + "},\"commit\":" + commitArgument(destination) + "}";
                } else {
                    endpoint = "https://content.dropboxapi.com/2/files/upload_session/append_v2";
                    argument = "{\"cursor\":{\"session_id\":\"" + jsonEscape(sessionId)
                        + "\",\"offset\":" + offset + "},\"close\":false}";
                }
                HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofMinutes(10))
                    .header("Authorization", "Bearer " + token)
                    .header("Dropbox-API-Arg", argument)
                    .header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
                    .build();
                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                requireSuccess(response, last ? "Dropbox 분할 업로드 완료" : "Dropbox 분할 업로드");
                offset += length;
            }
        }
    }

    private String getOrCreateSharedLink(String token, String path) throws IOException, InterruptedException {
        String body = "{\"path\":\"" + jsonEscape(path) + "\"}";
        HttpResponse<String> created = apiPost(token,
            "https://api.dropboxapi.com/2/sharing/create_shared_link_with_settings", body);
        if (created.statusCode() >= 200 && created.statusCode() < 300) {
            String url = jsonString(created.body(), "url");
            if (!url.isEmpty()) return url;
        } else if (created.statusCode() != 409) {
            throw apiError("Dropbox 공유 링크 생성", created);
        }

        HttpResponse<String> listed = apiPost(token,
            "https://api.dropboxapi.com/2/sharing/list_shared_links",
            "{\"path\":\"" + jsonEscape(path) + "\",\"direct_only\":true}");
        requireSuccess(listed, "Dropbox 공유 링크 조회");
        String url = jsonString(listed.body(), "url");
        if (url.isEmpty()) throw new IOException("Dropbox 공유 링크를 찾지 못했습니다. sharing.read/write 권한을 확인하세요.");
        return url;
    }

    private HttpResponse<String> apiPost(String token, String uri, String body) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(uri))
            .timeout(Duration.ofSeconds(60))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static String commitArgument(String path) {
        return "{\"path\":\"" + jsonEscape(path)
            + "\",\"mode\":\"overwrite\",\"autorename\":false,\"mute\":true,\"strict_conflict\":false}";
    }

    public static String directDownloadUrl(String url) {
        int fragmentAt = url.indexOf('#');
        if (fragmentAt >= 0) url = url.substring(0, fragmentAt);
        int queryAt = url.indexOf('?');
        String base = queryAt >= 0 ? url.substring(0, queryAt) : url;
        String query = queryAt >= 0 ? url.substring(queryAt + 1) : "";
        StringBuilder normalized = new StringBuilder();
        for (String part : query.split("&")) {
            if (part.isBlank() || part.startsWith("dl=") || part.startsWith("t=")) continue;
            if (!normalized.isEmpty()) normalized.append('&');
            normalized.append(part);
        }
        if (!normalized.isEmpty()) normalized.append('&');
        normalized.append("dl=1");
        return base + "?" + normalized;
    }

    private static void requireSuccess(HttpResponse<String> response, String action) throws IOException {
        if (response.statusCode() < 200 || response.statusCode() >= 300) throw apiError(action, response);
    }

    private static IOException apiError(String action, HttpResponse<String> response) {
        String body = response.body() == null ? "" : response.body();
        if (body.length() > 600) body = body.substring(0, 600) + "...";
        return new IOException(action + " 실패 (HTTP " + response.statusCode() + "): " + body);
    }

    private static String jsonString(String json, String key) {
        String marker = "\"" + key + "\"";
        int keyAt = json.indexOf(marker);
        if (keyAt < 0) return "";
        int colon = json.indexOf(':', keyAt + marker.length());
        if (colon < 0) return "";
        int quote = json.indexOf('"', colon + 1);
        if (quote < 0) return "";
        StringBuilder value = new StringBuilder();
        boolean escaped = false;
        for (int i = quote + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (escaped) {
                switch (c) {
                    case 'n' -> value.append('\n');
                    case 'r' -> value.append('\r');
                    case 't' -> value.append('\t');
                    default -> value.append(c);
                }
                escaped = false;
            } else if (c == '\\') {
                escaped = true;
            } else if (c == '"') {
                return value.toString();
            } else {
                value.append(c);
            }
        }
        return "";
    }

    private static long jsonLong(String json, String key, long fallback) {
        String marker = "\"" + key + "\"";
        int keyAt = json.indexOf(marker);
        if (keyAt < 0) return fallback;
        int colon = json.indexOf(':', keyAt + marker.length());
        if (colon < 0) return fallback;
        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) start++;
        int end = start;
        while (end < json.length() && Character.isDigit(json.charAt(end))) end++;
        try { return Long.parseLong(json.substring(start, end)); }
        catch (RuntimeException ignored) { return fallback; }
    }

    private static String jsonEscape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
