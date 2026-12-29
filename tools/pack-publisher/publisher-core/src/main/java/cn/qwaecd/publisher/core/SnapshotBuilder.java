package cn.qwaecd.publisher.core;

import cn.qwaecd.publisher.core.history.ProjectSnapshot;
import cn.qwaecd.publisher.core.history.PublicationHistory;
import cn.qwaecd.publisher.core.history.WorkingCopy;
import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.snapshot.BuildRequest;
import cn.qwaecd.publisher.core.snapshot.ManifestV1;
import cn.qwaecd.publisher.core.snapshot.PackKeys;
import cn.qwaecd.publisher.core.snapshot.PackSource;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;
import cn.qwaecd.publisher.core.snapshot.SnapshotVerifier;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// 构建隔离的候选，验签和复读对象均通过后才替换本工具管理的目标。
@NotNullByDefault
public final class SnapshotBuilder {
    /// 成功产物的标识与实际自托管对象数。
    @NotNullByDefault
    public record Result(long revision, String manifestSha256, int objects, int reusedObjects, boolean unchanged) {
    }

    /// 仅提供一次性构建。
    private SnapshotBuilder() {
    }

    /// 默认复用完全相同的候选，不重新签名。
    public static Result build(BuildRequest request, Map<String, List<PackSource>> sources)
            throws GeneralSecurityException, IOException {
        return build(request, sources, false);
    }

    /// 构建调用方持有工作锁。只有已使用的序号影响自动递增。
    public static Result build(BuildRequest request, Map<String, List<PackSource>> sources, boolean allowUnchanged)
            throws GeneralSecurityException, IOException {
        return build(request, sources, allowUnchanged, ProjectSnapshot.EMPTY);
    }

    /// 只有正式发布后才将本次文件选择用作新的工作基线。
    public static Result build(BuildRequest request, Map<String, List<PackSource>> sources, boolean allowUnchanged,
                               ProjectSnapshot snapshot) throws GeneralSecurityException, IOException {
        Path target = request.output();
        if (target.startsWith(request.input()) || request.input().startsWith(target)
                || target.startsWith(request.work()) || request.work().startsWith(target))
            throw new IOException("OVERLAP");
        List<PublicKey> anchors = new ArrayList<>();
        for (Path key : request.trustedKeys())
            anchors.add(PackKeys.trusted(key));
        var history = new PublicationHistory(request.work(), request.url(), anchors);
        history.checkTransactions(target.getFileName().toString());
        @Nullable SignedManifest used = history.read().used();
        long floor = used == null ? 0 : used.revision();
        boolean auto = request.revision() == 0;
        long revision = auto ? (floor == Long.MAX_VALUE ? floor : floor + 1) : request.revision();
        var copy = WorkingCopy.at(request.work(), request.url(), request.input());
        @Nullable String baseHash = copy.hash();
        if (baseHash != null && (used == null || !baseHash.equals(used.hash())))
            throw new VersionConflict("SYNC_REQUIRED");
        byte @Unmodifiable [] proposed = ManifestV1.encode(request, sources, revision, baseHash);
        JsonObject content = SignedManifest.parse(proposed);
        if (used != null)
            used.compatible(content);
        @Nullable SignedManifest current = SnapshotVerifier.existing(request, anchors, used);
        @Nullable SignedManifest reuse = null;
        if (!allowUnchanged) {
            if (current != null && current.revision() >= floor && (auto || current.revision() == revision)
                    && (current.revision() > floor ? Objects.equals(current.baseHash(), baseHash)
                    : current.hash().equals(Objects.requireNonNull(used).hash()))
                    && current.sameContent(content))
                reuse = current;
            else if (used != null && (auto || floor == revision) && used.sameContent(content))
                reuse = used;
        }
        if (reuse == null && revision <= floor)
            throw new VersionConflict("REVISION_CONFLICT");
        byte @Unmodifiable [] raw = reuse == null ? proposed : reuse.raw();
        byte @Unmodifiable [] signature = reuse == null
                ? PackKeys.sign(request.privateKey(), request.url(), raw) : reuse.signature();
        PackKeys.verify(anchors, request.url(), raw, signature);
        @Nullable var editor = AuthoringInstance.inspect(request.input(), request.url(), anchors, false);
        if (editor != null) {
            if (used == null || baseHash == null || editor.installed().revision() > used.revision())
                throw new VersionConflict("SYNC_REQUIRED");
            editor.checkRemote(request.url(), used);
            editor.checkSignature(request.url(), raw, signature);
            editor.checkLoader(request.loaderVersion());
        }
        if (current != null && reuse == current) {
            // 即使使用快速属性索引，自托管文件也不能静默跳过内容校验。
            Set<String> local = new HashSet<>();
            for (var entry : request.scan().files()) {
                if (entry.status().equals("candidate") && sources.getOrDefault(entry.path(), List.of()).isEmpty()) {
                    String hash = Objects.requireNonNull(entry.sha256());
                    Path input = request.input().resolve(entry.path());
                    if (!ScanPaths.check(input).isRegularFile() || Files.mismatch(input, target.resolve(ManifestV1.object(hash))) != -1)
                        throw new IOException("INPUT_CHANGED");
                    local.add(hash);
                }
            }
            // 复用草稿也可能有新出现但未勾选的文件。只刷新草稿归属，不改动已采用版本。
            if (current.revision() > floor)
                copy.built(current.hash(), snapshot);
            return new Result(current.revision(), current.hash(), local.size(), local.size(), true);
        }
        Path temp = request.work().resolve("temp");
        ScanPaths.createDirectory(temp);
        Path stage = Files.createTempDirectory(temp, "build-");
        try {
            Set<String> copied = new HashSet<>();
            int reusedObjects = 0;
            for (var entry : request.scan().files()) {
                if (!entry.status().equals("candidate"))
                    continue;
                if (!ScanPaths.valid(entry.path()))
                    throw new IOException("INVALID_PATH");
                if (!sources.getOrDefault(entry.path(), List.of()).isEmpty()) {
                    if (entry.modIds() == null || entry.reason().equals("FORCE_LOCAL"))
                        throw new IOException("INVALID_SOURCE");
                    continue;
                }
                Path file = request.input().resolve(entry.path());
                if (!ScanPaths.check(file).isRegularFile())
                    throw new IOException("NOT_FILE");
                String hash = Objects.requireNonNull(entry.sha256());
                Path object = stage.resolve(ManifestV1.object(hash));
                Files.createDirectories(object.getParent());
                Path prior = target.resolve(ManifestV1.object(hash));
                if (current != null && !copied.contains(hash) && Files.isRegularFile(prior, NOFOLLOW_LINKS)) {
                    if (Files.mismatch(file, prior) != -1)
                        throw new IOException("INPUT_CHANGED");
                    Files.copy(prior, object, NOFOLLOW_LINKS);
                    copied.add(hash);
                    reusedObjects++;
                    continue;
                }
                // 同摘要的其他输入也要重新读取，避免扫描后内容变化被去重掩盖。
                try (var in = Files.newInputStream(file, NOFOLLOW_LINKS);
                     var out = copied.add(hash) ? Files.newOutputStream(object, StandardOpenOption.CREATE_NEW)
                             : java.io.OutputStream.nullOutputStream()) {
                    var digest = MessageDigest.getInstance("SHA-256");
                    long size = new DigestInputStream(in, digest).transferTo(out);
                    if (size != entry.size() || !hash.equals(HexFormat.of().formatHex(digest.digest())))
                        throw new IOException("INPUT_CHANGED");
                }
            }
            Files.write(stage.resolve("manifest.json"), raw, StandardOpenOption.CREATE_NEW);
            Files.write(stage.resolve("manifest.json.sig"), signature, StandardOpenOption.CREATE_NEW);
            String fingerprint = SnapshotVerifier.verify(stage, anchors, request.url(), raw);
            if (reuse == null)
                copy.built(fingerprint, snapshot);
            install(request, stage, anchors, fingerprint, used);
            return new Result(reuse == null ? revision : reuse.revision(), fingerprint, copied.size(),
                    reusedObjects, reuse != null);
        } finally {
            if (Files.exists(stage, NOFOLLOW_LINKS))
                discard(stage);
        }
    }

    /// 先核对候选记录及旧目录，再以同一文件系统内的目录移动切换。写记录失败时回退。
    private static void install(BuildRequest request, Path stage, List<PublicKey> anchors, String fingerprint, @Nullable SignedManifest history)
            throws IOException, GeneralSecurityException {
        Path target = request.output();
        ScanPaths.createDirectory(Objects.requireNonNull(target.getParent()));
        Path records = request.work().resolve("candidates");
        ScanPaths.createDirectory(records);
        Path record = records.resolve(target.getFileName() + ".sha256");
        Path previous = stage.resolveSibling("old-" + UUID.randomUUID());
        boolean replace = Files.exists(target, NOFOLLOW_LINKS);
        if (replace)
            SnapshotVerifier.existing(request, anchors, history);
        Path pending = Files.createTempFile(records, "candidate-", ".tmp");
        try {
            Files.writeString(pending, fingerprint);
            if (replace)
                Files.move(target, previous, StandardCopyOption.ATOMIC_MOVE);
            try {
                Files.move(stage, target, StandardCopyOption.ATOMIC_MOVE);
                try {
                    Files.move(pending, record, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    Files.move(target, stage, StandardCopyOption.ATOMIC_MOVE);
                    throw e;
                }
            } catch (IOException e) {
                if (replace && Files.notExists(target, NOFOLLOW_LINKS))
                    Files.move(previous, target, StandardCopyOption.ATOMIC_MOVE);
                throw e;
            }
        } finally {
            Files.deleteIfExists(pending);
        }
        if (replace) {
            try {
                discard(previous);
            } catch (IOException ignored) {
                // 新记录已提交。占用中的旧对象保留在私有临时区，不能报告为候选切换失败。
            }
        }
    }

    /// 只清理本次创建的私有临时树或经过完整复验的旧候选。
    private static void discard(Path root) throws IOException {
        try (var tree = Files.walk(root)) {
            for (Path path : tree.sorted(Comparator.reverseOrder()).toList())
                Files.delete(path);
        }
    }
}
