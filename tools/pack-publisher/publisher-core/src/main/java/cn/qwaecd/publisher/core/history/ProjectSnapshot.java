package cn.qwaecd.publisher.core.history;

import cn.qwaecd.publisher.core.scan.ScanPaths;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.*;

/// 只在本机保留的构建选择。实际文件、来源和安装策略以对应版本的已验签清单为准。
@NotNullByDefault
public record ProjectSnapshot(@Unmodifiable Map<String, String> defaults, @Unmodifiable Set<String> omitted,
                              @Unmodifiable Map<String, Policy> policies) {
    /// 纯核心调用者未指定配置覆盖时保持原有扫描语义。
    public static final ProjectSnapshot EMPTY = new ProjectSnapshot(Map.of(), Set.of(), Map.of());

    /// 选择本地文件时也保留当时生效的安装方式。它可能来自更早的同步，和原始 TOML 不同。
    @NotNullByDefault
    public record Policy(String kind, String policy, @Nullable @Unmodifiable List<String> modIds, @Nullable Boolean required) {
        /// 不从工作记录中接受模式、来源或任意配置值。
        public Policy {
            if (!kind.matches("mod|config|resourcepack|shaderpack|script|other") || !policy.matches("managed|preserve|once")
                    || kind.equals("mod") != (required != null) || (modIds == null) != (required == null))
                throw new IllegalArgumentException("INVALID_SETTINGS");
            if (modIds != null) {
                modIds = List.copyOf(modIds);
                if (modIds.isEmpty() || modIds.stream().anyMatch(String::isBlank) || !policy.equals("managed"))
                    throw new IllegalArgumentException("INVALID_SETTINGS");
            }
        }
    }

    /// 配置只保留受限字段的摘要，绝不写入配置原文、凭据或私钥路径。
    public ProjectSnapshot {
        defaults = Map.copyOf(defaults);
        omitted = Set.copyOf(omitted);
        policies = Map.copyOf(policies);
        for (var entry : defaults.entrySet())
            if (!Set.of("loader", "version", "name", "notes", "mods", "rules", "sources").contains(entry.getKey())
                    || !entry.getValue().matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("INVALID_SETTINGS");
        for (var group : List.of(omitted, policies.keySet()))
            for (String path : group)
                if (!ScanPaths.valid(path) || ScanPaths.privateTarget(path))
                    throw new IllegalArgumentException("INVALID_SETTINGS");
    }
}
