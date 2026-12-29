package cn.qwaecd.publisher.core;

import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.snapshot.BoundedFiles;
import cn.qwaecd.publisher.core.snapshot.ManifestV1;
import cn.qwaecd.publisher.core.snapshot.PackKeys;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/// 启动器只提供工作副本的位置和安装快照。公钥和发布目标始终由项目独立指定。
@NotNullByDefault
public final class AuthoringInstance {
    /// 启动器共享的实例事务目录。
    private static final String STATE = ".hmcl/state/yanyuge-pack";
    /// 由项目公钥复验的原始安装版本。
    private final SignedManifest installed;

    /// 同步与构建使用同一份已验签安装记录，不从页面读取基线。
    public SignedManifest installed() {
        return installed;
    }
    /// 对应的实例目录。
    private final Path root;
    /// 安装时所用的测试公钥。换钥需要启动器重新确认。
    private final PublicKey key;

    /// 只有验签且与标记一致的安装可用作组包目录。
    private AuthoringInstance(Path root, SignedManifest installed, PublicKey key) {
        this.root = root;
        this.installed = installed;
        this.key = key;
    }

    /// 仅用于识别候选，不能据此授权写入。
    public static boolean marked(Path root) {
        return !Files.notExists(root.resolve(STATE).resolve("authoring.json"), NOFOLLOW_LINKS);
    }

    /// 生产订阅不接受组包标记，包括显式默认端口的等价地址。
    public static boolean production(String address) {
        URI url = URI.create(address);
        return "content.yanyuge.qwaecd.cn".equalsIgnoreCase(url.getHost()) && "/packs/main/".equals(url.getPath())
                && (url.getPort() == -1 || url.getPort() == 443);
    }

    /// 通过有界且不跟随链接的读取取得启动器写入的 JSON。
    private static JsonObject read(Path path, int limit) throws IOException, GeneralSecurityException {
        return JsonParser.parseString(new String(BoundedFiles.read(path, limit), UTF_8)).getAsJsonObject();
    }

    /// 普通工作目录沿用原行为。显式绑定、已标记实例及玩家订阅均不能退回普通目录处理。
    public static @Nullable AuthoringInstance inspect(Path root, String url, List<PublicKey> keys, boolean required)
            throws VersionConflict {
        Path state = root.resolve(STATE);
        Path config = root.resolve("modpack.cfg");
        boolean marked = marked(root);
        if (!required && !marked && Files.notExists(config, NOFOLLOW_LINKS))
            return null;
        try {
            if (!marked) {
                if (required || "YanyugeServer".equals(read(config, 3 * ManifestV1.LIMIT).get("type").getAsString()))
                    throw new VersionConflict("SYNC_INSTANCE_OFF");
                return null;
            }
            var marker = read(state.resolve("authoring.json"), 16384);
            var envelope = read(config, 3 * ManifestV1.LIMIT);
            var data = envelope.getAsJsonObject("manifest");
            if (production(url) || !url.equals(marker.get("directory").getAsString())
                    || !url.equals(data.get("directory").getAsString()))
                throw new VersionConflict("SYNC_INSTANCE_TARGET");
            if (!"YanyugeServer".equals(envelope.get("type").getAsString()) || !"1".equals(marker.get("format").toString()))
                throw new VersionConflict("SYNC_INSTANCE_INVALID");
            byte @Unmodifiable [] raw = data.get("json").getAsString().getBytes(UTF_8);
            byte @Unmodifiable [] signature = Base64.getDecoder().decode(data.get("signature").getAsString());
            String hash = SignedManifest.digest(raw);
            if (raw.length > ManifestV1.LIMIT || !hash.equals(marker.get("manifestSha256").getAsString()))
                throw new VersionConflict("SYNC_INSTANCE_INVALID");
            for (var key : keys) {
                if (!SignedManifest.digest(key.getEncoded()).equals(marker.get("publicKeySha256").getAsString()))
                    continue;
                PackKeys.verify(List.of(key), url, raw, signature);
                var json = SignedManifest.parse(raw);
                if (!json.get("id").equals(marker.get("id")) || !json.get("id").equals(data.get("id"))
                        || !json.get("version").equals(envelope.get("version")) || !json.get("name").equals(envelope.get("name")))
                    throw new VersionConflict("SYNC_INSTANCE_INVALID");
                return new AuthoringInstance(root, new SignedManifest(raw, signature, json, hash), key);
            }
            throw new VersionConflict("SYNC_INSTANCE_INVALID");
        } catch (VersionConflict e) {
            throw e;
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            throw new VersionConflict("SYNC_INSTANCE_INVALID");
        }
    }

    /// 发布项目与实例必须指向同一整合包和组件系列。
    public void checkProject(JsonObject config) throws VersionConflict {
        var game = config.getAsJsonObject("game");
        try {
            installed.checkIdentity(config.getAsJsonObject("pack").get("id").getAsString(),
                    game.get("minecraft").getAsString(), game.get("loader").getAsString(), game.get("loader_version").getAsString());
        } catch (VersionConflict mismatch) {
            throw new VersionConflict("SYNC_INSTANCE_TARGET");
        }
    }

    /// 首次接手或重新进入组包模式时，从已验证安装中还原模组策略和组件设置。
    public JsonObject installation() {
        return installed.json().deepCopy();
    }

    /// 仅展示实例名与安装版本，不向本机页面或发布清单暴露路径。
    public JsonObject describe() {
        var info = new JsonObject();
        info.addProperty("name", root.getFileName().toString());
        info.add("version", installed.json().get("version"));
        info.addProperty("revision", Long.toString(installed.revision()));
        return info;
    }

    /// 发布工具不能升级游戏组件或降低安装时已确认的版本。
    public void checkRemote(String url, SignedManifest remote) throws GeneralSecurityException, VersionConflict {
        checkSignature(url, remote.raw(), remote.signature());
        if (remote.revision() < installed.revision()
                || remote.revision() == installed.revision() && !remote.hash().equals(installed.hash()))
            throw new VersionConflict("REVISION_CONFLICT");
        checkLoader(remote.loaderVersion());
    }

    /// 组包实例沿用启动器已确认的测试公钥，不能用项目里其他轮换密钥替换。
    void checkSignature(String url, byte @Unmodifiable [] raw, byte @Unmodifiable [] signature) throws VersionConflict {
        try {
            PackKeys.verify(List.of(key), url, raw, signature);
        } catch (GeneralSecurityException e) {
            throw new VersionConflict("SYNC_INSTANCE_KEY");
        }
    }

    /// 组包模式下启动器不更新加载器，不能让实际游玩版本与发布声明脱节。
    public void checkLoader(String version) throws VersionConflict {
        if (!installed.loaderVersion().equals(version))
            throw new VersionConflict("SYNC_INSTANCE_LOADER");
    }

    /// 所有落盘操作复用启动器锁。只有原备份的恢复可以进入未完成的事务。
    public FileChannel lock(@Nullable String restoring) throws IOException {
        Path state = root.resolve(STATE);
        Path file = state.resolve("instance.lock");
        if (!ScanPaths.check(file).isRegularFile())
            throw new VersionConflict("SYNC_INSTANCE_INVALID");
        var channel = FileChannel.open(file, WRITE, NOFOLLOW_LINKS);
        try {
            if (channel.tryLock() == null || !Files.notExists(state.resolve("active"), NOFOLLOW_LINKS)
                    || !Files.notExists(state.resolve("scratch"), NOFOLLOW_LINKS) || running(state))
                throw new VersionConflict("SYNC_INSTANCE_BUSY");
            if (!marked(root))
                throw new VersionConflict("SYNC_INSTANCE_OFF");
            Path pending = state.resolve("publisher.pending");
            if (!Files.notExists(pending, NOFOLLOW_LINKS) && (restoring == null || !ScanPaths.check(pending).isRegularFile()
                    || Files.size(pending) != 36 || !restoring.equals(Files.readString(pending))))
                throw new VersionConflict("SYNC_RECOVERY");
            return channel;
        } catch (IOException | RuntimeException e) {
            channel.close();
            if (e instanceof OverlappingFileLockException)
                throw new VersionConflict("SYNC_INSTANCE_BUSY");
            throw e;
        }
    }

    /// 与启动器一致地核对进程号和启动时间，过期标记留给启动器清理。
    private static boolean running(Path state) throws IOException {
        try (var files = Files.newDirectoryStream(state, "game-*-*")) {
            for (var file : files) {
                String name = file.getFileName().toString();
                if (!name.matches("game-[1-9][0-9]{0,17}-[0-9]{1,18}"))
                    continue;
                int split = name.lastIndexOf('-');
                long expected = Long.parseLong(name.substring(split + 1));
                @Nullable var process = ProcessHandle.of(Long.parseLong(name.substring(5, split))).orElse(null);
                if (process != null && process.isAlive()) {
                    long start = process.info().startInstant().map(Instant::toEpochMilli).orElse(0L);
                    if (expected == 0 || start == 0 || expected == start)
                        return true;
                }
            }
        }
        return false;
    }

    /// 先有项目恢复日志，后有实例标记，最后才移动游戏文件。恢复期间复用相同的备份编号。
    public static void pending(Path root, String backup, boolean begin) throws IOException {
        if (!marked(root))
            return;
        Path marker = root.resolve(STATE).resolve("publisher.pending");
        ScanPaths.check(marker.getParent());
        if (begin && Files.notExists(marker, NOFOLLOW_LINKS)) {
            Files.writeString(marker, backup, CREATE_NEW, WRITE, NOFOLLOW_LINKS);
        } else if (!Files.notExists(marker, NOFOLLOW_LINKS)) {
            if (!ScanPaths.check(marker).isRegularFile() || Files.size(marker) != 36 || !backup.equals(Files.readString(marker)))
                throw new VersionConflict("SYNC_RECOVERY");
            if (!begin)
                Files.delete(marker);
        }
    }
}
