package cn.qwaecd.publisher.storage;

import cn.qwaecd.publisher.core.StorageBackend;

import org.jetbrains.annotations.NotNullByDefault;

import com.qcloud.cos.COS;
import com.qcloud.cos.auth.BasicCOSCredentials;
import com.qcloud.cos.auth.BasicSessionCredentials;
import com.qcloud.cos.exception.CosServiceException;
import com.qcloud.cos.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/// 两种适配器的路径约束及模拟 COS 请求契约。
@NotNullByDefault
class StorageTest {
    /// 临时普通文件。
    @TempDir
    Path temp;

    /// 使用合成值验证 SDK 凭据类型和令牌传递，不建立远端连接。
    @Test
    void credentialSources() throws Exception {
        String id = java.util.UUID.randomUUID().toString();
        String key = java.util.UUID.randomUUID().toString();
        String token = java.util.UUID.randomUUID().toString();
        var direct = new CosStorage.Credentials(id, key, null, false);
        var permanent = assertInstanceOf(BasicCOSCredentials.class, direct.resolve());
        assertEquals(id, permanent.getCOSAccessKeyId());
        assertEquals(key, permanent.getCOSSecretKey());
        var temporary = new CosStorage.Credentials(id, key, token, false);
        var session = assertInstanceOf(BasicSessionCredentials.class, temporary.resolve());
        assertEquals(id, session.getCOSAccessKeyId());
        assertEquals(key, session.getCOSSecretKey());
        assertEquals(token, session.getSessionToken());
        var missing = new CosStorage.Credentials("UNSET_" + id.replace("-", ""), "UNSET_KEY", null, true);
        assertThrows(AccessDeniedException.class, missing::resolve);
        assertEquals("Credentials[***]", direct.toString());
        assertEquals(direct.toString(), temporary.toString());
        assertEquals(direct.toString(), missing.toString());
    }

    /// 模拟首次限流、后续命中、拒绝访问，验证无隐式 ACL 和分块边界。
    @Test
    void contract() throws Exception {
        var calls = new AtomicInteger();
        var parts = new AtomicInteger();
        String hash = "a".repeat(64);
        String key = "files/sha256/aa/" + hash;
        var sdk = (COS) Proxy.newProxyInstance(COS.class.getClassLoader(), new Class<?>[]{COS.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getObjectMetadata" -> {
                        assertEquals("bucket", args[0]);
                        assertEquals("main/" + key, args[1]);
                        int n = calls.incrementAndGet();
                        if (n != 2) {
                            var error = new CosServiceException("sensitive");
                            error.setStatusCode(n == 1 ? 429 : 403);
                            throw error;
                        }
                        var metadata = new ObjectMetadata();
                        metadata.setContentLength(3);
                        metadata.addUserMetadata("sha256", hash);
                        yield metadata;
                    }
                    case "putObject" -> {
                        var request = (PutObjectRequest) args[0];
                        assertEquals("main/" + key, request.getKey());
                        assertNull(request.getCannedAcl());
                        assertEquals("public, max-age=42, immutable", request.getMetadata().getCacheControl());
                        assertEquals(hash, request.getMetadata().getUserMetaDataOf("sha256"));
                        yield new PutObjectResult();
                    }
                    case "initiateMultipartUpload" -> {
                        var request = (InitiateMultipartUploadRequest) args[0];
                        assertEquals("main/" + key, request.getKey());
                        assertEquals(hash, request.getObjectMetadata().getUserMetaDataOf("sha256"));
                        var result = new InitiateMultipartUploadResult();
                        result.setUploadId("upload");
                        yield result;
                    }
                    case "uploadPart" -> {
                        var part = (UploadPartRequest) args[0];
                        assertEquals(parts.getAndIncrement() * (5L << 20), part.getFileOffset());
                        assertEquals(part.getPartNumber() == 1 ? 5 << 20 : 1 << 20, part.getPartSize());
                        var result = new UploadPartResult();
                        result.setPartNumber(part.getPartNumber());
                        result.setETag("part");
                        yield result;
                    }
                    case "completeMultipartUpload" -> {
                        assertEquals(2, ((CompleteMultipartUploadRequest) args[0]).getPartETags().size());
                        yield new CompleteMultipartUploadResult();
                    }
                    default -> throw new AssertionError(method.getName());
                });
        Path file = Files.writeString(temp.resolve("object"), "abc");
        try (var cos = new CosStorage(sdk, "bucket", "main", 2, 42);
             var local = new LocalStorage(temp, "main/")) {
            assertThrows(IllegalArgumentException.class, () -> new LocalStorage(temp, "../"));
            for (StorageBackend store : java.util.List.of(local, cos)) {
                assertThrows(IllegalArgumentException.class, () -> store.stat("../manifest.json"));
                assertThrows(IllegalArgumentException.class, () -> store.put("unlisted", file, hash));
                store.put(key, file, hash);
                assertEquals(3, java.util.Objects.requireNonNull(store.stat(key)).size());
            }
            assertEquals("abc", Files.readString(temp.resolve("main").resolve(key)));
            assertTrue(cos.capabilities().multipart());
            assertFalse(local.capabilities().multipart());
            assertThrows(AccessDeniedException.class, () -> cos.stat(key));
            assertEquals(3, calls.get());
            Files.write(file, new byte[6 << 20]);
            cos.put(key, file, hash);
            assertEquals(2, parts.get());
        }
    }
}
