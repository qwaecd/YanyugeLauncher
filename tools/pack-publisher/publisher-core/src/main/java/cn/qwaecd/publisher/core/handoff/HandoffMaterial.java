package cn.qwaecd.publisher.core.handoff;

import cn.qwaecd.publisher.core.history.ProjectSnapshot;
import cn.qwaecd.publisher.core.history.PublicationHistory;
import cn.qwaecd.publisher.core.history.WorkingCopy;
import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.scan.ScanResult;
import cn.qwaecd.publisher.core.snapshot.ManifestDiff;
import cn.qwaecd.publisher.core.snapshot.PackKeys;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.time.Instant;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/// 单个订阅的交接材料。导出时由调用方持有工作锁，导入时在独占的暂存目录中复验。
@NotNullByDefault
public final class HandoffMaterial implements AutoCloseable {
    /// 包内签名私钥的固定位置。
    private static final String SECRET = "secrets/private.der";

    /// 与当前私钥配对的 SPKI 指纹。
    private final String fingerprint;

    /// 最高已用序号对应的签名清单，无历史时为空。
    private final @Nullable SignedManifest baseline;

    /// 固定归档路径和复验过的字节，关闭后私钥内容失效。
    private final @Unmodifiable Map<String, byte[]> files;

    /// 仅由校验流程接管新建的归档内容，最后才编码私钥。
    private HandoffMaterial(String fingerprint, @Nullable SignedManifest baseline, Map<String, byte[]> files) {
        this.fingerprint = fingerprint;
        this.baseline = baseline;
        this.files = Collections.unmodifiableMap(files);
    }

    /// 返回当前签名人的小写 SHA-256 指纹。
    public String fingerprint() {
        return fingerprint;
    }

    /// 已用最高序号。0 仅表示本机缺少历史，不能据此断言远端为空。
    public long revision() {
        return baseline == null ? 0 : baseline.revision();
    }

    /// 接收方的文件范围、内容及安装策略必须符合已验签快照，才能直接以该版本为基础继续编辑。
    public boolean adoptIfMatching(Path work, String url, Path input, ScanResult scan, String loaderVersion,
                                   ProjectSnapshot settings)
            throws IOException, GeneralSecurityException {
        if (baseline == null)
            return true;
        if (!baseline.loaderVersion().equals(loaderVersion) || !scan.errors().isEmpty())
            return false;
        var files = ManifestDiff.index(baseline);
        for (var entry : scan.files()) {
            if (!entry.status().equals("candidate"))
                continue;
            @Nullable var file = files.remove(entry.path());
            if (file == null || !entry.matches(file))
                return false;
        }
        if (!files.isEmpty())
            return false;
        WorkingCopy.at(work, url, input).adopt(baseline, settings);
        return true;
    }

    /// 字节由本对象持有，仅在关闭前供调用方只读使用。
    public @Unmodifiable Map<String, byte[]> files() {
        return files;
    }

    /// 交接时复用构建对固定身份及可切换加载器版本的约束。
    public void checkIdentity(String id, String minecraft, String loader, String loaderVersion) throws IOException {
        if (baseline == null)
            return;
        baseline.checkIdentity(id, minecraft, loader, loaderVersion);
    }

    /// 只保留选中地址已验签的清单、签名和筛选过的发布记录，所有密钥统一编码为 DER。
    public static HandoffMaterial read(Path privateKey, List<Path> trustedKeys, Path work, String url,
                                       String target, String selectedStorage, boolean freshLocal)
            throws IOException, GeneralSecurityException {
        List<PublicKey> anchors = new ArrayList<>();
        Map<String, byte[]> files = new TreeMap<>();
        for (Path file : trustedKeys) {
            PublicKey key = PackKeys.trusted(file);
            files.put("secrets/public-" + anchors.size() + ".der", key.getEncoded());
            anchors.add(key);
        }
        var history = new PublicationHistory(work, url, anchors);
        history.checkTransactions(target);
        String directory = ".publisher/history/" + SignedManifest.digest(url.getBytes(UTF_8)) + "/";
        var limit = new HistoryLimit();
        var baseline = history.read((manifest, receipt) -> {
            String path = directory + "revision-" + manifest.revision() + "/";
            var metadata = portableReceipt(manifest, receipt, target, selectedStorage, freshLocal);
            byte @Unmodifiable [] bytes = metadata.toString().getBytes(UTF_8);
            limit.include(manifest.raw().length + manifest.signature().length + bytes.length);
            files.put(path + "manifest.json", manifest.raw());
            files.put(path + "manifest.json.sig", manifest.signature());
            files.put(path + "publication.json", bytes);
        });
        var identity = PackKeys.exportVerified(privateKey, anchors, bytes -> files.put(SECRET, bytes));
        return new HandoffMaterial(identity.fingerprint(), baseline.used(), files);
    }

    /// 本地历史需暂存在内存中，游戏文件不计入此上限。
    @NotNullByDefault
    private static final class HistoryLimit {
        /// 所有版本的清单、签名及发布记录的剩余可用字节。
        private int remaining = 128 * 1024 * 1024;

        /// 超限时中止交接，禁止截断历史导致序号回退。
        void include(int bytes) {
            remaining -= bytes;
            if (remaining < 0)
                throw new IllegalArgumentException("HISTORY_LIMIT");
        }
    }

    /// 只复制已知发布字段，去除未知扩展、其他目标和连接。本地站点被迁移到空目录，不能继承旧站点写入记录。
    private static JsonObject portableReceipt(SignedManifest manifest, JsonObject source, String target,
                                              String storage, boolean freshLocal) {
        var result = new JsonObject();
        result.addProperty("url", source.getAsJsonPrimitive("url").getAsString());
        result.addProperty("revision", manifest.revision());
        result.addProperty("version", manifest.json().get("version").getAsString());
        result.addProperty("manifestSha256", manifest.hash());
        for (String field : List.of("fileCount", "totalBytes", "added", "removed", "changed", "newLocalBytes")) {
            var count = source.getAsJsonPrimitive(field);
            if (!count.isNumber() || !count.getAsString().matches("0|[1-9][0-9]*"))
                throw new IllegalArgumentException("INVALID_HISTORY");
            result.addProperty(field, Long.parseLong(count.getAsString()));
        }
        result.addProperty("state", source.getAsJsonPrimitive("state").getAsString());
        var targets = new JsonObject();
        result.add("targets", targets);
        var original = source.getAsJsonObject("targets");
        if (!freshLocal && original.has(target) && original.getAsJsonObject(target).has(storage)) {
            var backend = original.getAsJsonObject(target).getAsJsonObject(storage);
            var timestamps = new JsonObject();
            for (var state : PublicationHistory.State.values()) {
                if (backend.has(state.name())) {
                    var timestamp = Instant.parse(backend.getAsJsonPrimitive(state.name()).getAsString());
                    timestamps.addProperty(state.name(), timestamp.toString());
                }
            }
            if (timestamps.size() == 0)
                throw new IllegalArgumentException("INVALID_HISTORY");
            var selected = new JsonObject();
            selected.add(storage, timestamps);
            targets.add(target, selected);
        }
        return result;
    }

    /// 独占新建私钥或凭据文件，限制为当前所有者可访问后再写入。
    public static void writeSecret(Path file, byte @Unmodifiable [] data) throws IOException {
        ScanPaths.createDirectory(Objects.requireNonNull(file.toAbsolutePath().getParent()));
        PackKeys.writeSecret(file, data);
    }

    /// 清除可交付副本中的明文私钥。调用方不得另行缓存该数组。
    @Override
    public void close() {
        Arrays.fill(Objects.requireNonNull(files.get(SECRET)), (byte) 0);
    }
}
