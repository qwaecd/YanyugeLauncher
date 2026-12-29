package cn.qwaecd.publisher.core;

import cn.qwaecd.publisher.core.snapshot.ManifestV1;
import cn.qwaecd.publisher.core.snapshot.PackKeys;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/// 远端可能处于双文件切换中途。仅允许用已验签的本地事务解释半对状态。
@NotNullByDefault
public record MetadataPair(byte @Nullable @Unmodifiable [] raw, byte @Nullable @Unmodifiable [] signature) {
    /// 清单路径。
    public static final String MANIFEST = "manifest.json";
    /// 签名路径。
    public static final String SIGNATURE = "manifest.json.sig";

    /// 获取原始字节，不在此处解析不可信内容。
    public static MetadataPair read(StorageBackend backend) throws IOException {
        return new MetadataPair(get(backend, MANIFEST, ManifestV1.LIMIT), get(backend, SIGNATURE, 64));
    }

    /// 仅信任明确的缺失，限制响应长度。
    private static byte @Nullable @Unmodifiable [] get(StorageBackend backend, String key, int limit) throws IOException {
        StorageBackend.@Nullable Stat stat = backend.stat(key);
        if (stat == null)
            return null;
        if (stat.size() > limit)
            throw new IOException("OVERSIZED_METADATA");
        try (var stream = backend.read(key)) {
            byte[] bytes = stream.readNBytes(limit + 1);
            if (bytes.length != stat.size())
                throw new IOException("UNSTABLE_METADATA");
            return bytes;
        }
    }

    /// 从可信快照构造。
    public static MetadataPair of(SignedManifest signed) {
        return new MetadataPair(signed.raw(), signed.signature());
    }

    /// 空目录可用于首次发布。
    public boolean absent() {
        return raw == null && signature == null;
    }

    /// 先验签后解析。
    public SignedManifest verified(List<PublicKey> keys, String url) throws GeneralSecurityException {
        if (raw == null || signature == null)
            throw new SignatureException("INCOMPLETE");
        PackKeys.verify(keys, url, raw, signature);
        return new SignedManifest(raw, signature, SignedManifest.parse(raw), SignedManifest.digest(raw));
    }

    /// 比较原始字节而非解析结果。
    public boolean same(MetadataPair other) {
        return Arrays.equals(raw, other.raw) && Arrays.equals(signature, other.signature);
    }

    /// 保存事务证据。
    public void save(Path path) throws IOException {
        Files.createDirectory(path);
        if (raw != null && signature != null) {
            Files.write(path.resolve(MANIFEST), raw);
            Files.write(path.resolve(SIGNATURE), signature);
        }
    }
}
