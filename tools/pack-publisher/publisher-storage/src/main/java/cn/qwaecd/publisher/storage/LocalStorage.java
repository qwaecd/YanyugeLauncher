package cn.qwaecd.publisher.storage;

import cn.qwaecd.publisher.core.ScanPaths;
import cn.qwaecd.publisher.core.StorageBackend;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.*;
import java.nio.file.*;

/// 只写指定前缀，在目标文件所在目录进行单文件原子替换。
@NotNullByDefault
public final class LocalStorage implements StorageBackend {
    /// 绝对目标目录。
    private final Path root;

    /// 创建适配器本身不创建目录。
    public LocalStorage(Path directory, String prefix) {
        root = directory.toAbsolutePath().normalize().resolve(StorageBackend.prefix(prefix));
    }

    /// 每次访问重查全部父目录。
    @Override
    public @Nullable Stat stat(String key) throws IOException {
        try {
            var attrs = ScanPaths.check(root.resolve(StorageBackend.checked(key)));
            if (!attrs.isRegularFile())
                throw new IOException("INVALID_OBJECT");
            return new Stat(attrs.size(), null);
        } catch (NoSuchFileException absent) {
            return null;
        }
    }

    /// 禁止跟随链接。
    @Override
    public InputStream read(String key) throws IOException {
        if (stat(key) == null)
            throw new NoSuchFileException(key);
        return Files.newInputStream(root.resolve(key), LinkOption.NOFOLLOW_LINKS);
    }

    /// 并行写入不同对象时串行创建共同父目录。
    @Override
    public void put(String key, Path source, String sha256) throws IOException {
        Path file = root.resolve(StorageBackend.checked(key));
        synchronized (this) {
            ScanPaths.createDirectory(file.getParent());
        }
        stat(key);
        ScanPaths.check(source);
        Path temp = Files.createTempFile(file.getParent(), ".publisher-", ".tmp");
        try {
            try (var stream = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) {
                Files.copy(stream, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /// 不支持原子移动的挂载点会明确失败。
    @Override
    public Capabilities capabilities() {
        return new Capabilities(false, true);
    }

    /// 本地无常驻资源。
    @Override
    public void close() {}
}
