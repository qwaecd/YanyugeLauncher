package cn.qwaecd.publisher.core;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.security.GeneralSecurityException;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/// 三方比较的只读结果。保留原始签名资料供应用时使用，对外只展示限定字段和本次计划的编号。
@NotNullByDefault
record SyncPlan(@Nullable SignedManifest base, SignedManifest remote, String token,
                @Unmodifiable Map<String, JsonObject> team,
                @Unmodifiable List<Item> items, @Unmodifiable Set<String> emptyDirectories) {
    /// 同一份扫描结果可能包含数千个条目，共享序列化器和类型适配器。
    private static final Gson JSON = new Gson();

    /// 只有可公开核对的字段参加比较，不读取密钥、目标连接、外部更新说明或其他原始配置内容。
    @NotNullByDefault
    record Setting(String field, @Nullable String baseValue, String localValue, String remoteValue) {
    }

    /// 按路径排序后分配的选择编号只在本计划中有效。不存在的一侧表示新增或移除。
    @NotNullByDefault
    record Item(int index, String path, String action, String localChange, String remoteChange,
                @Nullable JsonObject before, ScanResult.@Nullable Entry mine, @Nullable JsonObject theirs,
                @Nullable Setting setting, boolean localOmitted) {
        /// 只输出可供核对的字节数、摘要、策略和模组身份。下载链接留在 Java 进程。
        JsonObject view() {
            var row = new JsonObject();
            row.addProperty("index", index);
            row.addProperty("path", path);
            row.addProperty("action", action);
            row.addProperty("localChange", localChange);
            row.addProperty("remoteChange", remoteChange);
            if (ConfigComparison.available(this))
                row.addProperty("canCompare", true);
            if (localOmitted)
                row.addProperty("localOmitted", true);
            if (setting != null)
                JSON.toJsonTree(setting).getAsJsonObject().asMap().forEach(row::add);
            if (before != null)
                row.add("base", summary(before));
            if (theirs != null)
                row.add("remote", summary(theirs));
            if (mine != null)
                row.add("local", summary(JSON.toJsonTree(mine).getAsJsonObject()));
            return row;
        }

        /// 不复制签名清单中未知的扩展字段。
        private static JsonObject summary(JsonObject file) {
            var result = new JsonObject();
            for (var key : List.of("path", "size", "sha256", "kind", "policy", "required", "modIds"))
                if (file.has(key))
                    result.add(key, file.get(key));
            return result;
        }
    }

    /// 判断从共同版本到一侧的变化。两个文件都不存在时没有变化。
    private static String change(@Nullable Object before, @Nullable Object now, boolean same) {
        if (same)
            return "SAME";
        if (before == null)
            return "ADD";
        return now == null ? "REMOVE" : "UPDATE";
    }

    /// 内容相同但安装策略不同也算变更。
    private static boolean matches(ScanResult.@Nullable Entry local, @Nullable JsonObject file) {
        return local == null ? file == null : file != null && local.matches(file);
    }

    /// 由同一 Mod ID 串起改名前后的路径。只有各侧能唯一定位时才允许按模组而非文件名合并。
    private static @Unmodifiable Map<String, String> aliases(Map<String, JsonObject> prior,
            Map<String, ScanResult.Entry> local, Map<String, JsonObject> team) throws VersionConflict {
        var owners = new TreeMap<String, Set<String>>();
        for (var files : List.of(prior, team))
            files.forEach((path, file) -> {
                if (file.has("modIds"))
                    for (var id : file.getAsJsonArray("modIds"))
                        owners.computeIfAbsent(id.getAsString(), ignored -> new TreeSet<>()).add(path);
            });
        local.forEach((path, file) -> {
            if (file.modIds() != null)
                for (String id : file.modIds())
                    owners.computeIfAbsent(id, ignored -> new TreeSet<>()).add(path);
        });
        var aliases = new HashMap<String, String>();
        for (var paths : owners.values()) {
            if (paths.size() < 2)
                continue;
            // 有重复 ID 且两边路径不同，无法推断哪些文件是一组。相同的旧重复文件仍按路径处理。
            if (List.of(prior, local, team).stream().anyMatch(side -> paths.stream().filter(side::containsKey).count() > 1)) {
                if (paths.stream().anyMatch(path -> local.containsKey(path) != team.containsKey(path)))
                    throw new VersionConflict("SYNC_MOD_CONFLICT");
                continue;
            }
            String representative = paths.iterator().next();
            for (String path : paths) {
                @Nullable String known = aliases.putIfAbsent(path, representative);
                if (known != null && !known.equals(representative))
                    throw new VersionConflict("SYNC_MOD_CONFLICT");
            }
        }
        return Map.copyOf(aliases);
    }

    /// 只替换比较用的索引，实际读写始终使用原始相对路径。
    private static <T> Map<String, T> align(Map<String, T> files, Map<String, String> aliases) throws VersionConflict {
        var result = new TreeMap<String, T>();
        for (var entry : files.entrySet())
            if (result.put(aliases.getOrDefault(entry.getKey(), entry.getKey()), entry.getValue()) != null)
                throw new VersionConflict("SYNC_MOD_CONFLICT");
        return result;
    }

    /// 版本名默认沿用团队当前版本。已在本地填写的新版本和显式修改的项目设置参与三方比较。
    private static void setting(List<Item> items, String key, String label, @Nullable String base,
                                String local, String team) {
        if (local.equals(team) || key.equals("version") && (base == null || local.equals(base)))
            return;
        String left = local.equals(base) ? "SAME" : "UPDATE";
        String right = team.equals(base) ? "SAME" : "UPDATE";
        String action = left.equals("SAME") ? "UPDATE" : right.equals("SAME") ? "LOCAL" : "CONFLICT";
        items.add(new Item(items.size() + 1, label, action, left, right, null, null, null,
                new Setting(key, base, local, team), false));
    }

    /// 本地独有的文件在已知基线时保留。首次接入缺少共同版本时，不能断言本地独有文件应该重新发布。
    static SyncPlan compare(@Nullable SignedManifest base, SignedManifest remote, ScanResult scan,
                            String context, Set<String> emptyDirectories, String name, String version, String loader,
                            Set<String> omitted)
            throws GeneralSecurityException, VersionConflict {
        var candidates = new TreeMap<String, ScanResult.Entry>();
        for (var entry : scan.files())
            if (entry.status().equals("candidate"))
                candidates.put(entry.path(), entry);
        var old = SnapshotChecks.index(base);
        var latest = SnapshotChecks.index(remote);
        // 先前未勾选的文件不属于共同版本。没有同名团队文件时，不参与更名推断，也不移动或分发。
        candidates.keySet().removeIf(path -> omitted.contains(path) && !latest.containsKey(path));
        var aliases = aliases(old, candidates, latest);
        var prior = align(old, aliases);
        var local = align(candidates, aliases);
        var team = align(latest, aliases);
        var paths = new TreeSet<>(prior.keySet());
        paths.addAll(local.keySet());
        paths.addAll(team.keySet());
        var items = new ArrayList<Item>();
        for (String path : paths) {
            @Nullable var before = prior.get(path);
            @Nullable var mine = local.get(path);
            @Nullable var theirs = team.get(path);
            boolean unchecked = mine != null && omitted.contains(mine.path());
            String left = unchecked ? "UPDATE" : change(before, mine, matches(mine, before));
            String right = change(before, theirs, Objects.equals(before, theirs));
            if (left.equals("SAME") && right.equals("SAME"))
                continue;
            String action;
            if (!unchecked && matches(mine, theirs))
                action = "BOTH";
            else if (left.equals("SAME"))
                action = right;
            else if (right.equals("SAME") && base != null)
                action = "LOCAL";
            else
                action = "CONFLICT";
            String destination = theirs != null ? theirs.get("path").getAsString() : mine != null ? mine.path() : path;
            items.add(new Item(items.size() + 1, destination, action, left, right, before, mine, theirs, null, unchecked));
        }
        setting(items, "loader", "加载器版本", base == null ? null : base.loaderVersion(), loader, remote.loaderVersion());
        setting(items, "name", "整合包名称", base == null ? null : base.json().get("name").getAsString(),
                name, remote.json().get("name").getAsString());
        setting(items, "version", "版本名称", base == null ? null : base.json().get("version").getAsString(),
                version, remote.json().get("version").getAsString());
        // 未修改文件也参与确认，阻止预览之后增加、移除或替换的文件沿用旧选择。
        String token = SignedManifest.digest(JSON.toJson(List.of(context, base == null ? "" : base.hash(),
                remote.hash(), name, version, loader, scan.files())).getBytes(UTF_8));
        return new SyncPlan(base, remote, token, Map.copyOf(latest), List.copyOf(items),
                Set.copyOf(emptyDirectories));
    }

    /// 每个冲突都必须明确选择。无冲突的本地变更不能被批量选项覆盖。
    @Unmodifiable List<Item> resolve(Map<Integer, String> choices) throws VersionConflict {
        var remaining = new HashMap<>(choices);
        var selected = new ArrayList<Item>();
        for (var item : items) {
            if (item.action().equals("CONFLICT")) {
                @Nullable String choice = remaining.remove(item.index());
                if ("remote".equals(choice))
                    selected.add(item);
                else if (!"local".equals(choice))
                    throw new VersionConflict("SYNC_CONFLICT");
            } else if (!item.action().equals("LOCAL")) {
                selected.add(item);
            }
        }
        if (!remaining.isEmpty())
            throw new VersionConflict("SYNC_CHANGED");
        return List.copyOf(selected);
    }

    /// 打开项目只需要版本信息，无需读取输入或下载任何对象。
    static JsonObject summary(@Nullable SignedManifest base, SignedManifest remote) {
        var result = new JsonObject();
        result.addProperty("state", base == null ? "UNTRACKED" : base.hash().equals(remote.hash()) ? "CURRENT" : "UPDATE");
        if (base != null) {
            result.addProperty("baseVersion", base.json().get("version").getAsString());
            result.addProperty("baseRevision", Long.toString(base.revision()));
            result.addProperty("baseLoader", base.loaderVersion());
        }
        result.addProperty("remoteVersion", remote.json().get("version").getAsString());
        result.addProperty("remoteRevision", Long.toString(remote.revision()));
        result.addProperty("remoteLoader", remote.loaderVersion());
        return result;
    }

    /// 只在本机返回，不作为后续操作的可信输入。
    JsonObject view() {
        var result = summary(base, remote);
        result.addProperty("plan", token);
        result.addProperty("conflicts", items.stream().filter(item -> item.action().equals("CONFLICT")).count());
        var rows = new JsonArray();
        for (var item : items)
            rows.add(item.view());
        result.add("entries", rows);
        return result;
    }
}
