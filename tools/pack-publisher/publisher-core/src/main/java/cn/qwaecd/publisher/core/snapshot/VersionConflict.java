package cn.qwaecd.publisher.core.snapshot;

import cn.qwaecd.publisher.core.scan.ScanPaths;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

/// 版本或未完成事务冲突，原因码不携带用户提供的内容。
@NotNullByDefault
public final class VersionConflict extends IOException {
    /// 已核对的可分发相对路径。诊断不得带出工作目录或私有文件名。
    private final @Nullable String path;

    /// 创建可传递给 CLI 的稳定原因码。
    public VersionConflict(String code) {
        this(code, null);
    }

    /// 只允许来自受控扫描或已验签清单的相对路径。
    public VersionConflict(String code, @Nullable String path) {
        super(code);
        this.path = path != null && ScanPaths.valid(path) && !ScanPaths.privateTarget(path) ? path : null;
    }

    /// 用于两个入口的定位提示，与错误码分开传递。
    public @Nullable String path() {
        return path;
    }
}
