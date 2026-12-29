package cn.qwaecd.publisher.core.sync;

import cn.qwaecd.publisher.core.AuthoringInstance;
import cn.qwaecd.publisher.core.MetadataPair;
import cn.qwaecd.publisher.core.RemoteOptions;
import cn.qwaecd.publisher.core.RemoteVerification;
import cn.qwaecd.publisher.core.StorageBackend;
import cn.qwaecd.publisher.core.history.ProjectSnapshot;
import cn.qwaecd.publisher.core.history.PublicationHistory;
import cn.qwaecd.publisher.core.history.WorkingCopy;
import cn.qwaecd.publisher.core.scan.PackScanner;
import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.scan.ScanRequest;
import cn.qwaecd.publisher.core.snapshot.ManifestDiff;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.SignatureException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/// 项目同步只从选中的存储读签名清单及内容，不依赖已有产物、私钥、公开缓存或平台查询密钥。
@NotNullByDefault
public record ProjectSync(Path work, String target, String storage, String destination, String url,
                          @Unmodifiable List<PublicKey> keys, ScanRequest input, String id, String minecraft,
                          String loader, String loaderVersion, String name, String version, ProjectSnapshot snapshot) {
    /// 固定本次会话的信任来源。
    public ProjectSync {
        keys = List.copyOf(keys);
    }

    /// 提供离线恢复入口。无需等待云端凭据、网络或输入扫描可用。
    public static JsonObject local(Path work, String url, Path input) throws IOException, GeneralSecurityException {
        return SyncFiles.status(WorkingCopy.at(work, url, input));
    }

    /// 恢复备份只更改工作目录并保留已用序号，不能使旧版本重新获得发布权限。
    public static JsonObject restore(Path work, String url, String target, List<PublicKey> keys, ScanRequest input,
                                     String backup) throws IOException, GeneralSecurityException {
        ScanPaths.createDirectory(work);
        try (var channel = FileChannel.open(work.resolve("work.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
             @Nullable var lock = channel.tryLock()) {
            if (lock == null)
                throw new OverlappingFileLockException();
            new PublicationHistory(work, url, keys).checkPublications(target);
            @Nullable var instance = AuthoringInstance.inspect(input.root(), url, keys, false);
            try (@Nullable var lease = instance == null ? null : instance.lock(backup)) {
                SyncFiles.restore(WorkingCopy.at(work, url, input.root()), input, backup);
            }
            var result = new JsonObject();
            result.addProperty("state", "RESTORED");
            return result;
        }
    }

    /// 检查更新无需工作锁，不创建文件。实际应用时在锁内重建整个计划。
    public JsonObject inspect(StorageBackend backend, Consumer<String> progress, boolean summary)
            throws IOException, GeneralSecurityException {
        var result = local(work, url, input.root());
        if (result.has("state"))
            return result;
        @Nullable var versions = versions(backend);
        if (versions != null) {
            var view = summary ? SyncPlan.summary(versions.base(), versions.remote()) : plan(versions, progress).view();
            // 安装清单可以用于三方比较。首次采用还要写入项目回执，即使远端恰好等于安装版本。
            if (versions.first() && "CURRENT".equals(view.get("state").getAsString()))
                view.addProperty("state", "UNTRACKED");
            view.asMap().forEach(result::add);
        } else {
            result.addProperty("state", "EMPTY");
        }
        return result;
    }

    /// 核对当前计划，不能把上一次预览的编号套在另一个工作目录或另一组远端文件上。
    private SyncPlan checked(StorageBackend backend, Consumer<String> progress, String token)
            throws IOException, GeneralSecurityException {
        @Nullable var versions = versions(backend);
        if (versions == null)
            throw new VersionConflict("SYNC_CHANGED");
        var plan = plan(versions, progress);
        if (!plan.token().equals(token))
            throw new VersionConflict("SYNC_CHANGED");
        return plan;
    }

    /// 只允许预览计划内可比较的配置，不接受请求指定的本地路径或远端地址。
    public JsonObject detail(StorageBackend backend, Consumer<String> progress, String token, int index)
            throws IOException, GeneralSecurityException {
        @Unmodifiable List<SyncPlan.Item> items = checked(backend, progress, token).items();
        if (index <= 0 || index > items.size() || !(items.get(index - 1) instanceof SyncPlan.FileChange file))
            throw new VersionConflict("SYNC_DETAIL");
        return ConfigComparison.compare(backend, input.root(), file);
    }

    /// 在锁内重做比较。所有对象验证通过且两端仍符合预览时才切换工作文件。
    public JsonObject apply(StorageBackend backend, RemoteOptions options, String token, Map<Integer, String> choices,
                            Consumer<String> progress) throws IOException, GeneralSecurityException, InterruptedException {
        ScanPaths.createDirectory(work);
        @Nullable var instance = AuthoringInstance.inspect(input.root(), url, keys, false);
        try (var channel = FileChannel.open(work.resolve("work.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
             @Nullable var lock = channel.tryLock();
             @Nullable var lease = instance == null ? null : instance.lock(null)) {
            if (lock == null)
                throw new OverlappingFileLockException();
            var plan = checked(backend, progress, token);
            @Unmodifiable List<SyncPlan.Item> selected = plan.resolve(choices);
            var copy = WorkingCopy.at(work, url, input.root());
            if (plan.remote().hash().equals(copy.hash()))
                return plan.view();
            var files = SyncFiles.create(copy, input, selected);
            try (var downloads = new RemoteVerification(options)) {
                for (var change : files.changes()) {
                    if (change.after() != null) {
                        progress.accept(change.path());
                        downloads.download(backend, Objects.requireNonNull(plan.team().get(change.path())),
                                files.incoming(change.path()));
                    }
                }
                files.validateIncoming(plan.team());
                checked(backend, progress, token);
                files.begin(plan.remote().hash());
            } catch (IOException | GeneralSecurityException | InterruptedException | RuntimeException e) {
                files.discard();
                throw e;
            }
            try {
                files.install(plan.emptyDirectories());
                var history = new PublicationHistory(work, url, keys);
                history.remember(plan.remote(), target, storage, PublicationHistory.State.SYNCED);
                copy.adopt(plan.remote(), plan.merged(snapshot, selected, input.include()));
                files.finish();
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                try {
                    files.rollback();
                } catch (IOException | GeneralSecurityException | RuntimeException failure) {
                    throw new VersionConflict("SYNC_RECOVERY");
                }
                throw e;
            }
            var result = plan.view();
            result.addProperty("state", "SYNCED");
            result.addProperty("backup", files.directory().getFileName().toString());
            result.addProperty("updated", files.changes().size());
            return result;
        }
    }

    /// 本次检查实际采用的工作基线与存储端的签名材料。
    @NotNullByDefault
    private record Versions(@Nullable SignedManifest base, SignedManifest remote, String key, boolean first) {
    }

    /// 必须区分没有任何发布和既有站点丢失清单。历史只提供序号下限，具体输入目录单独核对。
    private @Nullable Versions versions(StorageBackend backend)
            throws IOException, GeneralSecurityException {
        var history = new PublicationHistory(work, url, keys);
        history.checkTransactions(target);
        var copy = WorkingCopy.at(work, url, input.root());
        @Nullable String expected = copy.hash();
        var adopted = new AtomicReference<@Nullable SignedManifest>();
        var known = history.read((manifest, receipt) -> {
            if (manifest.hash().equals(expected))
                adopted.set(manifest);
        });
        if (expected != null && adopted.get() == null)
            throw new SignatureException("INVALID_BASE");
        @Nullable var instance = AuthoringInstance.inspect(input.root(), url, keys, false);
        var metadata = MetadataPair.read(backend);
        if (metadata.absent()) {
            if (instance != null || history.recorded(target, storage))
                throw new VersionConflict("REMOTE_METADATA_LOST");
            return null;
        }
        var remote = metadata.verified(keys, url);
        remote.checkIdentity(id, minecraft, loader, loaderVersion);
        known.check(remote);
        boolean first = false;
        if (instance != null) {
            instance.checkRemote(url, remote);
            instance.installed().checkIdentity(id, minecraft, loader, loaderVersion);
            @Nullable var previous = adopted.get();
            first = previous == null || previous.revision() < instance.installed().revision();
            if (first)
                adopted.set(instance.installed());
        }
        return new Versions(adopted.get(), remote, copy.key(), first);
    }

    /// 扫描与版本检查分离，避免打开已有签名包时依赖原始游戏目录。
    private SyncPlan plan(Versions versions, Consumer<String> progress)
            throws IOException, GeneralSecurityException {
        if (input.root().startsWith(work) || work.startsWith(input.root()))
            throw new VersionConflict("SYNC_PATH");
        var scan = PackScanner.scan(input, progress);
        var empty = new java.util.TreeSet<String>();
        var paths = ManifestDiff.index(versions.remote()).keySet();
        for (var error : scan.errors()) {
            if (error.code().equals("EMPTY_SCAN"))
                continue;
            // 首次接手时允许缺少可由清单还原的输入。已有工作副本缺失整个目录时，不能推断为主动删除。
            if (!error.code().equals("MISSING") || error.path() == null)
                throw new VersionConflict("SYNC_SCAN");
            String include = error.path();
            if (!input.include().contains(include) || !ScanPaths.writable(input, include))
                throw new VersionConflict("SYNC_PATH");
            if (snapshot.omitted().contains(include))
                continue;
            if (versions.base() != null && (!versions.first() || ManifestDiff.index(versions.base()).keySet().stream()
                    .anyMatch(path -> path.equals(include) || path.startsWith(include + "/"))))
                throw new VersionConflict("SYNC_SCAN", include);
            if (paths.contains(include) || paths.stream().anyMatch(path -> path.startsWith(include + "/")))
                continue;
            // 只补建明确的空目录。不能把自定义的、尚不存在的单文件误建成文件夹。
            if (!input.directories().contains(include) && !Set.of("config", "defaultconfigs", "kubejs", "scripts",
                    "resourcepacks", "shaderpacks").contains(include))
                throw new VersionConflict("SYNC_SCAN");
            empty.add(include);
        }
        String context = new Gson().toJson(List.of(target, destination, versions.key(), loaderVersion, input.include(),
                input.exclude(), input.directories(), input.rules(), input.defaultRequired(), input.forceLocal(),
                input.optional().stream().sorted().toList(), input.required().stream().sorted().toList(),
                new java.util.TreeMap<>(snapshot.defaults()), snapshot.omitted().stream().sorted().toList()));
        return SyncPlan.compare(versions.base(), versions.remote(), scan, versions.first() ? "instance:" + context : context, empty, name, version,
                loaderVersion, snapshot.omitted());
    }
}
