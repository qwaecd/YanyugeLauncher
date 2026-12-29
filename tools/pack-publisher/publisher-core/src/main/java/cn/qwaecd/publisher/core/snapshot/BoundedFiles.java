package cn.qwaecd.publisher.core.snapshot;

import cn.qwaecd.publisher.core.scan.ScanPaths;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SignatureException;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// 统一核对路径各级节点和读取上限，拒绝跟随链接。
@NotNullByDefault
public final class BoundedFiles {
    /// 仅提供无状态操作。
    private BoundedFiles() {
    }

    /// 多读一个字节以检测超限，禁止将截断结果交给解析器。
    public static byte @Unmodifiable [] read(Path path, int limit) throws IOException, SignatureException {
        if (!ScanPaths.check(path).isRegularFile())
            throw new SignatureException();
        try (var in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte @Unmodifiable [] data = in.readNBytes(limit + 1);
            if (data.length > limit)
                throw new SignatureException();
            return data;
        }
    }
}
