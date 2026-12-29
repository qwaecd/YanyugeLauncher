package cn.qwaecd.publisher.core;

import cn.qwaecd.publisher.core.history.PublicationHistory;
import cn.qwaecd.publisher.core.snapshot.BoundedFiles;
import cn.qwaecd.publisher.core.snapshot.ManifestDiff;
import cn.qwaecd.publisher.core.snapshot.ManifestV1;
import cn.qwaecd.publisher.core.snapshot.PackKeys;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;
import cn.qwaecd.publisher.core.snapshot.SnapshotVerifier;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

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
    private final SignedManifest current;

    /// 供发布服务核对持锁前后读到的候选。
    public SignedManifest current() {
        return current;
    }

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
        SnapshotVerifier.verify(output, anchors, url, current.raw());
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
                : SignedManifest.digest(BoundedFiles.read(manifest, ManifestV1.LIMIT));
    }

    /// 离线预览不建立信任、不检查文件内容；指定公钥时先验签再解析。
    public static JsonObject inspect(Path directory, @Nullable Path key, @Nullable String url)
            throws IOException, GeneralSecurityException {
        var manifest = key == null ? SignedManifest.parse(BoundedFiles.read(directory.resolve("manifest.json"), ManifestV1.LIMIT))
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
            if (ManifestDiff.local(file))
                objects.add(file.get("sha256").getAsString());
            else
                external += file.getAsJsonArray("sources").size();
        }
        int checked = remote ? RemoteVerification.check(url, current, false, options) : 0;
        return new Verification(current.json().get("id").getAsString(), current.json().get("version").getAsString(),
                current.revision(), current.hash(), files.size(), objects.size(), external, remote, checked);
    }

    /// 默认以最后公开复验成功的版本为准。存储验证目标可使用最新已存储版本。
    public ManifestDiff.Diff diff(boolean storageOnly) {
        if (history.state() == PublicationHistory.State.SYNCED)
            return ManifestDiff.compare(history.used(), current, "SYNCED");
        @Nullable SignedManifest previous = storageOnly ? history.used() : history.published();
        return ManifestDiff.compare(previous, current, previous == null ? "NONE"
                : previous == history.published() ? "PUBLISHED" : "STORED");
    }
}
