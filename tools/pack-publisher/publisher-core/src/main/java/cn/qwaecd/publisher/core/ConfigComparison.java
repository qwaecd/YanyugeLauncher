package cn.qwaecd.publisher.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.tomlj.Toml;

import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import static java.nio.charset.StandardCharsets.UTF_8;

/// 只为当前计划中的小型游戏配置提供辅助比较。浏览器不接收原文、任意配置键、字符串值或解析错误。
@NotNullByDefault
final class ConfigComparison {
    /// 同时约束本地和远端单个文件的字节数。
    private static final int LIMIT = 64 * 1024;
    /// 与界面白名单无关的字段不会通过任何输出路径。
    private static final @Unmodifiable Map<String, String> FIELDS = Map.ofEntries(
            Map.entry("enabled", "启用"), Map.entry("disabled", "停用"), Map.entry("debug", "调试"),
            Map.entry("limit", "上限"), Map.entry("maxCount", "最大数量"), Map.entry("difficulty", "难度"),
            Map.entry("chance", "概率"), Map.entry("spawnRate", "生成频率"), Map.entry("multiplier", "倍率"),
            Map.entry("duration", "持续时间"), Map.entry("cooldown", "冷却时间"), Map.entry("interval", "间隔"),
            Map.entry("delay", "延迟"), Map.entry("radius", "半径"), Map.entry("range", "范围"),
            Map.entry("speed", "速度"), Map.entry("damage", "伤害"), Map.entry("health", "生命值"));
    /// 只接受严格 JSON，避免将有歧义的文本当作有效设置展示。
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    /// 不保存上一次查看的原文。
    private ConfigComparison() {
    }

    /// 仅读取双方都有改动且确有内容差异的同路径配置。自托管对象来自同一个已选存储。
    static boolean available(SyncPlan.Item item) {
        ScanResult.@Nullable Entry local = item.mine();
        @Nullable var remote = item.theirs();
        return item.action().equals("CONFLICT") && local != null && remote != null
                && item.path().equals(local.path()) && item.path().matches("(config|defaultconfigs)/.+\\.(toml|json)")
                && "config".equals(local.kind()) && remote.get("kind").getAsString().equals("config")
                && Objects.requireNonNull(local.size()) <= LIMIT && remote.get("size").getAsLong() <= LIMIT
                && !remote.get("sha256").getAsString().equals(local.sha256()) && SnapshotChecks.local(remote);
    }

    /// 调用方已经重建计划。读取时再次核对摘要，以免检查期间被替换。
    static JsonObject compare(StorageBackend backend, Path input, SyncPlan.Item item)
            throws IOException, GeneralSecurityException {
        if (!available(item))
            throw new VersionConflict("SYNC_DETAIL");
        byte @Unmodifiable [] local = SnapshotBuilder.read(input.resolve(item.path()), LIMIT);
        if (!SignedManifest.digest(local).equals(Objects.requireNonNull(item.mine()).sha256()))
            throw new VersionConflict("SYNC_CHANGED");
        var file = Objects.requireNonNull(item.theirs());
        String hash = file.get("sha256").getAsString();
        byte @Unmodifiable [] remote;
        try (var stream = RemoteVerification.content(backend, item.path(), hash)) {
            remote = stream.readNBytes(LIMIT + 1);
        }
        if (remote.length != file.get("size").getAsLong() || !SignedManifest.digest(remote).equals(hash))
            throw new RemoteFailure.Mismatch(item.path(), "SHA256_MISMATCH", "配置与团队签名不符");
        boolean json = item.path().endsWith(".json");
        var mine = fields(local, json);
        var theirs = fields(remote, json);
        var changes = new JsonArray();
        mine.forEach((key, value) -> {
            @Nullable String team = theirs.get(key);
            if (team != null && !team.equals(value)) {
                var row = new JsonObject();
                row.addProperty("key", key);
                row.addProperty("label", FIELDS.get(key.substring(key.lastIndexOf('.') + 1)));
                row.addProperty("local", value);
                row.addProperty("remote", team);
                changes.add(row);
            }
        });
        var result = new JsonObject();
        result.addProperty("state", "DETAIL");
        result.addProperty("index", item.index());
        result.addProperty("path", item.path());
        result.add("differences", changes);
        return result;
    }

    /// 只提取白名单下的小数值与开关。无法识别时返回空提示，仍由成员选择整份文件。
    private static Map<String, String> fields(byte @Unmodifiable [] raw, boolean json) {
        var result = new TreeMap<String, String>();
        String text = new String(raw, UTF_8);
        // 预览不解析复杂或深度嵌套的结构，限制解析器工作量。
        if (text.chars().filter(c -> c == '[' || c == '{').count() > 64)
            return result;
        try {
            @Nullable JsonObject root = json ? JSON.fromJson(text, JsonObject.class) : toml(text);
            if (root == null)
                return result;
            for (String section : List.of("", "general", "common", "client", "server", "balance")) {
                if (!section.isEmpty() && (!root.has(section) || !root.get(section).isJsonObject()))
                    continue;
                var table = section.isEmpty() ? root : root.getAsJsonObject(section);
                for (String field : FIELDS.keySet()) {
                    if (!table.has(field) || !table.get(field).isJsonPrimitive())
                        continue;
                    var value = table.getAsJsonPrimitive(field);
                    if (value.isBoolean() || value.isNumber() && value.getAsString().matches("-?[0-9]{1,7}(\\.[0-9]{1,6})?"))
                        result.put(section.isEmpty() ? field : section + "." + field, value.getAsString());
                }
            }
        } catch (RuntimeException ignored) {
            result.clear();
        }
        return result;
    }

    /// 不使用 TOML 错误信息或不支持类型的文本表示。
    private static @Nullable JsonObject toml(String text) {
        var table = Toml.parse(text);
        return table.hasErrors() ? null : JSON.fromJson(table.toJson(), JsonObject.class);
    }
}
