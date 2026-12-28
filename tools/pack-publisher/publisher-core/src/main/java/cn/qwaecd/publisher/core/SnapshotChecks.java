package cn.qwaecd.publisher.core;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.util.*;

/// 只读校验和差异计算。不扫描输入、不读取私钥、不创建工作目录。
@NotNullByDefault
public final class SnapshotChecks {
    /// 当前目标的已验证清单。
    final SignedManifest current;
    /// 按 URL 隔离的历史。
    private final PublicationHistory.Baseline history;
    /// 公开地址的原始拼写。
    private final String url;

    /// 从磁盘重新读取并按项目身份及已用序号复验，不能信任候选摘要记录代替验签。
    public SnapshotChecks(Path output, Path work, String url, List<PublicKey> anchors, String id,
                          String minecraft, String loader, String loaderVersion)
            throws IOException, GeneralSecurityException {
        this.url = url;
        current = SignedManifest.load(output, anchors, url);
        SnapshotBuilder.verify(output, anchors, url, current.raw());
        JsonObject game = current.json().getAsJsonObject("game");
        JsonObject component = game.getAsJsonObject("loader");
        if (!id.equals(current.json().get("id").getAsString()) || !minecraft.equals(game.get("minecraft").getAsString())
                || !loader.equals(component.get("type").getAsString()) || !loaderVersion.equals(component.get("version").getAsString()))
            throw new VersionConflict("IDENTITY_CONFLICT");
        history = new PublicationHistory(work, url, anchors).read();
        history.check(current);
    }

    /// 只用于发现编辑期间其他进程生成、移除或替换了候选。此摘要不代表验签成功，也不取代构建时的归属校验。
    public static @Nullable String localDigest(Path directory) throws IOException, GeneralSecurityException {
        Path manifest = directory.resolve(MetadataPair.MANIFEST);
        return Files.notExists(manifest, LinkOption.NOFOLLOW_LINKS) ? null
                : SignedManifest.digest(SnapshotBuilder.read(manifest, ManifestV1.LIMIT));
    }

    /// 离线预览不建立信任、不检查文件内容；指定公钥时先验签再解析。
    public static JsonObject inspect(Path directory, @Nullable Path key, @Nullable String url)
            throws IOException, GeneralSecurityException {
        var manifest = key == null ? SignedManifest.parse(SnapshotBuilder.read(directory.resolve("manifest.json"), ManifestV1.LIMIT))
                : SignedManifest.load(directory, List.of(PackKeys.trusted(key)), Objects.requireNonNull(url)).json();
        var result = new JsonObject();
        result.addProperty("signature", key == null ? "UNVERIFIED" : "VERIFIED");
        result.addProperty("objectsVerified", false);
        result.add("manifest", manifest);
        var kinds = new JsonObject();
        var sources = new JsonObject();
        long bytes = 0;
        for (var item : manifest.getAsJsonArray("files")) {
            var file = item.getAsJsonObject();
            bytes += file.get("size").getAsLong();
            String kind = file.get("kind").getAsString();
            kinds.addProperty(kind, kinds.has(kind) ? kinds.get(kind).getAsInt() + 1 : 1);
            for (var source : file.getAsJsonArray("sources")) {
                String type = source.getAsJsonObject().get("type").getAsString();
                sources.addProperty(type, sources.has(type) ? sources.get(type).getAsInt() + 1 : 1);
            }
        }
        result.add("kinds", kinds);
        result.add("sources", sources);
        result.addProperty("totalBytes", bytes);
        return result;
    }

    /// 独立复验结果。明确区分来源总数和实际远程验证数。
    @NotNullByDefault
    public record Verification(String id, String version, long revision, String manifestSha256,
                               int fileCount, int localObjects, int externalSources,
                               boolean remoteVerified, int remoteSourcesChecked) {
    }

    /// 从本次已验证的快照生成独立副本，供交互入口投影公开字段，避免再次打开可能被替换的文件。
    public JsonObject manifest() {
        return current.json().deepCopy();
    }

    /// 可选远端读取仅在本地信任和完整性检查通过后进行。
    public Verification verify(boolean remote) throws IOException, GeneralSecurityException, InterruptedException {
        return verify(remote, RemoteOptions.DEFAULT);
    }

    /// 本地校验不创建网络客户端，远程请求使用本次命令指定的超时与代理。
    public Verification verify(boolean remote, RemoteOptions options) throws IOException, GeneralSecurityException, InterruptedException {
        var objects = new HashSet<String>();
        int external = 0;
        var files = current.json().getAsJsonArray("files");
        for (var item : files) {
            var file = item.getAsJsonObject();
            if (local(file))
                objects.add(file.get("sha256").getAsString());
            else
                external += file.getAsJsonArray("sources").size();
        }
        int checked = remote ? RemoteVerification.check(url, current, false, options) : 0;
        return new Verification(current.json().get("id").getAsString(), current.json().get("version").getAsString(),
                current.revision(), current.hash(), files.size(), objects.size(), external, remote, checked);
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

    /// 默认以最后公开复验成功的版本为准。存储验证目标可使用最新已存储版本。
    public Diff diff(boolean storageOnly) {
        if (history.state() == PublicationHistory.State.SYNCED)
            return compare(history.used(), current, "SYNCED");
        @Nullable SignedManifest previous = storageOnly ? history.used() : history.published();
        return compare(previous, current, previous == null ? "NONE"
                : previous == history.published() ? "PUBLISHED" : "STORED");
    }

    /// 新增托管体积按 SHA-256 去重，不将文件改名或相同对象多次引用计为新上传。
    static Diff compare(@Nullable SignedManifest previous, SignedManifest current, String baseline) {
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
    static boolean local(JsonObject file) {
        return file.getAsJsonArray("sources").get(0).getAsJsonObject().get("type").getAsString().equals("http");
    }

    /// 文件索引按原路径排序。
    static Map<String, JsonObject> index(@Nullable SignedManifest manifest) {
        var result = new TreeMap<String, JsonObject>();
        if (manifest != null)
            for (var item : manifest.json().getAsJsonArray("files")) {
                var file = item.getAsJsonObject();
                result.put(file.get("path").getAsString(), file);
            }
        return result;
    }
}
