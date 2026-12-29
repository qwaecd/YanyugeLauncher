package cn.qwaecd.publisher.cli.project;

import cn.qwaecd.publisher.core.AuthoringInstance;
import cn.qwaecd.publisher.core.sync.ProjectSync;
import cn.qwaecd.publisher.core.scan.ScanRequest;
import cn.qwaecd.publisher.core.publish.Publication;
import cn.qwaecd.publisher.core.history.PublicationHistory;
import cn.qwaecd.publisher.core.RemoteFailure;
import cn.qwaecd.publisher.core.RemoteOptions;
import cn.qwaecd.publisher.core.SnapshotChecks;
import cn.qwaecd.publisher.core.StorageBackend;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;
import cn.qwaecd.publisher.storage.CosStorage;
import cn.qwaecd.publisher.storage.LocalStorage;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/// 命令行和本机界面共用的单目标读取、复验与发布。只装载可信公钥，不读取签名私钥或输入文件。
@NotNullByDefault
public final class ReleaseTarget {
    /// 主配置所在的项目根目录。
    private final Path base;
    /// 经校验的配置，仅供进程内组装请求。
    private final JsonObject config;
    /// 以完整 URL 隔离的历史与事务目录。
    private final Path work;
    /// 目标使用的独立存储定义。
    private final JsonObject connection;
    /// 签名验证使用的全部公钥。
    private final @Unmodifiable List<PublicKey> keys;
    /// 供绑定入口在锁内复用已经加载的公钥。
    private final ProjectIdentity identity;
    /// 命名目标。
    public final String name;
    /// 该目标的产物目录。
    public final Path output;
    /// 签名绑定的原始订阅地址。
    public final String url;
    /// 只承诺存储复验的中转目标。
    public final boolean storageOnly;
    /// 配置中选定的存储名称。
    final String storage;
    /// 目标下的对象前缀。
    private final String prefix;

    /// 已知错误的稳定退出码和可对外显示的诊断，不保留 SDK 的底层异常消息。
    @NotNullByDefault
    public static final class Failure extends IOException {
        /// 命令行退出码。
        public final int exit;
        /// 机器可读原因。
        public final String code;

        /// 只接受本地定义的中文提示。
        public Failure(int exit, String code, String message) {
            super(message);
            this.exit = exit;
            this.code = code;
        }
    }

    /// 仅通过本目标的可信身份修改组包绑定。
    public JsonObject bind(InstanceBinding binding, @Nullable Path root) throws IOException {
        return binding.change(identity, root);
    }

    /// 从同一份已校验配置解析路径和网络目标。连接在调用 publish 时才打开。
    public ReleaseTarget(Path file, JsonObject config) throws IOException, GeneralSecurityException {
        this.config = config;
        base = Objects.requireNonNull(file.getParent());
        work = base.resolve(".publisher");
        name = config.getAsJsonObject("publish").get("target").getAsString();
        var target = config.getAsJsonObject("targets").getAsJsonObject(name);
        identity = new ProjectIdentity(file, config);
        url = identity.url;
        storage = target.get("storage").getAsString();
        prefix = target.get("prefix").getAsString();
        storageOnly = target.get("verification").getAsString().equals("storage");
        connection = config.getAsJsonObject("storage").getAsJsonObject(storage);
        output = base.resolve(config.getAsJsonObject("output").get("directory").getAsString()).resolve(name).normalize();
        keys = identity.keys;
    }

    /// 发布目标的可信公钥独立核验实例，不接受标记或浏览器提供的新公钥。
    public @Nullable AuthoringInstance instance(Path root, boolean required) throws VersionConflict {
        return identity.instance(root, required);
    }

    /// 网络参数只作用于当前调用，不改变全局代理或超时。
    public RemoteOptions options(@Nullable InetSocketAddress proxy) {
        var verify = config.getAsJsonObject("verify");
        return new RemoteOptions(verify.get("connect_timeout_seconds").getAsInt(),
                verify.get("request_timeout_seconds").getAsInt(), verify.get("read_timeout_seconds").getAsInt(), proxy);
    }

    /// 显示目标时不含存储凭据或本机绝对路径。
    public String displayDestination() {
        if (connection.has("root")) {
            Path site = localRoot().resolve(prefix).normalize();
            return site.startsWith(base) ? "本地 · " + base.relativize(site).toString().replace('\\', '/')
                    : "外部本地目录 · " + storage + " / " + prefix;
        }
        return "COS · " + connection.get("region").getAsString() + " / " + connection.get("bucket").getAsString() + "/" + prefix;
    }

    /// 不要求存在候选目录，可用于首次构建及重启时的恢复提示。
    public PublicationHistory.Summary history() throws IOException, GeneralSecurityException {
        return new PublicationHistory(work, url, keys).summary(name);
    }

    /// 校验本地候选、签名、组件以及已用序号。
    public SnapshotChecks checks() throws IOException, GeneralSecurityException {
        var game = config.getAsJsonObject("game");
        return new SnapshotChecks(output, work, url, keys, config.getAsJsonObject("pack").get("id").getAsString(),
                game.get("minecraft").getAsString(), game.get("loader").getAsString(), game.get("loader_version").getAsString());
    }

    /// 共享配置中的存储根已由 Configuration 换算为项目相对路径。
    private Path localRoot() {
        return base.resolve(connection.get("root").getAsString()).normalize();
    }

    /// 预演、状态和正式发布共用连接工厂与保护规则。只在选中 COS 时取对应凭据。
    public JsonObject publish(Configuration connections, SnapshotChecks checks, Publication.Mode mode,
                       RemoteOptions options, Publication.@Nullable Listener listener)
            throws InterruptedException, GeneralSecurityException, VersionConflict, Failure, RemoteFailure.Unavailable {
        var upload = config.getAsJsonObject("upload");
        return connected(connections, options, (backend, destination) -> {
            var service = new Publication(output, work, name, storage, destination, url, keys,
                    storageOnly, upload.get("verification").getAsString().equals("full"), upload.get("concurrency").getAsInt());
            return service.run(backend, checks, mode, options, listener);
        });
    }

    /// 同步直接采用存储端的最新签名清单，包括尚未公开复验的版本。
    public JsonObject sync(Configuration connections, ScanRequest input, RemoteOptions options, Consumer<String> progress,
                    SyncRequest request)
            throws InterruptedException, GeneralSecurityException, VersionConflict, Failure, RemoteFailure.Unavailable {
        @Nullable var editor = instance(input.root(), connections.settings.bound);
        try {
            if (request.backup() != null)
                return ProjectSync.restore(work, url, name, keys, input, request.backup());
            var local = ProjectSync.local(work, url, input.root());
            if (local.has("state") && request.plan() == null)
                return local;
        } catch (OverlappingFileLockException e) {
            throw new Failure(12, "WORK_LOCKED", "工作目录已被占用");
        } catch (VersionConflict e) {
            throw e;
        } catch (IOException e) {
            throw new Failure(6, "SYNC_BACKUP_FAILED", "无法读取或恢复项目备份。请保留工作目录，检查权限与文件占用。");
        }
        var game = config.getAsJsonObject("game");
        return connected(connections, options, (backend, destination) -> {
            var service = new ProjectSync(work, name, storage, destination, url, keys, input,
                    config.getAsJsonObject("pack").get("id").getAsString(), game.get("minecraft").getAsString(),
                    game.get("loader").getAsString(), game.get("loader_version").getAsString(),
                    config.getAsJsonObject("pack").get("name").getAsString(),
                    config.getAsJsonObject("pack").get("version").getAsString(), connections.settings.forSync());
            if (request.plan() == null) {
                var result = SyncReport.display(service.inspect(backend, progress, request.summary()));
                if (editor != null)
                    result.add("instance", editor.describe());
                return result;
            }
            if (request.detail() != null)
                return service.detail(backend, progress, request.plan(), request.detail());
            return SyncReport.display(service.apply(backend, options, request.plan(), request.choices(), progress));
        });
    }

    /// 连接只在本次调用内有效，底层存储地址不发给浏览器。
    @NotNullByDefault
    @FunctionalInterface
    private interface Operation {
        /// 在已核对路径和凭据的存储上执行单个操作。
        JsonObject run(StorageBackend backend, String destination)
                throws IOException, GeneralSecurityException, InterruptedException;
    }

    /// 同步和发布共享同一组目标隔离、权限及错误脱敏约束。
    private JsonObject connected(Configuration connections, RemoteOptions options, Operation operation)
            throws InterruptedException, GeneralSecurityException, VersionConflict, Failure, RemoteFailure.Unavailable {
        var upload = config.getAsJsonObject("upload");
        try {
            StorageBackend backend;
            String destination;
            if (connection.get("type").getAsString().equals("local")) {
                Path root = localRoot();
                Path site = root.resolve(prefix).normalize();
                for (Path protectedPath : List.of(output.getParent(), work,
                        base.resolve(config.getAsJsonObject("input").get("root").getAsString()).normalize()))
                    if (site.startsWith(protectedPath) || protectedPath.startsWith(site))
                        throw new Failure(3, "STORAGE_OVERLAP", "发布目录必须独立于输入、产物和工作目录");
                backend = new LocalStorage(root, prefix);
                destination = "local:" + site;
            } else {
                String bucket = connection.get("bucket").getAsString();
                String region = connection.get("region").getAsString();
                backend = CosStorage.open(bucket, region, prefix, connections.cosCredentials(storage),
                        upload.get("connect_timeout_seconds").getAsInt(), upload.get("request_timeout_seconds").getAsInt(),
                        upload.get("max_retries").getAsInt(), upload.get("cache_max_age_seconds").getAsInt(), options.proxy());
                destination = "cos:" + region + "/" + bucket + "/" + prefix;
            }
            try (backend) {
                return operation.run(backend, storage + ":" + destination);
            }
        } catch (VersionConflict | Failure | RemoteFailure.Unavailable e) {
            throw e;
        } catch (OverlappingFileLockException e) {
            throw new Failure(12, "WORK_LOCKED", "工作目录已被占用");
        } catch (AccessDeniedException e) {
            throw new Failure(9, "STORAGE_DENIED", "检查存储凭据和访问权限");
        } catch (IllegalArgumentException e) {
            throw new Failure(3, "INVALID_STORAGE", "检查前缀、桶名和地域");
        } catch (IOException e) {
            throw new Failure(8, "STORAGE_IO", "存储或事务读写失败，请检查连接、目录和未完成事务");
        }
    }
}
