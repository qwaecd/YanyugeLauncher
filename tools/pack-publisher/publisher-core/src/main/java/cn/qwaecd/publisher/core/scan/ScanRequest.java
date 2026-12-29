package cn.qwaecd.publisher.core.scan;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/// 扫描输入和策略快照。保护路径由调用方根据项目配置解析为绝对路径。
@NotNullByDefault
public record ScanRequest(Path root, @Unmodifiable List<String> include, @Unmodifiable List<String> exclude,
                          @Unmodifiable List<String> directories, boolean defaultRequired,
                          @Unmodifiable Set<String> optional, @Unmodifiable Set<String> required,
                          @Unmodifiable List<Rule> rules, @Unmodifiable List<String> forceLocal,
                          @Unmodifiable Set<Path> protectedPaths) {
    /// 固定本次扫描参数，避免扫描过程中被调用方改写。
    public ScanRequest {
        root = root.toAbsolutePath().normalize();
        include = List.copyOf(include);
        exclude = List.copyOf(exclude);
        directories = List.copyOf(directories);
        optional = Set.copyOf(optional);
        required = Set.copyOf(required);
        rules = List.copyOf(rules);
        forceLocal = List.copyOf(forceLocal);
        protectedPaths = Set.copyOf(protectedPaths);
    }

    /// 普通文件逐字段覆盖，空字段保留前一条规则的结果。
    @NotNullByDefault
    public record Rule(String match, @Nullable String kind, @Nullable String policy) {
    }
}
