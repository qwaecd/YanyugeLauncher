package cn.qwaecd.publisher.core;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.List;

/// 相对路径有序的扫描结果。警告和阻塞项使用稳定原因码，展示由调用方负责。
@NotNullByDefault
public record ScanResult(@Unmodifiable List<Entry> files, @Unmodifiable List<String> warnings,
                         @Unmodifiable List<String> errors) {
    /// 固定扫描结果。
    public ScanResult {
        files = List.copyOf(files);
        warnings = List.copyOf(warnings);
        errors = List.copyOf(errors);
    }

    /// 候选、排除或阻塞项。仅已识别的 Mod 设置 modIds 和 required。
    @NotNullByDefault
    public record Entry(String path, String status, String reason, @Nullable String kind, @Nullable String policy,
                        @Nullable Long size, @Nullable String sha256, @Nullable @Unmodifiable List<String> modIds,
                        @Nullable Boolean required, @Nullable String loader) {
        /// 固定顶层 ID 列表。
        public Entry {
            if (modIds != null)
                modIds = List.copyOf(modIds);
        }
    }
}
