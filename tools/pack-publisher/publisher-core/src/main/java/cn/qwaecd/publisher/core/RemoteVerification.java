package cn.qwaecd.publisher.core;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.*;
import java.nio.channels.UnresolvedAddressException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.time.Duration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static cn.qwaecd.publisher.core.MetadataPair.*;
import static cn.qwaecd.publisher.core.RemoteFailure.*;

/// 独立校验、发布和状态查询共用的匿名 GET。禁止重定向，不落盘。
@NotNullByDefault
final class RemoteVerification {
    /// 不共享平台客户端、认证或 Cookie。
    private final HttpClient client;
    /// 当前命令的连接及读取预算。
    private final RemoteOptions options;
    /// 响应头返回后仍对流式读取设置截止时间。
    private final ScheduledExecutorService timeouts = Executors.newSingleThreadScheduledExecutor();

    /// 显式代理只绑定当前客户端。
    private RemoteVerification(RemoteOptions options) {
        this.options = options;
        var builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(options.connectSeconds()))
                .followRedirects(HttpClient.Redirect.NEVER);
        if (options.proxy() != null)
            builder.proxy(ProxySelector.of(options.proxy()));
        client = builder.build();
    }

    /// 发布仅复验自托管内容，独立校验还包括外部平台。
    static int check(String url, SignedManifest manifest, boolean hostedOnly, RemoteOptions options)
            throws IOException, InterruptedException, GeneralSecurityException {
        var remote = new RemoteVerification(options);
        try {
            URI base = URI.create(url);
            remote.fetch(MANIFEST, base.resolve(MANIFEST), manifest.raw().length, manifest.hash());
            remote.fetch(SIGNATURE, base.resolve(SIGNATURE), manifest.signature().length, SignedManifest.digest(manifest.signature()));
            var checked = new HashSet<String>();
            for (var item : manifest.json().getAsJsonArray("files")) {
                var file = item.getAsJsonObject();
                if (hostedOnly && !SnapshotChecks.local(file))
                    continue;
                String hash = file.get("sha256").getAsString();
                for (var link : file.getAsJsonArray("sources")) {
                    URI uri = base.resolve(link.getAsJsonObject().get("url").getAsString());
                    if (checked.add(hash + " " + uri))
                        remote.fetch(file.get("path").getAsString(), uri, file.get("size").getAsLong(), hash);
                }
            }
            return checked.size();
        } finally {
            remote.timeouts.shutdownNow();
        }
    }

    /// 状态查询可以独立验证与本地不同的线上版本。
    static SignedManifest metadata(String url, List<PublicKey> keys, RemoteOptions options)
            throws IOException, InterruptedException, GeneralSecurityException {
        var remote = new RemoteVerification(options);
        try {
            var base = URI.create(url);
            var pair = new MetadataPair(remote.bytes(base, MANIFEST, ManifestV1.LIMIT), remote.bytes(base, SIGNATURE, 64));
            try {
                return pair.verified(keys, url);
            } catch (GeneralSecurityException e) {
                throw new Mismatch(MANIFEST + " / " + SIGNATURE, "INVALID_METADATA", "清单格式或签名验证失败");
            }
        } finally {
            remote.timeouts.shutdownNow();
        }
    }

    /// 只在受限的读取时段内消费响应流。
    @FunctionalInterface
    @NotNullByDefault
    private interface Reader<T> {
        /// 返回已验证的结果，不保留响应流。
        T read(InputStream stream) throws IOException, GeneralSecurityException;
    }

    /// 等待响应头和读取响应体单独计时，所有网络异常在此处脱敏。
    private <T> T read(String path, URI uri, Reader<T> reader)
            throws IOException, InterruptedException, GeneralSecurityException {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(options.requestSeconds())).GET().build();
        HttpResponse<InputStream> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpConnectTimeoutException e) {
            throw new Unavailable(path, "CONNECT_TIMEOUT", "连接超时（" + options.connectSeconds() + " 秒）");
        } catch (HttpTimeoutException e) {
            throw new Unavailable(path, "REQUEST_TIMEOUT", "等待响应头超时（" + options.requestSeconds() + " 秒）");
        } catch (IOException e) {
            for (@Nullable Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause instanceof UnknownHostException || cause instanceof UnresolvedAddressException)
                    throw new Unavailable(path, "DNS_ERROR", "无法解析来源或代理主机名");
                if (cause instanceof SSLException)
                    throw new Unavailable(path, "TLS_ERROR", "TLS 连接或证书验证失败");
            }
            if (e instanceof ConnectException)
                throw new Unavailable(path, "CONNECT_FAILED", "无法连接来源或代理");
            throw new Unavailable(path, "REQUEST_FAILED", "请求失败，未收到完整响应头");
        }
        try (var stream = response.body()) {
            if (response.statusCode() != 200)
                throw new Unavailable(path, "HTTP_ERROR", "期望 HTTP 200，收到 HTTP " + response.statusCode());
            var expired = new AtomicBoolean();
            var timeout = timeouts.schedule(() -> {
                // 主动关闭流可能表现为异常或提前 EOF，二者都应归因于读取超时。
                expired.set(true);
                try {
                    stream.close();
                } catch (IOException ignored) {
                    // 由读取线程报告。
                }
            }, options.readSeconds(), TimeUnit.SECONDS);
            try {
                return reader.read(stream);
            } finally {
                timeout.cancel(false);
                if (expired.get())
                    throw new Unavailable(path, "READ_TIMEOUT", "读取响应体超时（" + options.readSeconds() + " 秒）");
            }
        } catch (Unavailable e) {
            throw e;
        } catch (IOException e) {
            throw new Unavailable(path, "READ_FAILED", "响应体读取中断");
        }
    }

    /// 状态查询没有预期长度，限制元数据读取上限。
    private byte @Unmodifiable [] bytes(URI base, String path, int limit)
            throws IOException, InterruptedException, GeneralSecurityException {
        return read(path, base.resolve(path), stream -> {
            var value = stream.readNBytes(limit + 1);
            if (value.length > limit)
                throw new Mismatch(path, "SIZE_MISMATCH", "元数据超过 " + limit + " 字节");
            return value;
        });
    }

    /// 对照已验签的长度和摘要，流式复验每个来源。
    private void fetch(String path, URI uri, long size, String hash)
            throws IOException, InterruptedException, GeneralSecurityException {
        read(path, uri, stream -> {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            long received = 0;
            for (int n; (n = stream.read(buffer)) != -1;) {
                received += n;
                if (received > size)
                    throw new Mismatch(path, "SIZE_MISMATCH", "响应体超过预期的 " + size + " 字节");
                digest.update(buffer, 0, n);
            }
            if (received != size)
                throw new Mismatch(path, "SIZE_MISMATCH", "期望 " + size + " 字节，实际 " + received + " 字节");
            if (!hash.equals(HexFormat.of().formatHex(digest.digest())))
                throw new Mismatch(path, "SHA256_MISMATCH", "SHA-256 与已验签快照不符");
            return true;
        });
    }
}
