package cn.qwaecd.publisher.cli;

import cn.qwaecd.publisher.core.PackKeys;
import cn.qwaecd.publisher.core.Publication;
import cn.qwaecd.publisher.core.PublicationHistory;
import cn.qwaecd.publisher.core.RemoteOptions;
import cn.qwaecd.publisher.core.SnapshotChecks;
import cn.qwaecd.publisher.core.StorageBackend;
import cn.qwaecd.publisher.core.VersionConflict;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// 命令行和本机界面共用的单目标读取、复验与发布。只装载可信公钥，不读取签名私钥或输入文件。
@NotNullByDefault
final class ReleaseTarget {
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
    /// 命名目标。
    final String name;
    /// 该目标的产物目录。
    final Path output;
    /// 签名绑定的原始订阅地址。
    final String url;
    /// 只承诺存储复验的中转目标。
    final boolean storageOnly;
    /// 配置中选定的存储名称。
    final String storage;
    /// 目标下的对象前缀。
    private final String prefix;

    /// 已知错误的稳定退出码和可对外显示的诊断，不保留 SDK 的底层异常消息。
    @NotNullByDefault
    static final class Failure extends IOException {
        /// 命令行退出码。
        final int exit;
        /// 机器可读原因。
        final String code;

        /// 只接受本地定义的中文提示。
        Failure(int exit, String code, String message) {
            super(message);
            this.exit = exit;
            this.code = code;
        }
    }

    /// 从同一份已校验配置解析路径和网络目标。连接在调用 publish 时才打开。
    ReleaseTarget(Path file, JsonObject config) throws IOException, GeneralSecurityException {
        this.config = config;
        base = Objects.requireNonNull(file.getParent());
        work = base.resolve(".publisher");
        name = config.getAsJsonObject("publish").get("target").getAsString();
        var target = config.getAsJsonObject("targets").getAsJsonObject(name);
        url = target.get("public_url").getAsString();
        storage = target.get("storage").getAsString();
        prefix = target.get("prefix").getAsString();
        storageOnly = target.get("verification").getAsString().equals("storage");
        connection = config.getAsJsonObject("storage").getAsJsonObject(storage);
        output = base.resolve(config.getAsJsonObject("output").get("directory").getAsString()).resolve(name).normalize();
        var loaded = new ArrayList<PublicKey>();
        for (var entry : config.getAsJsonObject("signing").getAsJsonArray("trusted_public_keys"))
            loaded.add(PackKeys.trusted(base.resolve(entry.getAsString()).normalize()));
        keys = List.copyOf(loaded);
    }

    /// 网络参数只作用于当前调用，不改变全局代理或超时。
    RemoteOptions options(@Nullable InetSocketAddress proxy) {
        var verify = config.getAsJsonObject("verify");
        return new RemoteOptions(verify.get("connect_timeout_seconds").getAsInt(),
                verify.get("request_timeout_seconds").getAsInt(), verify.get("read_timeout_seconds").getAsInt(), proxy);
    }

    /// 显示目标时不含存储凭据或本机绝对路径。
    String displayDestination() {
        if (connection.has("root")) {
            Path site = localRoot().resolve(prefix).normalize();
            return site.startsWith(base) ? "本地 · " + base.relativize(site).toString().replace('\\', '/')
                    : "外部本地目录 · " + storage + " / " + prefix;
        }
        return "COS · " + connection.get("region").getAsString() + " / " + connection.get("bucket").getAsString() + "/" + prefix;
    }

    /// 不要求存在候选目录，可用于首次构建及重启时的恢复提示。
    PublicationHistory.Summary history() throws IOException, GeneralSecurityException {
        return new PublicationHistory(work, url, keys).summary(name);
    }

    /// 校验本地候选、签名、组件以及已用序号。
    SnapshotChecks checks() throws IOException, GeneralSecurityException {
        var game = config.getAsJsonObject("game");
        return new SnapshotChecks(output, work, url, keys, config.getAsJsonObject("pack").get("id").getAsString(),
                game.get("minecraft").getAsString(), game.get("loader").getAsString(), game.get("loader_version").getAsString());
    }

    /// 共享配置中的存储根已由 Configuration 换算为项目相对路径。
    private Path localRoot() {
        return base.resolve(connection.get("root").getAsString()).normalize();
    }

    /// 预演、状态和正式发布共用连接工厂与保护规则。只在选中 COS 时取对应凭据。
    JsonObject publish(Configuration connections, SnapshotChecks checks, boolean status, boolean dry,
                       RemoteOptions options, Publication.@Nullable Listener listener)
            throws InterruptedException, GeneralSecurityException, VersionConflict, Failure {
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
                var service = new Publication(output, work, name, storage, storage + ":" + destination, url, keys,
                        storageOnly, upload.get("verification").getAsString().equals("full"), upload.get("concurrency").getAsInt());
                return service.run(backend, checks, status, dry, options, listener);
            }
        } catch (VersionConflict | Failure e) {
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
