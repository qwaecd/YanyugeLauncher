package cn.qwaecd.publisher.core.publish;

import cn.qwaecd.publisher.core.MetadataPair;
import cn.qwaecd.publisher.core.RemoteFailure;
import cn.qwaecd.publisher.core.RemoteOptions;
import cn.qwaecd.publisher.core.RemoteVerification;
import cn.qwaecd.publisher.core.SnapshotChecks;
import cn.qwaecd.publisher.core.StorageBackend;
import cn.qwaecd.publisher.core.history.PublicationHistory;
import cn.qwaecd.publisher.core.history.TransactionPaths;
import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.snapshot.ManifestDiff;
import cn.qwaecd.publisher.core.snapshot.ManifestV1;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;
import cn.qwaecd.publisher.core.snapshot.SnapshotVerifier;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import com.google.gson.JsonObject;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;

import static cn.qwaecd.publisher.core.MetadataPair.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/// 单发布者协议。只对经过项目身份、历史和外部公钥校验的快照开放。
@NotNullByDefault
public record Publication(Path output, Path work, String target, String storage, String destination,
                          String url, @Unmodifiable List<PublicKey> keys, boolean storageOnly,
                          boolean full, int concurrency) {
    /// 预演与正式执行共用的计划。保留两端原始元数据的摘要，缺失项与半对签名状态可区分。
    /// 目的地包含本地绝对路径或存储连接信息，调用方只能在进程内比较，不能直接发给浏览器。
    @NotNullByDefault
    public record Plan(String target, String destination, String url, boolean storageOnly,
                       String manifest, String signature, @Nullable String previous, @Nullable String previousSignature,
                       boolean recovering, @Unmodifiable Set<String> uploads) {
        /// 不允许确认之后的调用者更改上传集合。
        public Plan {
            uploads = Set.copyOf(uploads);
        }
    }

    /// 可选的交互入口。回调在执行发布的线程上同步调用。
    @NotNullByDefault
    public interface Listener {
        /// 在第一个对象写入或事务创建之前核对精确计划。抛出异常将中止本次操作。
        void planned(Plan plan) throws IOException;

        /// 上传只统计已复验对象，阶段没有可靠总数时 total 为零。
        void progress(String phase, int completed, int total);
    }

    /// 只有 PUBLISH 能获得写入权限，新增模式必须单独指定处理流程。
    @NotNullByDefault
    public enum Mode {
        /// 查询存储和公开站点。
        STATUS,
        /// 仅读取并生成上传计划。
        PREVIEW,
        /// 持锁复核并发布。
        PUBLISH
    }

    /// 非交互调用使用默认网络策略。
    public JsonObject run(StorageBackend backend, SnapshotChecks checks, Mode mode)
            throws IOException, GeneralSecurityException, InterruptedException {
        return run(backend, checks, mode, RemoteOptions.DEFAULT, null);
    }

    /// 交互式发布在持锁复验之后、任何存储写入之前重新计算并核对计划。
    public JsonObject run(StorageBackend backend, SnapshotChecks checks, Mode mode, RemoteOptions options,
                          @Nullable Listener listener) throws IOException, GeneralSecurityException, InterruptedException {
        return switch (mode) {
            case STATUS, PREVIEW -> execute(backend, checks.current(), mode, options, listener);
            case PUBLISH -> publish(backend, checks, options, listener);
        };
    }

    /// 只有显式发布会创建工作锁并复验候选目录。
    private JsonObject publish(StorageBackend backend, SnapshotChecks checks, RemoteOptions options,
                               @Nullable Listener listener) throws IOException, GeneralSecurityException, InterruptedException {
        ScanPaths.createDirectory(work);
        try (var channel = FileChannel.open(work.resolve("work.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             @Nullable FileLock lock = channel.tryLock()) {
            if (lock == null)
                throw new OverlappingFileLockException();
            SnapshotVerifier.verify(output, keys, url, checks.current().raw());
            return execute(backend, checks.current(), Mode.PUBLISH, options, listener);
        }
    }

    /// 元数据切换是最后一步，任何对象验证失败均不得提交。
    private JsonObject execute(StorageBackend backend, SignedManifest candidate, Mode mode,
                               RemoteOptions options, @Nullable Listener listener)
            throws IOException, GeneralSecurityException, InterruptedException {
        var history = new PublicationHistory(work, url, keys);
        if (mode != Mode.STATUS && !Files.notExists(TransactionPaths.pending(work), NOFOLLOW_LINKS))
            throw new VersionConflict("SYNC_RECOVERY");
        history.read().check(candidate);
        var journal = new PublishJournal(work, url, target, destination, keys, candidate);
        var initial = MetadataPair.read(backend);
        var result = new JsonObject();
        result.addProperty("target", target);
        result.addProperty("revision", candidate.revision());
        result.addProperty("version", candidate.json().get("version").getAsString());
        result.addProperty("manifestSha256", candidate.hash());
        if (mode == Mode.STATUS)
            return status(result, history, initial, candidate, options);
        @Nullable Path pending = journal.resume(initial);
        result.addProperty("recovering", pending != null);
        boolean same = initial.same(MetadataPair.of(candidate));
        if (pending == null) {
            if (initial.absent()) {
                if (history.recorded(target, storage))
                    throw new VersionConflict("REMOTE_METADATA_LOST");
            } else {
                var previous = initial.verified(keys, url);
                result.addProperty("storageRevision", previous.revision());
                new PublicationHistory.Baseline(previous, null).check(candidate);
                // 同一份原始清单可能已由另一把可信密钥签署。
                if (Arrays.equals(previous.raw(), candidate.raw())) {
                    same = true;
                    candidate = previous;
                } else if (!previous.hash().equals(candidate.baseHash()))
                    throw new VersionConflict("SYNC_REQUIRED");
            }
        }
        result.addProperty("metadataUnchanged", same);
        var uploads = plan(backend, candidate, result, initial, pending != null, listener);
        if (mode != Mode.PUBLISH) {
            result.addProperty("state", "DRY_RUN");
            return result;
        }
        upload(backend, uploads, listener);
        if (listener != null)
            listener.progress("storage", 0, 0);
        if (!same && pending == null) {
            requireSame(backend, initial);
            pending = journal.begin(initial);
        }
        requireSame(backend, initial);
        if (!same) {
            Path dir = Objects.requireNonNull(pending).resolve("candidate");
            if (!Arrays.equals(initial.signature(), candidate.signature())) {
                backend.put(SIGNATURE, dir.resolve(SIGNATURE), SignedManifest.digest(candidate.signature()));
                requireSame(backend, new MetadataPair(initial.raw(), candidate.signature()));
            }
            backend.put(MANIFEST, dir.resolve(MANIFEST), candidate.hash());
        }
        requireSame(backend, MetadataPair.of(candidate));
        record(history, candidate, PublicationHistory.State.STORED);
        if (pending != null)
            journal.finish(pending);
        result.addProperty("state", "STORED");
        result.addProperty("publicVerified", false);
        if (!storageOnly) {
            if (listener != null)
                listener.progress("public", 0, 0);
            for (int attempt = 0; attempt < 3; attempt++) {
                try {
                    RemoteVerification.check(url, candidate, true, options);
                    result.addProperty("publicVerified", true);
                    break;
                } catch (IOException | GeneralSecurityException failure) {
                    if (attempt < 2)
                        Thread.sleep(500L << attempt);
                    else
                        publicError(result, failure);
                }
            }
            if (result.get("publicVerified").getAsBoolean()) {
                record(history, candidate, PublicationHistory.State.PUBLISHED);
                result.addProperty("state", "PUBLISHED");
            } else {
                result.addProperty("publicPending", true);
            }
        }
        Path reports = work.resolve("reports/publish");
        ScanPaths.createDirectory(reports);
        Files.writeString(reports.resolve(UUID.randomUUID() + ".json"), result.toString(), CREATE_NEW);
        return result;
    }

    /// 防止磁盘产物被替换后误登记别的版本。
    private void record(PublicationHistory history, SignedManifest candidate, PublicationHistory.State state)
            throws IOException, GeneralSecurityException {
        SnapshotVerifier.verify(output, keys, url, candidate.raw());
        history.record(output, target, storage, state);
    }

    /// 每次切换之前及之后均校验原始字节。
    private static void requireSame(StorageBackend backend, MetadataPair expected) throws IOException {
        if (!MetadataPair.read(backend).same(expected))
            throw new VersionConflict("REMOTE_CHANGED");
    }

    /// 只在最终失败时写入安全诊断，不保存 URL 或底层异常。
    private static void publicError(JsonObject result, Exception failure) {
        if (failure instanceof RemoteFailure.Unavailable network)
            result.add("publicError", new com.google.gson.Gson().toJsonTree(network.failure));
        else if (failure instanceof RemoteFailure.Mismatch mismatch)
            result.add("publicError", new com.google.gson.Gson().toJsonTree(mismatch.failure));
    }

    /// 查询不尝试修复半对元数据。
    private JsonObject status(JsonObject result, PublicationHistory history, MetadataPair pair, SignedManifest candidate,
                              RemoteOptions options)
            throws IOException, InterruptedException {
        result.addProperty("storageConnected", true);
        try {
            history.checkTransactions(target);
            result.addProperty("pendingTransaction", false);
        } catch (VersionConflict e) {
            result.addProperty("pendingTransaction", true);
        }
        if (pair.absent())
            result.addProperty("storageState", "MISSING");
        else {
            try {
                var remote = pair.verified(keys, url);
                result.addProperty("storageRevision", remote.revision());
                result.addProperty("storageVersion", remote.json().get("version").getAsString());
                result.addProperty("storageState", Arrays.equals(candidate.raw(), remote.raw()) ? "SYNCED" : "DIFFERENT");
            } catch (GeneralSecurityException e) {
                result.addProperty("storageState", "INVALID");
            }
        }
        try {
            var remote = RemoteVerification.metadata(url, keys, options);
            result.addProperty("publicRevision", remote.revision());
            result.addProperty("publicVersion", remote.json().get("version").getAsString());
            result.addProperty("publicState", Arrays.equals(candidate.raw(), remote.raw()) ? "SYNCED" : "DIFFERENT");
        } catch (GeneralSecurityException e) {
            result.addProperty("publicState", "INVALID");
            publicError(result, e);
        } catch (IOException e) {
            result.addProperty("publicState", "UNAVAILABLE");
            publicError(result, e);
        }
        return result;
    }

    /// 按摘要去重的上传项。
    @NotNullByDefault
    private record ObjectFile(String key, String hash, long size) {
        /// 无可靠摘要或要求完整验证时流式复算。
        boolean matches(StorageBackend backend, boolean full) throws IOException, GeneralSecurityException {
            StorageBackend.@Nullable Stat stat = backend.stat(key);
            if (stat == null || stat.size() != size)
                return false;
            if (!full && stat.sha256() != null)
                return hash.equals(stat.sha256());
            try (var input = new DigestInputStream(backend.read(key), MessageDigest.getInstance("SHA-256"))) {
                return input.transferTo(OutputStream.nullOutputStream()) == size
                        && hash.equals(HexFormat.of().formatHex(input.getMessageDigest().digest()));
            }
        }
    }

    /// 只读比对对象，并在任何写入之前交由调用者复核完整计划。
    private @Unmodifiable List<ObjectFile> plan(StorageBackend backend, SignedManifest manifest, JsonObject result,
                                               MetadataPair initial, boolean recovering, @Nullable Listener listener)
            throws IOException, GeneralSecurityException {
        var unique = new HashSet<String>();
        var uploads = new ArrayList<ObjectFile>();
        long skipped = 0;
        for (var entry : manifest.json().getAsJsonArray("files")) {
            var file = entry.getAsJsonObject();
            var hash = file.get("sha256").getAsString();
            if (!ManifestDiff.local(file) || !unique.add(hash))
                continue;
            var object = new ObjectFile(ManifestV1.object(hash), hash, file.get("size").getAsLong());
            if (object.matches(backend, full))
                skipped += object.size;
            else
                uploads.add(object);
        }
        result.addProperty("uploadObjects", uploads.size());
        result.addProperty("uploadBytes", uploads.stream().mapToLong(ObjectFile::size).sum());
        result.addProperty("skipObjects", unique.size() - uploads.size());
        result.addProperty("skipBytes", skipped);
        if (listener != null) {
            var hashes = new HashSet<String>();
            uploads.forEach(object -> hashes.add(object.hash()));
            listener.planned(new Plan(target, destination, url, storageOnly, manifest.hash(),
                    SignedManifest.digest(manifest.signature()),
                    initial.raw() == null ? null : SignedManifest.digest(initial.raw()),
                    initial.signature() == null ? null : SignedManifest.digest(initial.signature()), recovering, hashes));
        }
        return List.copyOf(uploads);
    }

    /// 仅上传通过确认的对象，写后逐一复验。
    private void upload(StorageBackend backend, @Unmodifiable List<ObjectFile> uploads, @Nullable Listener listener)
            throws IOException, GeneralSecurityException, InterruptedException {
        if (uploads.isEmpty())
            return;
        if (listener != null)
            listener.progress("upload", 0, uploads.size());
        var pool = Executors.newFixedThreadPool(Math.min(64, concurrency));
        var finished = new ExecutorCompletionService<Boolean>(pool);
        try {
            int sent = 0;
            for (int done = 0; done < uploads.size(); done++) {
                while (sent < uploads.size() && sent - done < Math.min(64, concurrency)) {
                    var item = uploads.get(sent++);
                    finished.submit(() -> {
                        backend.put(item.key, output.resolve(item.key), item.hash);
                        if (!item.matches(backend, true))
                            throw new SignatureException("OBJECT_MISMATCH");
                        return true;
                    });
                }
                finished.take().get();
                if (listener != null)
                    listener.progress("upload", done + 1, uploads.size());
            }
        } catch (ExecutionException e) {
            if (e.getCause() instanceof GeneralSecurityException invalid)
                throw invalid;
            if (e.getCause() instanceof IOException failure)
                throw failure;
            throw new IOException("UPLOAD_FAILED");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
        }
    }
}
