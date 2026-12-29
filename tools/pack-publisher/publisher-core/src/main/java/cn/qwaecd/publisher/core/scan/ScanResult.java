package cn.qwaecd.publisher.core.scan;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.List;

/// 相对路径有序的扫描结果。警告和阻塞项使用稳定原因码，展示由调用方负责。
@NotNullByDefault
public record ScanResult(@Unmodifiable List<Entry> files, @Unmodifiable List<ScanDiagnostic> warnings,
                         @Unmodifiable List<ScanDiagnostic> errors) {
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

        /// 比较扫描可观察的文件及分发策略，不把来源匹配当作输入文件变动。
        public boolean matches(JsonObject file) {
            return file.get("path").getAsString().equals(path)
                    && file.get("sha256").getAsString().equals(sha256) && samePolicy(file);
        }

        /// 本地只改动内容时，仍要沿用上次明确选定的分发策略。
        public boolean samePolicy(JsonObject file) {
            return file.get("kind").getAsString().equals(kind)
                    && file.get("policy").getAsString().equals(policy)
                    && sameModIds(file) && (required == null ? !file.has("required") : file.has("required")
                    && file.get("required").getAsBoolean() == required);
        }

        /// 模组身份必须由当前输入的真实文件解析得到，不能通过采用团队的分发设置伪造。
        public boolean sameModIds(JsonObject file) {
            return modIds == null ? !file.has("modIds") : file.has("modIds")
                    && file.getAsJsonArray("modIds").asList().stream().map(id -> id.getAsString()).toList().equals(modIds);
        }
    }
}
