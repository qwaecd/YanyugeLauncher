package cn.qwaecd.publisher.core.history;

import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.snapshot.BoundedFiles;
import cn.qwaecd.publisher.core.snapshot.ManifestDiff;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;
import cn.qwaecd.publisher.core.snapshot.SnapshotVerifier;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.*;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.SignatureException;
import java.time.Instant;
import java.util.*;
import java.util.function.BiConsumer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// 按订阅地址隔离的已用序号。历史只保存签名元数据，不保存文件对象。
@NotNullByDefault
public final class PublicationHistory {
    /// 同步只证明已采用存储中的签名版本，不代表本机曾完成上传或公开复验。
    @NotNullByDefault
    public enum State {
        /// 从存储端读取并采用的签名清单。
        SYNCED,
        /// 已完成存储复验。
        STORED,
        /// 已完成公开复验。
        PUBLISHED
    }

    /// 已占用的最高序号和最后公开成功的基线。
    @NotNullByDefault
    public record Baseline(@Nullable SignedManifest used, @Nullable SignedManifest published, @Nullable State state) {
        /// 单独核对远端原始字节时无需读取本地发布状态。
        public Baseline(@Nullable SignedManifest used, @Nullable SignedManifest published) {
            this(used, published, null);
        }

        /// 拒绝降级和相同序号的不同内容。
        public void check(SignedManifest candidate) throws VersionConflict {
            if (used == null)
                return;
            used.compatible(candidate.json());
            if (candidate.revision() < used.revision()
                    || candidate.revision() == used.revision() && !Arrays.equals(candidate.raw(), used.raw()))
                throw new VersionConflict("REVISION_CONFLICT");
        }
    }

    /// 工作目录。
    private final Path work;
    /// 保留大小写、尾斜杠和显式端口。
    private final String url;
    /// URL 的小写 SHA-256。
    private final String key;
    /// 外部信任锚点。
    private final @Unmodifiable List<PublicKey> anchors;

    /// 只读构造，不创建目录。
    public PublicationHistory(Path work, String url, List<PublicKey> anchors) throws GeneralSecurityException {
        this.work = work;
        this.url = url;
        this.anchors = List.copyOf(anchors);
        key = SignedManifest.digest(url.getBytes(UTF_8));
    }

    /// 本机该订阅最新已用序号，零表示没有可信历史。事务存在时仍须在实际操作中重新验证归属。
    @NotNullByDefault
    public record Summary(long revision, @Nullable String version, @Nullable State state, boolean pending) {
    }

    /// 只读提示，不推断远端状态，也不授予覆盖或恢复权限。
    public Summary summary(String target) throws IOException, GeneralSecurityException {
        boolean pending = false;
        try {
            checkTransactions(target);
        } catch (VersionConflict conflict) {
            pending = true;
        }
        var baseline = read();
        @Nullable SignedManifest used = baseline.used();
        return used == null ? new Summary(0, null, null, pending)
                : new Summary(used.revision(), used.json().get("version").getAsString(),
                baseline.state(), pending);
    }

    /// 必须在工作锁内检查。无法识别的未完成事务按可能涉及本目标处理。
    public void checkTransactions(String target) throws IOException {
        if (!Files.notExists(TransactionPaths.pending(work), NOFOLLOW_LINKS))
            throw new VersionConflict("SYNC_RECOVERY");
        checkPublications(target);
    }

    /// 修复本机输入时同样不能与待恢复的发布交叉。
    public void checkPublications(String target) throws IOException {
        Path root = work.resolve("transactions");
        if (Files.notExists(root, NOFOLLOW_LINKS))
            return;
        ScanPaths.check(root);
        try (var transactions = Files.newDirectoryStream(root)) {
            for (Path path : transactions) {
                try {
                    JsonObject state = metadata(path.resolve("state.json"));
                    if (!url.equals(state.get("url").getAsString()) && !target.equals(state.get("target").getAsString()))
                        continue;
                } catch (IOException | RuntimeException | GeneralSecurityException ignored) {
                    // 归属不明时保留恢复材料。
                }
                throw new VersionConflict("TRANSACTION_PENDING");
            }
        }
    }

    /// 历史状态只用于区分发布阶段，签名、清单摘要及序号必须独立匹配。
    public Baseline read() throws IOException, GeneralSecurityException {
        return read((manifest, receipt) -> {});
    }

    /// 每次验签后交出本次读取的快照和记录，避免交接时二次打开路径导致字节变化。
    public Baseline read(BiConsumer<SignedManifest, JsonObject> verified) throws IOException, GeneralSecurityException {
        Path root = work.resolve("history").resolve(key);
        if (Files.notExists(root, NOFOLLOW_LINKS))
            return new Baseline(null, null);
        ScanPaths.check(root);
        @Nullable SignedManifest used = null;
        @Nullable SignedManifest published = null;
        @Nullable State latest = null;
        try (var directories = Files.newDirectoryStream(root, "revision-*")) {
            for (Path dir : directories) {
                var signed = SignedManifest.load(dir, anchors, url);
                JsonObject receipt = metadata(dir.resolve("publication.json"));
                if (!dir.getFileName().toString().equals("revision-" + signed.revision())
                        || !url.equals(receipt.get("url").getAsString())
                        || !signed.hash().equals(receipt.get("manifestSha256").getAsString())
                        || !Long.toString(signed.revision()).equals(receipt.get("revision").toString()))
                    throw new SignatureException("INVALID_HISTORY");
                if (used != null)
                    used.compatible(signed.json());
                var state = State.valueOf(receipt.get("state").getAsString());
                if (used == null || signed.revision() > used.revision()) {
                    used = signed;
                    latest = state;
                }
                if (state == State.PUBLISHED
                        && (published == null || signed.revision() > published.revision()))
                    published = signed;
                verified.accept(signed, receipt);
            }
        } catch (RuntimeException e) {
            throw new SignatureException("INVALID_HISTORY");
        }
        return new Baseline(used, published, latest);
    }

    /// 目标已有成功记录时拒绝把丢失的元数据当作空站点。
    public boolean recorded(String target, String storage) throws IOException, SignatureException {
        Path root = work.resolve("history").resolve(key);
        if (Files.notExists(root, NOFOLLOW_LINKS))
            return false;
        ScanPaths.check(root);
        try (var directories = Files.newDirectoryStream(root, "revision-*")) {
            for (Path dir : directories) {
                var targets = metadata(dir.resolve("publication.json")).getAsJsonObject("targets");
                if (targets.has(target) && targets.getAsJsonObject(target).has(storage))
                    return true;
            }
        }
        return false;
    }

    /// 元数据有界读取，禁止跨链接。
    private static JsonObject metadata(Path file) throws IOException, SignatureException {
        return JsonParser.parseString(new String(BoundedFiles.read(file, 1024 * 1024), UTF_8)).getAsJsonObject();
    }

    /// 供后续发布服务在持锁且完成对应复验后调用。构建、diff 和 verify 均不登记成功历史。
    public void record(Path output, String target, String storage, State state) throws IOException, GeneralSecurityException {
        var current = SignedManifest.load(output, anchors, url);
        SnapshotVerifier.verify(output, anchors, url, current.raw());
        remember(current, target, storage, state);
        WorkingCopy.published(work, current);
    }

    /// 在工作锁内保存已验签的存储快照。同步不会把已有的公开复验降级。
    public void remember(SignedManifest current, String target, String storage, State state)
            throws IOException, GeneralSecurityException {
        Baseline history = read();
        history.check(current);
        Path root = work.resolve("history").resolve(key);
        ScanPaths.createDirectory(root);
        Path dir = root.resolve("revision-" + current.revision());
        boolean exists = Files.exists(dir, NOFOLLOW_LINKS);
        JsonObject receipt = exists ? metadata(dir.resolve("publication.json")) : new JsonObject();
        receipt.addProperty("url", url);
        receipt.addProperty("revision", current.revision());
        receipt.addProperty("version", current.json().get("version").getAsString());
        receipt.addProperty("manifestSha256", current.hash());
        receipt.addProperty("fileCount", current.json().getAsJsonArray("files").size());
        receipt.addProperty("totalBytes", current.json().getAsJsonArray("files").asList().stream()
                .mapToLong(f -> f.getAsJsonObject().get("size").getAsLong()).sum());
        if (!exists) {
            var diff = ManifestDiff.compare(history.used(), current, "STORED");
            receipt.addProperty("added", diff.added().size());
            receipt.addProperty("removed", diff.removed().size());
            receipt.addProperty("changed", diff.changed().size());
            receipt.addProperty("newLocalBytes", diff.newLocalBytes());
        }
        if (!exists || state == State.PUBLISHED || State.SYNCED.name().equals(receipt.get("state").getAsString()))
            receipt.addProperty("state", state.name());
        if (!receipt.has("targets"))
            receipt.add("targets", new JsonObject());
        JsonObject targets = receipt.getAsJsonObject("targets");
        if (!targets.has(target))
            targets.add(target, new JsonObject());
        JsonObject backends = targets.getAsJsonObject(target);
        if (!backends.has(storage))
            backends.add(storage, new JsonObject());
        JsonObject backend = backends.getAsJsonObject(storage);
        if (!backend.has(state.name()))
            backend.addProperty(state.name(), Instant.now().toString());
        if (exists) {
            Path pending = Files.createTempFile(root, ".publication-", ".tmp");
            try {
                Files.writeString(pending, receipt.toString());
                Files.move(pending, dir.resolve("publication.json"), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(pending);
            }
        } else {
            Path temp = Files.createTempDirectory(root, ".history-");
            Files.write(temp.resolve("manifest.json"), current.raw());
            Files.write(temp.resolve("manifest.json.sig"), current.signature());
            Files.writeString(temp.resolve("publication.json"), receipt.toString());
            Files.move(temp, dir, StandardCopyOption.ATOMIC_MOVE);
        }
    }
}
