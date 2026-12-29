package cn.qwaecd.publisher.core;

import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.snapshot.ManifestV1;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.*;
import java.nio.file.Path;

/// 仅接受订阅目录下的清单、签名和内容寻址对象。调用方保证单发布者。
@NotNullByDefault
public interface StorageBackend extends AutoCloseable {
    /// 不将 ETag 解释为内容摘要。
    @NotNullByDefault
    record Stat(long size, @Nullable String sha256) {}

    /// 仅在明确不存在时返回空。
    @Nullable Stat stat(String key) throws IOException;

    /// 调用者负责关闭。
    InputStream read(String key) throws IOException;

    /// 从已验证的普通文件写入对象。
    void put(String key, Path source, String sha256) throws IOException;

    /// 后端提供的大文件上传与单对象替换能力。
    @NotNullByDefault
    record Capabilities(boolean multipart, boolean atomicReplace) {}

    /// 不承诺成对原子提交。
    Capabilities capabilities();

    /// 拒绝任意路径、穿越和错误的分片目录。
    static String checked(String key) {
        if (key.equals("manifest.json") || key.equals("manifest.json.sig")
                || key.matches("files/sha256/[0-9a-f]{2}/[0-9a-f]{64}") && key.equals(ManifestV1.object(key.substring(16))))
            return key;
        throw new IllegalArgumentException("INVALID_KEY");
    }

    /// 校验目标相对前缀，非空时统一添加结尾斜杠。
    static String prefix(String value) {
        if (value.isEmpty())
            return "";
        String relative = value.replaceFirst("/$", "");
        if (!ScanPaths.valid(relative) || relative.contains("%"))
            throw new IllegalArgumentException("INVALID_PREFIX");
        return relative + "/";
    }

    /// 释放连接资源。
    @Override
    void close();
}
