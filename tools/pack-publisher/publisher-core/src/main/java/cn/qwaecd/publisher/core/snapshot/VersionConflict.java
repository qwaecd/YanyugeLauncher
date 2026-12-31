package cn.qwaecd.publisher.core.snapshot;

import cn.qwaecd.publisher.core.scan.ScanPaths;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.util.List;

/// 版本或未完成事务冲突，原因码不携带用户提供的内容。
@NotNullByDefault
public final class VersionConflict extends IOException {
    /// 已核对的可分发相对路径。诊断不得带出工作目录或私有文件名。
    private final @Nullable String path;
    /// 仅模组对齐失败时提供，避免将路径和 ID 混入稳定原因码。
    private final @Unmodifiable List<ModConflict> modConflicts;

    /// 一组无法唯一对应的路径。交叉对应时，相关文件不一定声明了同一个 ID。
    @NotNullByDefault
    public record ModConflict(@Unmodifiable List<String> modIds, boolean overlap,
                              @Unmodifiable List<String> local, @Unmodifiable List<String> remote,
                              @Unmodifiable List<String> base) {
        /// 只对外传递模组标识和可分发的相对路径。
        public ModConflict {
            modIds = modIds.stream().map(id -> id.matches("[\\p{L}\\p{N}_.+\\-]{1,256}") ? id : "（异常 ID 已隐藏）").toList();
            local = paths(local);
            remote = paths(remote);
            base = paths(base);
        }

        /// 与单文件诊断使用相同的路径保护。
        private static @Unmodifiable List<String> paths(List<String> paths) {
            return paths.stream().filter(VersionConflict::visible).toList();
        }
    }

    /// 排除绝对路径、非法名称和受保护目录。
    private static boolean visible(String path) {
        return ScanPaths.valid(path) && !ScanPaths.privateTarget(path);
    }

    /// 创建可传递给 CLI 的稳定原因码。
    public VersionConflict(String code) {
        this(code, null);
    }

    /// 只允许来自受控扫描或已验签清单的相对路径。
    public VersionConflict(String code, @Nullable String path) {
        super(code);
        this.path = path != null && visible(path) ? path : null;
        this.modConflicts = List.of();
    }

    /// 固定本轮对齐失败的诊断，不保留原始清单或扫描对象。
    public VersionConflict(List<ModConflict> conflicts) {
        super("SYNC_MOD_CONFLICT");
        this.path = null;
        this.modConflicts = List.copyOf(conflicts);
    }

    /// 供 Web 错误视图展示，不能作为同步选择提交。
    public @Unmodifiable List<ModConflict> modConflicts() {
        return modConflicts;
    }

    /// 用于两个入口的定位提示，与错误码分开传递。
    public @Nullable String path() {
        return path;
    }
}
