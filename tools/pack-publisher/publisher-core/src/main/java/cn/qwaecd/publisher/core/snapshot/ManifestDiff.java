package cn.qwaecd.publisher.core.snapshot;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/// 仅比较已解析的清单，历史记录和当前候选共用同一算法。
@NotNullByDefault
public final class ManifestDiff {
    /// 仅提供无状态操作。
    private ManifestDiff() {
    }

    /// 每条变更按内容、类型、管理策略、Mod 权限和来源分别标记。
    @NotNullByDefault
    public record Change(String path, @Unmodifiable List<String> fields,
                         @Unmodifiable Map<String, Object> before, @Unmodifiable Map<String, Object> after) {
    }

    /// 差异仅对比上次成功状态。无基线时全部文件为新增，旧版信息为空。
    @NotNullByDefault
    public record Diff(String baseline, @Nullable Long previousRevision, @Nullable String previousVersion,
                       @Nullable String previousLoaderVersion, long revision, String version,
                       String loaderVersion, @Unmodifiable List<String> metadata,
                       @Unmodifiable List<String> added, @Unmodifiable List<String> removed,
                       @Unmodifiable List<Change> changed, long newLocalBytes) {
    }

    /// 新增托管体积按 SHA-256 去重，不将文件改名或相同对象多次引用计为新上传。
    public static Diff compare(@Nullable SignedManifest previous, SignedManifest current, String baseline) {
        Map<String, JsonObject> before = index(previous);
        Map<String, JsonObject> after = index(current);
        var known = new HashSet<String>();
        for (var file : before.values())
            if (local(file))
                known.add(file.get("sha256").getAsString());
        List<String> added = new ArrayList<>();
        List<Change> changed = new ArrayList<>();
        long bytes = 0;
        for (var entry : after.entrySet()) {
            var file = entry.getValue();
            if (local(file) && known.add(file.get("sha256").getAsString()))
                bytes = Math.addExact(bytes, file.get("size").getAsLong());
            @Nullable JsonObject old = before.remove(entry.getKey());
            if (old == null) {
                added.add(entry.getKey());
                continue;
            }
            @Unmodifiable List<String> fields = List.of("size", "sha256", "kind", "policy", "required", "modIds", "sources")
                    .stream().filter(key -> !Objects.equals(old.get(key), file.get(key))).toList();
            if (!fields.isEmpty())
                changed.add(new Change(entry.getKey(), fields, values(old, fields), values(file, fields)));
        }
        var next = current.json();
        List<String> metadata = new ArrayList<>();
        if (previous != null) {
            for (String key : List.of("name", "version", "changelog"))
                if (!Objects.equals(previous.json().get(key), next.get(key)))
                    metadata.add(key);
            if (!previous.loaderVersion().equals(current.loaderVersion()))
                metadata.add("game.loader.version");
        }
        return new Diff(baseline, previous == null ? null : previous.revision(),
                previous == null ? null : previous.json().get("version").getAsString(),
                previous == null ? null : previous.loaderVersion(), current.revision(), next.get("version").getAsString(),
                current.loaderVersion(), List.copyOf(metadata), List.copyOf(added), List.copyOf(before.keySet()),
                List.copyOf(changed), bytes);
    }

    /// 限定为变化的协议字段，不展示无关配置或未校验的扩展字段。
    private static @Unmodifiable Map<String, Object> values(JsonObject file, List<String> fields) {
        var values = new LinkedHashMap<String, Object>();
        for (String field : fields) {
            if (!file.has(field))
                continue;
            if (field.equals("sources")) {
                var links = new ArrayList<JsonObject>();
                for (var element : file.getAsJsonArray(field)) {
                    var source = element.getAsJsonObject();
                    var link = new JsonObject();
                    for (String key : List.of("type", "url", "projectId", "versionId", "fileId"))
                        if (source.has(key))
                            link.add(key, source.get(key));
                    links.add(link);
                }
                values.put(field, List.copyOf(links));
            } else {
                values.put(field, file.get(field).deepCopy());
            }
        }
        return Collections.unmodifiableMap(values);
    }

    /// 仅对已校验互斥来源的 v1 条目使用。
    public static boolean local(JsonObject file) {
        return file.getAsJsonArray("sources").get(0).getAsJsonObject().get("type").getAsString().equals("http");
    }

    /// 文件索引按原路径排序。
    public static Map<String, JsonObject> index(@Nullable SignedManifest manifest) {
        var result = new TreeMap<String, JsonObject>();
        if (manifest != null)
            for (var item : manifest.json().getAsJsonArray("files")) {
                var file = item.getAsJsonObject();
                result.put(file.get("path").getAsString(), file);
            }
        return result;
    }
}
