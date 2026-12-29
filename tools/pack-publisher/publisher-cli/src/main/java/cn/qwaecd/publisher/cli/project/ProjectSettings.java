package cn.qwaecd.publisher.cli.project;

import cn.qwaecd.publisher.core.AuthoringInstance;
import cn.qwaecd.publisher.core.history.ProjectReceipt;
import cn.qwaecd.publisher.core.history.ProjectSnapshot;
import cn.qwaecd.publisher.core.scan.PackScanner;
import cn.qwaecd.publisher.core.scan.ScanResult;
import cn.qwaecd.publisher.core.snapshot.PackSource;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/// 在内存中还原上次采用的实际构建设置。显式命令选项和之后修改的配置字段优先，绝不重写用户 TOML。
@NotNullByDefault
public final class ProjectSettings {
    /// 原始配置的非敏感字段指纹，临时覆盖前采集。
    private final Map<String, String> defaults = new TreeMap<>();
    /// 上次构建未勾选的相对路径。网页仍允许下一次手工选择这些文件。
    final Set<String> omitted = new TreeSet<>();
    /// 可按原摘要复用的来源，不导出到配置或交接连接。
    private final Map<String, JsonObject> pinned = new HashMap<>();
    /// 本机已经编辑过的更新说明要保留到下一次构建，不能被同步的团队说明覆盖。
    private boolean localNotes;
    /// 当前采用记录的摘要。即使新的签名版本沿用同一展示名称，旧网页也必须重新核对文件。
    @Nullable String receiptDigest;
    /// 当前输入由项目本机绑定选定时必须持续验证组包模式。
    boolean bound;

    /// 页面只读取当前绑定状态，不可更改绑定。
    public boolean bound() {
        return bound;
    }

    /// 已验证工作副本的回执，用于检测独立命令产生的变化。
    public @Nullable String receiptDigest() {
        return receiptDigest;
    }

    /// 供页面还原之前排除的候选。
    public boolean omitted(String path) {
        return omitted.contains(path);
    }

    /// 仅更新本次扫描中的候选，保留其他路径已有的选择。
    public void select(ScanResult scan, Set<String> selected) {
        for (var entry : scan.files()) {
            if (selected.contains(entry.path()))
                omitted.remove(entry.path());
            else if (entry.status().equals("candidate"))
                omitted.add(entry.path());
        }
    }

    /// 只比较固定字段值，不把来源密钥、连接、私钥所在段纳入持久化。
    void capture(JsonObject config) {
        var pack = config.getAsJsonObject("pack");
        mark("name", pack.get("name"));
        mark("version", pack.get("version"));
        mark("notes", pack.get("changelog"), pack.get("changelog_file"));
        mark("loader", config.getAsJsonObject("game").get("loader_version"));
        mark("mods", config.get("mods"));
        mark("rules", config.get("rules"));
        var sources = config.getAsJsonObject("sources");
        mark("sources", sources.get("force_local"), sources.get("providers"), sources.get("strategy"),
                sources.getAsJsonObject("modrinth").get("enabled"), sources.getAsJsonObject("curseforge").get("enabled"));
    }

    /// 将可能缺失的字段一并编码，区分未设置与空值。
    private void mark(String name, @Nullable JsonElement @Unmodifiable ... values) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            defaults.put(name, HexFormat.of().formatHex(digest.digest(new Gson().toJson(values).getBytes(UTF_8))));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /// 捕获本次输入的设置，不保留浏览器提交内容。
    ProjectSnapshot snapshot() {
        return new ProjectSnapshot(defaults, omitted, Map.of());
    }

    /// 构建会签署实际说明，单纯同步只记录是否应继续读取本机草稿。
    ProjectSnapshot forSync() {
        var fields = new TreeMap<>(defaults);
        if (localNotes)
            fields.remove("notes");
        return new ProjectSnapshot(fields, omitted, Map.of());
    }

    /// 团队已明确移除的单文件即使仍在原始 include 中，也不再是构建必需项。
    /// 同步继续按原范围比较，以便团队重新引入时仍可下载。网页可以重新勾选实际存在的文件。
    public void selectFiles(Path file, JsonObject config, boolean showOmitted) {
        if (omitted.isEmpty())
            return;
        var input = config.getAsJsonObject("input");
        var root = file.resolveSibling(input.get("root").getAsString()).normalize();
        input.getAsJsonArray("include").asList().removeIf(item -> omitted.contains(item.getAsString())
                && java.nio.file.Files.notExists(root.resolve(item.getAsString()), java.nio.file.LinkOption.NOFOLLOW_LINKS));
        if (!showOmitted)
            omitted.forEach(input.getAsJsonArray("exclude")::add);
    }

    /// 只有未主动调整的配置项才采用快照值。首次接手完全匹配的项目沿用签名内容。
    private boolean inherit(ProjectSnapshot previous, String field) {
        return Objects.equals(defaults.get(field), previous.defaults().get(field));
    }

    /// 恢复该输入、该订阅实际采用的清单。不会由历史最高序号猜测文件已经更新。
    public void apply(Path file, JsonObject config, Map<String, String> overrides) throws IOException, GeneralSecurityException {
        apply(file, config, overrides, true);
    }

    /// 验证、预演和发布已有产物只读项目回执，不要求原游戏目录仍在线。
    public void apply(Path file, JsonObject config, Map<String, String> overrides, boolean inspectInput)
            throws IOException, GeneralSecurityException {
        if (!overrides.containsKey("input.root")) {
            @Nullable Path root = new InstanceBinding(file, config).read();
            if (root != null) {
                bound = true;
                config.getAsJsonObject("input").addProperty("root", root.toString());
            }
        }
        var source = ProjectInputs.read(file, config);
        String target = config.getAsJsonObject("publish").get("target").getAsString();
        String url = config.getAsJsonObject("targets").getAsJsonObject(target).get("public_url").getAsString();
        @Nullable var active = ProjectReceipt.load(file.resolveSibling(".publisher"), url, source.root(),
                source.trustedKeys());
        @Nullable var editor = inspectInput && AuthoringInstance.marked(source.root())
                ? InstanceBinding.detect(file, config, source.root(), bound) : null;
        @Nullable var installation = editor == null ? null : editor.installation();
        ProjectSnapshot previous;
        JsonObject manifest;
        if (installation != null && (active == null
                || installation.get("revision").getAsLong() > active.manifest().get("revision").getAsLong())) {
            // 启动器已经更新过此实例。以实际安装版本恢复默认设置，确认同步后才签发工作回执。
            previous = snapshot();
            manifest = installation;
        } else if (active != null) {
            receiptDigest = active.receiptDigest();
            previous = active.settings();
            manifest = active.manifest();
        } else {
            return;
        }
        var pack = config.getAsJsonObject("pack");
        var game = config.getAsJsonObject("game");
        var signedGame = manifest.getAsJsonObject("game");
        if (!pack.get("id").equals(manifest.get("id")) || !game.get("minecraft").equals(signedGame.get("minecraft"))
                || !game.get("loader").equals(signedGame.getAsJsonObject("loader").get("type")))
            return;
        if (inherit(previous, "version") && !overrides.containsKey("pack.version"))
            pack.add("version", manifest.get("version"));
        if (inherit(previous, "name"))
            pack.add("name", manifest.get("name"));
        localNotes = !inherit(previous, "notes");
        if (!localNotes && !overrides.containsKey("pack.changelog_file") && !pack.has("changelog_file")) {
            pack.remove("changelog");
            if (manifest.has("changelog"))
                pack.add("changelog", manifest.get("changelog"));
        }
        if (inherit(previous, "loader"))
            game.add("loader_version", signedGame.getAsJsonObject("loader").get("version"));
        omitted.addAll(previous.omitted());
        var ids = new TreeMap<String, Boolean>();
        boolean mods = inherit(previous, "mods");
        boolean rules = inherit(previous, "rules");
        boolean sources = inherit(previous, "sources");
        var patterns = new HashMap<String, java.util.regex.Pattern>();
        var effective = new LinkedHashMap<String, JsonObject>();
        for (var element : manifest.getAsJsonArray("files")) {
            var item = element.getAsJsonObject();
            String path = item.get("path").getAsString();
            effective.put(path, item);
            if (sources && item.has("required"))
                pinned.put(path, item);
        }
        // 对改名的模组按 ID 最后应用本地选择，保留使用该文件时的实际安装策略。
        var gson = new Gson();
        previous.policies().forEach((path, policy) -> effective.put(path, gson.toJsonTree(policy).getAsJsonObject()));
        for (var entry : effective.entrySet()) {
            String path = entry.getKey();
            var item = entry.getValue();
            if (item.has("required")) {
                if (mods)
                    for (var id : item.getAsJsonArray("modIds"))
                        ids.put(id.getAsString(), item.get("required").getAsBoolean());
            } else if (rules) {
                var original = PackScanner.ordinaryPolicy(path, source.rules(), patterns);
                if (item.get("kind").getAsString().equals(original.kind())
                        && item.get("policy").getAsString().equals(original.policy()))
                    continue;
                var rule = new JsonObject();
                rule.addProperty("match", path);
                rule.add("kind", item.get("kind"));
                rule.add("policy", item.get("policy"));
                config.getAsJsonArray("rules").add(rule);
            }
        }
        var settings = config.getAsJsonObject("mods");
        for (String key : List.of("required", "optional")) {
            var list = settings.getAsJsonArray(key);
            list.asList().removeIf(id -> ids.containsKey(id.getAsString()));
            ids.forEach((id, required) -> {
                if (required == key.equals("required"))
                    list.add(id);
            });
        }
    }

    /// 保持原下载来源，避免在接手时因未命中平台缓存意外变为自托管。刷新和显式自托管选项可覆盖。
    @Nullable @Unmodifiable List<PackSource> sources(ScanResult.Entry entry) {
        @Nullable var item = pinned.get(entry.path());
        if (item == null || !item.get("sha256").getAsString().equals(entry.sha256()))
            return null;
        var result = new ArrayList<PackSource>();
        for (var element : item.getAsJsonArray("sources")) {
            var source = element.getAsJsonObject();
            String type = source.get("type").getAsString();
            if (!type.equals("http"))
                result.add(new PackSource(type, source.get("projectId").getAsString(),
                        source.get(type.equals("curseforge") ? "fileId" : "versionId").getAsString(),
                        source.get("url").getAsString()));
        }
        return List.copyOf(result);
    }
}
