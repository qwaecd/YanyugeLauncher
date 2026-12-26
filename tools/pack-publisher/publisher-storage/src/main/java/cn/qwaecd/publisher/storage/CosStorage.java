package cn.qwaecd.publisher.storage;

import cn.qwaecd.publisher.core.ScanPaths;
import cn.qwaecd.publisher.core.StorageBackend;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import com.qcloud.cos.*;
import com.qcloud.cos.auth.*;
import com.qcloud.cos.exception.*;
import com.qcloud.cos.http.HttpProtocol;
import com.qcloud.cos.model.*;
import com.qcloud.cos.region.Region;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;

/// 腾讯云官方 SDK 适配器。仅使用指定地域的 HTTPS 端点，所有异常在此处脱敏。
@NotNullByDefault
public final class CosStorage implements StorageBackend {
    /// 对象请求客户端。
    private final COS client;
    /// 含应用编号的桶名。
    private final String bucket;
    /// 规范化相对前缀。
    private final String prefix;
    /// 瞬时故障重试次数。
    private final int retries;
    /// 内容缓存时间。
    private final int maxAge;

    /// 仅解析环境变量名，临时凭据要求同时提供令牌。
    public static CosStorage open(String bucket, String region, String prefix, String idEnv, String keyEnv,
                                  @Nullable String tokenEnv, int connect, int request, int retries, int maxAge)
            throws IOException {
        return open(bucket, region, prefix, idEnv, keyEnv, tokenEnv, connect, request, retries, maxAge, null);
    }

    /// 代理仅传给当前 SDK 实例，COS 请求仍使用 HTTPS。
    public static CosStorage open(String bucket, String region, String prefix, String idEnv, String keyEnv,
                                  @Nullable String tokenEnv, int connect, int request, int retries, int maxAge,
                                  @Nullable InetSocketAddress proxy) throws IOException {
        if (!bucket.matches("[a-z0-9][a-z0-9-]*-[0-9]+") || !region.matches("[a-z]+-[a-z0-9-]+"))
            throw new IllegalArgumentException("INVALID_ENDPOINT");
        StorageBackend.prefix(prefix);
        String id = credential(idEnv);
        String key = credential(keyEnv);
        COSCredentials credentials = tokenEnv == null ? new BasicCOSCredentials(id, key)
                : new BasicSessionCredentials(id, key, credential(tokenEnv));
        var config = new ClientConfig(new Region(region));
        config.setHttpProtocol(HttpProtocol.https);
        if (proxy != null) {
            config.setHttpProxyIp(proxy.getHostString());
            config.setHttpProxyPort(proxy.getPort());
        }
        config.setRedirectsEnabled(false);
        config.setChangeEndpointRetry(false);
        config.setMaxErrorRetry(0);
        config.setConnectionTimeout(Math.multiplyExact(connect, 1000));
        config.setSocketTimeout(Math.multiplyExact(request, 1000));
        config.setRequestTimeout(Math.multiplyExact(request, 1000));
        config.setRequestTimeOutEnable(true);
        return new CosStorage(new COSClient(credentials, config), bucket, prefix, retries, maxAge);
    }

    /// 缺密钥时不发请求。
    private static String credential(String name) throws AccessDeniedException {
        @Nullable String value = System.getenv(name);
        if (value == null || value.isBlank())
            throw new AccessDeniedException("COS");
        return value;
    }

    /// 可注入模拟 SDK 客户端。
    CosStorage(COS client, String bucket, String prefix, int retries, int maxAge) {
        this.client = client;
        this.bucket = bucket;
        this.prefix = StorageBackend.prefix(prefix);
        this.retries = retries;
        this.maxAge = maxAge;
    }

    /// 仅对传输异常、超时、限流和服务端故障退避。
    private <T> T call(Supplier<T> operation) throws IOException {
        for (int attempt = 0; ; attempt++) {
            if (Thread.currentThread().isInterrupted())
                throw new InterruptedIOException();
            try {
                return operation.get();
            } catch (CosServiceException e) {
                int status = e.getStatusCode();
                if (status == 401 || status == 403)
                    throw new AccessDeniedException("COS");
                if (status == 404)
                    throw new NoSuchFileException("COS");
                if (status != 408 && status != 429 && status < 500)
                    throw new IOException("COS_REQUEST");
            } catch (CosClientException e) {
                if (!(e.getCause() instanceof IOException || e.getCause() instanceof java.util.concurrent.TimeoutException))
                    throw new IOException("COS_CLIENT");
            }
            if (attempt >= retries)
                throw new IOException("COS_UNAVAILABLE");
            try {
                Thread.sleep(200L << Math.min(attempt, 4));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
        }
    }

    /// 只接受显式 SHA-256 用户元数据。
    @Override
    public @Nullable Stat stat(String key) throws IOException {
        String path = prefix + StorageBackend.checked(key);
        try {
            var meta = call(() -> client.getObjectMetadata(bucket, path));
            return new Stat(meta.getContentLength(), meta.getUserMetaDataOf("sha256"));
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    /// 不缓存对象到内存。
    @Override
    public InputStream read(String key) throws IOException {
        String path = prefix + StorageBackend.checked(key);
        return call(() -> client.getObject(bucket, path)).getObjectContent();
    }

    /// 小对象直接上传，超过 5 MiB 使用分块。所有对象继承桶权限。
    @Override
    public void put(String key, Path source, String sha256) throws IOException {
        String path = prefix + StorageBackend.checked(key);
        long size = ScanPaths.check(source).size();
        var metadata = new ObjectMetadata();
        metadata.addUserMetadata("sha256", sha256);
        metadata.setContentType(key.equals("manifest.json") ? "application/json" : "application/octet-stream");
        metadata.setCacheControl(key.startsWith("files/") ? "public, max-age=" + maxAge + ", immutable"
                : "no-cache, must-revalidate");
        long partSize = Math.max(5L << 20, (size + 9999) / 10000);
        if (size <= partSize) {
            call(() -> {
                var request = new PutObjectRequest(bucket, path, source.toFile());
                request.setMetadata(metadata);
                return client.putObject(request);
            });
            return;
        }
        String id = call(() -> client.initiateMultipartUpload(
                new InitiateMultipartUploadRequest(bucket, path, metadata))).getUploadId();
        try {
            var tags = new ArrayList<PartETag>();
            for (long offset = 0; offset < size; offset += partSize) {
                long start = offset;
                tags.add(call(() -> client.uploadPart(new UploadPartRequest().withBucketName(bucket)
                        .withKey(path).withUploadId(id).withFile(source.toFile()).withFileOffset(start)
                        .withPartNumber(tags.size() + 1).withPartSize(Math.min(size - start, partSize)))).getPartETag());
            }
            call(() -> client.completeMultipartUpload(new CompleteMultipartUploadRequest(bucket, path, id, tags)));
        } catch (IOException | RuntimeException failure) {
            try {
                client.abortMultipartUpload(new AbortMultipartUploadRequest(bucket, path, id));
            } catch (RuntimeException ignored) {
                // 仅尝试终止本次未完成分块，不删除任何对象。
            }
            throw failure;
        }
    }

    /// 分块完成后对象整体可见，双对象仍需事务。
    @Override
    public Capabilities capabilities() {
        return new Capabilities(true, true);
    }

    /// 释放 SDK 连接池。
    @Override
    public void close() {
        if (client instanceof COSClient sdk)
            sdk.shutdown();
    }
}
