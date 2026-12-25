package cn.qwaecd.publisher.core;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SignatureException;
import java.time.Duration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/// 仅在 verify --remote 时使用。不跟随重定向，不携带凭据，不向产物目录写文件。
@NotNullByDefault
final class RemoteVerification {
    /// 不共享平台客户端、认证或 Cookie。
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    /// 响应头返回后仍对流式读取设置截止时间。
    private final ScheduledExecutorService timeouts = Executors.newSingleThreadScheduledExecutor();

    /// 一次检查独占定时器。
    private RemoteVerification() {
    }

    /// 线上两份元数据必须与本地已验签字节完全一致，再完整下载所有引用对象。
    static int check(String url, SignedManifest manifest) throws IOException, InterruptedException, GeneralSecurityException {
        return check(url, manifest, false);
    }

    /// 发布仅复验自托管内容，独立校验还包括外部平台。
    static int check(String url, SignedManifest manifest, boolean hostedOnly) throws IOException, InterruptedException, GeneralSecurityException {
        var remote = new RemoteVerification();
        try {
            URI base = URI.create(url);
            remote.fetch(base.resolve("manifest.json"), manifest.raw().length, SignedManifest.digest(manifest.raw()));
            remote.fetch(base.resolve("manifest.json.sig"), manifest.signature().length, SignedManifest.digest(manifest.signature()));
            var checked = new HashSet<String>();
            for (var item : manifest.json().getAsJsonArray("files")) {
                var file = item.getAsJsonObject();
                if (hostedOnly && !SnapshotChecks.local(file))
                    continue;
                String hash = file.get("sha256").getAsString();
                for (var link : file.getAsJsonArray("sources")) {
                    URI uri = base.resolve(link.getAsJsonObject().get("url").getAsString());
                    if (checked.add(hash + " " + uri))
                        remote.fetch(uri, file.get("size").getAsLong(), hash);
                }
            }
            return checked.size();
        } finally {
            remote.timeouts.shutdownNow();
        }
    }

    /// 状态查询可以独立验证与本地不同的线上版本。
    static SignedManifest metadata(String url, java.util.List<java.security.PublicKey> keys)
            throws IOException, InterruptedException, GeneralSecurityException {
        var remote = new RemoteVerification();
        try {
            var base = URI.create(url);
            return new MetadataPair(remote.bytes(base.resolve("manifest.json"), ManifestV1.LIMIT),
                    remote.bytes(base.resolve("manifest.json.sig"), 64)).verified(keys, url);
        } finally {
            remote.timeouts.shutdownNow();
        }
    }

    /// 有界读取公开元数据，拒绝重定向。
    private byte @Unmodifiable [] bytes(URI uri, int limit) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8)).GET().build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (var stream = response.body()) {
            if (response.statusCode() != 200)
                throw new IOException("HTTP_ERROR");
            var timeout = timeouts.schedule(() -> {
                try {
                    stream.close();
                } catch (IOException ignored) {
                    // 由读取方报告。
                }
            }, 8, TimeUnit.SECONDS);
            try {
                var value = stream.readNBytes(limit + 1);
                if (value.length > limit)
                    throw new IOException("OVERSIZED_METADATA");
                return value;
            } finally {
                timeout.cancel(false);
            }
        }
    }

    /// 每个来源都必须直接返回 200，超长或等长损坏均失败。
    private void fetch(URI uri, long size, String hash) throws IOException, InterruptedException, GeneralSecurityException {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).GET().build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream stream = response.body()) {
            if (response.statusCode() != 200)
                throw new IOException("HTTP_ERROR");
            var timeout = timeouts.schedule(() -> {
                try {
                    stream.close();
                } catch (IOException ignored) {
                    // 读取方负责报告失败。
                }
            }, 60, TimeUnit.SECONDS);
            try {
                var digest = MessageDigest.getInstance("SHA-256");
                byte[] buffer = new byte[65536];
                long remaining = size;
                for (int n; (n = stream.read(buffer)) != -1;) {
                    remaining -= n;
                    if (remaining < 0)
                        throw new SignatureException();
                    digest.update(buffer, 0, n);
                }
                if (remaining != 0 || !hash.equals(HexFormat.of().formatHex(digest.digest())))
                    throw new SignatureException();
            } finally {
                timeout.cancel(false);
            }
        }
    }
}
