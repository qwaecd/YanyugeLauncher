package cn.qwaecd.publisher.cli.project;

import cn.qwaecd.publisher.core.scan.ScanRequest;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// 恢复工作副本只需公开的输入参数。此处不解析私钥位置或环境变量。
@NotNullByDefault
record ProjectInputs(Path root, @Unmodifiable List<Path> trustedKeys, @Unmodifiable List<ScanRequest.Rule> rules) {
    /// 固定已解析的相对路径和规则顺序。
    ProjectInputs {
        trustedKeys = List.copyOf(trustedKeys);
        rules = List.copyOf(rules);
    }

    /// 从已经通过配置校验的项目提取只读参数。
    static ProjectInputs read(Path file, JsonObject config) {
        Path base = Objects.requireNonNull(file.getParent());
        var signing = config.getAsJsonObject("signing");
        @Unmodifiable List<Path> trusted = list(signing, "trusted_public_keys").stream()
                .map(path -> base.resolve(path).normalize()).toList();
        var rules = new ArrayList<ScanRequest.Rule>();
        for (var element : config.getAsJsonArray("rules")) {
            var rule = element.getAsJsonObject();
            rules.add(new ScanRequest.Rule(rule.get("match").getAsString(), field(rule, "kind"), field(rule, "policy")));
        }
        return new ProjectInputs(base.resolve(config.getAsJsonObject("input").get("root").getAsString()).normalize(),
                trusted, rules);
    }

    /// 从字段数组复制字符串。
    static @Unmodifiable List<String> list(JsonObject section, String name) {
        return section.getAsJsonArray(name).asList().stream().map(v -> v.getAsString()).toList();
    }

    /// 保留未指定的规则字段。
    static @Nullable String field(JsonObject object, String key) {
        return object.has(key) ? object.get(key).getAsString() : null;
    }
}
