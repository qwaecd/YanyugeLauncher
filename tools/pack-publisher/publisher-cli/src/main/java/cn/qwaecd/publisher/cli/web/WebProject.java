package cn.qwaecd.publisher.cli.web;

import cn.qwaecd.publisher.cli.project.Configuration;
import cn.qwaecd.publisher.cli.project.ReleaseTarget;
import cn.qwaecd.publisher.cli.project.SyncRequest;
import cn.qwaecd.publisher.core.AuthoringInstance;
import cn.qwaecd.publisher.core.SnapshotChecks;
import cn.qwaecd.publisher.core.history.PublicationHistory;
import cn.qwaecd.publisher.core.scan.ScanResult;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// 每个操作重新装载项目与公钥。仅通过下列明确的视图返回数据，不序列化配置、凭据、原始来源或密钥引用。
@NotNullByDefault
final class WebProject {
    /// 只复制无敏感信息的结构化字段。
    private static final Gson JSON = new Gson();
    /// 凭据仅在本次调用的连接对象内存在。
    final Configuration connections = new Configuration();
    /// 独立加载的配置，可在本次构建中临时覆盖。
    final JsonObject config;
    /// 与命令行相同的目标解析和签名复验。
    final ReleaseTarget target;
    /// 根据本机绑定或显式配置选定的目录，只在服务端使用。
    final Path input;

    /// 允许只负责上传的成员使用已有签名产物。
    WebProject(Path file, @Nullable String selected) throws IOException, GeneralSecurityException {
        config = connections.load(file, selected == null ? Map.of() : Map.of("publish.target", selected), true);
        if (!connections.errors(false).isEmpty())
            throw new WebProblem("CONFIG_INVALID", String.join("\n", connections.errors(false)));
        try {
            connections.settings.apply(file, config, Map.of());
        } catch (VersionConflict e) {
            // 失效绑定仍需展示项目及解绑入口。涉及输入的操作始终重新验签。
            if (!java.util.Objects.requireNonNull(e.getMessage()).startsWith("SYNC_INSTANCE_"))
                throw e;
        }
        input = file.resolveSibling(config.getAsJsonObject("input").get("root").getAsString()).normalize();
        target = new ReleaseTarget(file, config);
    }

    /// 只检查签名配置是否声明私钥，实际读取由构建服务负责。
    boolean canBuild() {
        var signing = config.getAsJsonObject("signing");
        return signing.has("private_key_env") || signing.has("private_key_file");
    }

    /// 页面模型和用于准入判断的原始检查结果互相独立。
    @NotNullByDefault
    record Overview(JsonObject view, boolean hasOutput, boolean pending, boolean editing, @Nullable String error) {
    }

    /// 项目首页只显示身份、目标、已验证的本机历史与可用操作，不在打开项目时访问存储。
    Overview describe() throws IOException, GeneralSecurityException {
        var info = new JsonObject();
        var pack = config.getAsJsonObject("pack");
        for (String key : List.of("id", "name", "version"))
            info.add(key, pack.get(key));
        info.addProperty("revision", pack.get("revision").getAsString());
        info.addProperty("hasNotes", pack.has("changelog") || pack.has("changelog_file"));
        info.add("game", config.getAsJsonObject("game").deepCopy());
        info.add("targets", JSON.toJsonTree(config.getAsJsonObject("targets").keySet()));
        info.addProperty("target", target.name);
        info.addProperty("storageOnly", target.storageOnly);
        info.addProperty("destination", target.displayDestination());
        info.addProperty("url", target.url);
        boolean hasOutput = Files.exists(target.output.resolve("manifest.json"), NOFOLLOW_LINKS);
        info.addProperty("hasOutput", hasOutput);
        info.addProperty("canBuild", canBuild());
        info.addProperty("canBind", !AuthoringInstance.production(target.url));
        info.addProperty("bound", connections.settings.bound());
        boolean editing = false;
        @Nullable String error = null;
        try {
            @Nullable var editor = target.instance(input, connections.settings.bound());
            if (editor != null) {
                editing = true;
                info.add("instance", editor.describe());
            }
        } catch (VersionConflict e) {
            error = SyncRequest.message(e);
            info.addProperty("instanceError", error);
        }
        info.add("warnings", JSON.toJsonTree(connections.warnings()));
        var current = target.history();
        info.add("history", history(current));
        return new Overview(info, hasOutput, current.pending(), editing, error);
    }

    /// 序号使用十进制字符串以免浏览器对 Java long 舍入。
    static JsonObject history(PublicationHistory.Summary current) {
        var history = new JsonObject();
        history.addProperty("revision", Long.toString(current.revision()));
        if (current.version() != null)
            history.addProperty("version", current.version());
        if (current.state() != null)
            history.addProperty("state", current.state().name());
        history.addProperty("pending", current.pending());
        return history;
    }

    /// 排除规则也可能命中整个目录。受保护、敏感、缺失或无法安全读取的条目不提供定位入口。
    boolean canReveal(ScanResult.Entry entry) {
        return entry.status().equals("candidate") || switch (entry.reason()) {
            case "DISABLED", "MOD_POLICY_CONFLICT" -> true;
            case "EXCLUDED" -> Files.isRegularFile(input.resolve(entry.path()), NOFOLLOW_LINKS);
            default -> false;
        };
    }

    /// 只将选择文件需要的字段传到浏览器，输入摘要和后续扫描新增的内部字段留在服务端。
    JsonArray entries(ScanResult result) {
        var files = new JsonArray();
        for (var entry : result.files()) {
            var row = new JsonObject();
            row.addProperty("path", entry.path());
            row.addProperty("status", entry.status());
            if (canReveal(entry))
                row.addProperty("canReveal", true);
            if (connections.settings.omitted(entry.path()))
                row.addProperty("omitted", true);
            row.addProperty("reason", entry.reason());
            if (entry.size() != null)
                row.addProperty("size", entry.size());
            if (entry.policy() != null)
                row.addProperty("policy", entry.policy());
            if (entry.required() != null) {
                row.addProperty("required", entry.required());
                row.add("modIds", JSON.toJsonTree(entry.modIds()));
            }
            files.add(row);
        }
        return files;
    }

    /// 差异只列出有变化的字段名称。外部链接只显示平台类型，不回传查询参数或历史来源详情。
    JsonObject candidate(SnapshotChecks checks, boolean unchanged) throws IOException, GeneralSecurityException, InterruptedException {
        var verified = checks.verify(false);
        var diff = checks.diff(target.storageOnly);
        var manifest = checks.manifest();
        var result = new JsonObject();
        result.addProperty("manifestSha256", verified.manifestSha256());
        result.addProperty("revision", Long.toString(verified.revision()));
        result.addProperty("version", verified.version());
        result.addProperty("name", manifest.get("name").getAsString());
        result.addProperty("unchanged", unchanged);
        if (manifest.has("changelog"))
            result.add("notes", manifest.get("changelog"));
        result.addProperty("baseline", diff.baseline());
        if (diff.previousRevision() != null) {
            result.addProperty("previousRevision", diff.previousRevision().toString());
            result.addProperty("previousVersion", diff.previousVersion());
            result.addProperty("previousLoader", diff.previousLoaderVersion());
        }
        result.add("metadata", JSON.toJsonTree(diff.metadata()));
        result.add("removed", JSON.toJsonTree(diff.removed()));
        var changes = new HashMap<String, JsonArray>();
        for (String path : diff.added())
            changes.put(path, new JsonArray());
        for (var change : diff.changed())
            changes.put(change.path(), JSON.toJsonTree(change.fields()).getAsJsonArray());
        var files = new JsonArray();
        for (var element : manifest.getAsJsonArray("files")) {
            var file = element.getAsJsonObject();
            var row = new JsonObject();
            for (String key : List.of("path", "kind", "size", "policy", "required", "sha256"))
                if (file.has(key))
                    row.add(key, file.get(key));
            @Nullable var changed = changes.get(file.get("path").getAsString());
            if (changed != null)
                row.add("changed", changed);
            var providers = new JsonArray();
            for (var source : file.getAsJsonArray("sources"))
                providers.add(source.getAsJsonObject().get("type"));
            row.add("providers", providers);
            files.add(row);
        }
        result.add("files", files);
        return result;
    }

    /// 发布和状态的结果已由核心脱敏，统一转换序号字段后再交给页面。
    static JsonObject publication(JsonObject result) {
        for (String key : List.of("revision", "storageRevision", "publicRevision"))
            if (result.has(key))
                result.addProperty(key, result.get(key).getAsString());
        return result;
    }
}
