package cn.qwaecd.publisher.core.scan;

import org.jetbrains.annotations.NotNullByDefault;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;

/// 交接包的文件格式标记。扫描无需加载归档读写和发布历史逻辑。
@NotNullByDefault
public final class ArchiveMarker {
    /// 仅提供无状态操作。
    private ArchiveMarker() {
    }

    /// 外层和加密层共用尾标记，扫描器无需口令即可拦截改名后的文件。
    public static final String MARKER = "Yanyuge-Pack-Handoff/v1";

    /// 只保留旧归档的扫描保护，不再提供旧格式读写命令。
    private static final String LEGACY = "Yanyuge-Pack-Keys/v1";

    /// 读取 ZIP 注释所在的文件尾部，扫描阶段不解析任意 ZIP 目录。
    public static boolean marked(Path file, long size) throws IOException {
        if (size < LEGACY.length())
            return false;
        var buffer = ByteBuffer.allocate((int) Math.min(size, MARKER.length()));
        try (var input = Files.newByteChannel(file, READ, NOFOLLOW_LINKS)) {
            input.position(size - buffer.capacity());
            while (buffer.hasRemaining()) {
                if (input.read(buffer) < 0)
                    throw new IOException("CHANGED");
            }
        }
        String tail = new String(buffer.array(), US_ASCII);
        return tail.equals(MARKER) || tail.endsWith(LEGACY);
    }
}
