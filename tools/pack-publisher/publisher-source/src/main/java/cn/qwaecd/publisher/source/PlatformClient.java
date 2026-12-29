package cn.qwaecd.publisher.source;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import cn.qwaecd.publisher.core.snapshot.PackSource;
import cn.qwaecd.publisher.core.SourceResolver.Attempt;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/// 仅向预设 API 发送摘要。禁用重定向，凭据只随 CurseForge 请求发送。
@NotNullByDefault
final class PlatformClient {
    /// API 客户端，不共享启动器设置。
    private final HttpClient http;
    /// Modrinth API 根。
    private final URI modrinth;
    /// CurseForge API 根。
    private final URI curseforge;
    /// 单次请求和响应体的等待上限。
    private final Duration timeout;

    /// 固定端点，测试在包内注入回环服务。
    PlatformClient(URI modrinth, URI curseforge, Duration timeout) {
        this(modrinth, curseforge, timeout, null);
    }

    /// 代理不改变目标 URI、凭据范围或重定向策略。
    PlatformClient(URI modrinth, URI curseforge, Duration timeout, @Nullable InetSocketAddress proxy) {
        this.modrinth = modrinth;
        this.curseforge = curseforge;
        this.timeout = timeout;
        var builder = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER);
        if (proxy != null)
            builder.proxy(ProxySelector.of(proxy));
        http = builder.build();
    }

    /// 以平台为故障边界，不回显响应或请求头。
    Attempt query(String provider, FileIdentity identity, @Nullable String apiKey)
            throws InterruptedException {
        try {
            boolean mod = provider.equals("modrinth");
            var builder = HttpRequest.newBuilder().timeout(timeout).header("User-Agent", "YanyugeLauncher/pack-publisher");
            if (mod) {
                builder.uri(modrinth.resolve("v2/version_file/" + identity.sha1() + "?algorithm=sha1")).GET();
            } else {
                if (apiKey == null || apiKey.isBlank())
                    return new Attempt(provider, "NO_KEY", false, null);
                builder.uri(curseforge.resolve("v1/fingerprints/432")).header("x-api-key", apiKey)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"fingerprints\":[" + identity.fingerprint() + "]}"));
            }
            var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (var body = response.body()) {
                int status = response.statusCode();
                if (status != 200)
                    return new Attempt(provider, status == 404 ? "MISS" : "HTTP_" + status, false, null);
                // 头部超时不覆盖 InputStream，响应体另设上限并确保超时后关闭。
                var read = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        return body.readNBytes(4 * 1024 * 1024 + 1);
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                });
                byte[] bytes = read.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                if (bytes.length > 4 * 1024 * 1024)
                    throw new IOException();
                var json = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
                @Nullable PackSource match = mod ? modrinth(json, identity) : curseforge(json.getAsJsonObject("data"), identity);
                if (match == null)
                    return new Attempt(provider, "MISS", false, null);
                return new Attempt(provider, "MATCH", false, match);
            }
        } catch (IOException | RuntimeException | ExecutionException | TimeoutException failure) {
            return new Attempt(provider, "UNAVAILABLE", false, null);
        }
    }

    /// 探测不使用平台凭据，缓存命中时同样需要显式探测。
    boolean reachable(PackSource source) throws InterruptedException {
        try {
            var request = HttpRequest.newBuilder(URI.create(source.url())).timeout(timeout)
                    .method("HEAD", HttpRequest.BodyPublishers.noBody()).build();
            int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            return status >= 200 && status < 300;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    /// 同一版本可以有多个文件，必须核对具体文件的长度及可用摘要。
    private static @Nullable PackSource modrinth(JsonObject json, FileIdentity id) {
        for (var item : json.getAsJsonArray("files")) {
            var file = item.getAsJsonObject();
            var hashes = file.getAsJsonObject("hashes");
            if (file.get("size").getAsLong() != id.size() || !hashes.has("sha1")
                    || !id.sha1().equalsIgnoreCase(hashes.get("sha1").getAsString())
                    || hashes.has("sha512") && !id.sha512().equalsIgnoreCase(hashes.get("sha512").getAsString()))
                continue;
            if (file.has("url") && !file.get("url").isJsonNull())
                return new PackSource("modrinth", json.get("project_id").getAsString(),
                        json.get("id").getAsString(), file.get("url").getAsString());
        }
        return null;
    }

    /// 只接受单指纹查询返回的精确记录，不采用候选列表或推导下载地址。
    private static @Nullable PackSource curseforge(JsonObject data, FileIdentity id) {
        for (var item : data.getAsJsonArray("exactMatches")) {
            var file = item.getAsJsonObject().getAsJsonObject("file");
            if (!file.has("downloadUrl") || file.get("downloadUrl").isJsonNull()
                    || file.get("downloadUrl").getAsString().isBlank()
                    || file.get("fileLength").getAsLong() != id.size()
                    || file.has("fileFingerprint") && file.get("fileFingerprint").getAsLong() != id.fingerprint())
                continue;
            boolean valid = true;
            if (file.has("hashes")) {
                for (var element : file.getAsJsonArray("hashes")) {
                    var hash = element.getAsJsonObject();
                    String value = hash.get("value").getAsString();
                    valid &= switch (hash.get("algo").getAsInt()) {
                        case 1 -> id.sha1().equalsIgnoreCase(value);
                        case 2 -> id.md5().equalsIgnoreCase(value);
                        default -> true;
                    };
                }
            }
            if (valid)
                return new PackSource("curseforge", file.get("modId").getAsString(), file.get("id").getAsString(),
                        file.get("downloadUrl").getAsString());
        }
        return null;
    }
}
