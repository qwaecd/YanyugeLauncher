package cn.qwaecd.publisher.core;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// 可丢弃的属性索引和 Mod 描述缓存。文件名仅包含摘要，不记录本机路径。
@NotNullByDefault
public final class ScanCache {
    /// 使用私有 JSON 格式，不包含密钥或文件正文。
    private static final Gson JSON = new Gson();
    /// 私有缓存目录。
    private final Path root;
    /// 仅显式快速构建允许复用摘要。
    private final boolean fast;
    /// 本次属性命中路径。
    private final Set<String> digests = new java.util.HashSet<>();
    /// 本次元数据命中摘要。
    private final Set<String> metadata = new java.util.HashSet<>();

    /// 每次扫描独立收集命中情况。
    public ScanCache(Path root, boolean fast) {
        this.root = root;
        this.fast = fast;
    }

    /// 报告属性索引命中情况。
    public boolean reusedDigest(String name) {
        return digests.contains(name);
    }

    /// 报告元数据命中情况。
    public boolean reusedMetadata(String hash) {
        return metadata.contains(hash);
    }

    /// 按路径建立的文件属性快照。
    @NotNullByDefault
    private record Index(int version, long size, long modified, String hash) {
    }

    /// 记录解析器版本和原始摘要。负结果不持久化，避免临时读取故障污染后续扫描。
    @NotNullByDefault
    private record Metadata(int version, String hash, ModMetadata mod) {
    }

    /// 在快速模式下匹配路径、大小和修改时间。
    @Nullable String lookup(Path file, String name, BasicFileAttributes attrs) {
        if (!fast)
            return null;
        @Nullable Index index = read(index(file), Index.class);
        if (index != null && index.version() == 1 && index.size() == attrs.size()
                && index.modified() == attrs.lastModifiedTime().toMillis()
                && index.hash() != null && index.hash().matches("[0-9a-f]{64}")) {
            digests.add(name);
            return index.hash();
        }
        return null;
    }

    /// 仅在完整计算并确认文件稳定后更新。
    void remember(Path file, BasicFileAttributes attrs, String hash) {
        save(index(file), new Index(1, attrs.size(), attrs.lastModifiedTime().toMillis(), hash));
    }

    /// 同一内容改名或迁移后仍可复用声明。
    @Nullable ModMetadata metadata(Path file, String hash) {
        Path path = root.resolve("metadata").resolve(hash.substring(0, 2)).resolve(hash + ".json");
        @Nullable Metadata cached = read(path, Metadata.class);
        if (cached != null && cached.version() == 1 && hash.equals(cached.hash()) && cached.mod() != null
                && cached.mod().loader() != null && cached.mod().ids() != null && !cached.mod().ids().isEmpty()
                && cached.mod().ids().stream().allMatch(id -> id != null && !id.isBlank())) {
            metadata.add(hash);
            return cached.mod();
        }
        @Nullable ModMetadata parsed = ModMetadata.read(file);
        if (parsed != null)
            save(path, new Metadata(1, hash, parsed));
        return parsed;
    }

    /// 输入根变化不能共用路径属性。
    private Path index(Path file) {
        try {
            String key = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file.toString().getBytes(UTF_8)));
            return root.resolve("attributes").resolve(key.substring(0, 2)).resolve(key + ".json");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /// 无效缓存按未命中处理。
    private static <T> @Nullable T read(Path path, Class<T> type) {
        try {
            var attrs = ScanPaths.check(path);
            return attrs.isRegularFile() && attrs.size() <= 4 * 1024 * 1024
                    ? JSON.fromJson(Files.readString(path), type) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /// 不追随链接，不修改其他类型的目录项。
    private static void save(Path path, Object value) {
        try {
            ScanPaths.createDirectory(path.getParent());
            if (Files.exists(path, NOFOLLOW_LINKS) && !Files.isRegularFile(path, NOFOLLOW_LINKS))
                return;
            Path temp = Files.createTempFile(path.getParent(), "cache-", ".tmp");
            try {
                Files.writeString(temp, JSON.toJson(value));
                Files.move(temp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException ignored) {
            // 只读或占用中的缓存不影响本次解析。
        }
    }
}
