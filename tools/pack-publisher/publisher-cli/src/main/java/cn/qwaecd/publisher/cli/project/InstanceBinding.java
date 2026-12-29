package cn.qwaecd.publisher.cli.project;

import cn.qwaecd.publisher.core.history.TransactionPaths;

import cn.qwaecd.publisher.core.AuthoringInstance;
import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/// 本机绑定按配置、目标名和完整订阅地址隔离。只保存路径，不改变 TOML、交接材料或玩家配置。
@NotNullByDefault
public final class InstanceBinding {
    /// 项目事务目录。
    private final Path work;
    /// 私有绑定文件，文件名不包含用户输入。
    private final Path record;

    /// 目标切换和订阅地址修改不会沿用其他目标的游戏目录。
    public InstanceBinding(Path file, JsonObject config) throws GeneralSecurityException {
        work = file.resolveSibling(".publisher");
        String target = config.getAsJsonObject("publish").get("target").getAsString();
        String url = config.getAsJsonObject("targets").getAsJsonObject(target).get("public_url").getAsString();
        String identity = file.getFileName() + "\n" + target + "\n" + url;
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.getBytes(UTF_8)));
        record = work.resolve("instances").resolve(hash + ".path");
    }

    /// 路径失效时也保留绑定，防止静默切回旧的项目输入。
    public @Nullable Path read() throws IOException {
        if (Files.notExists(record, NOFOLLOW_LINKS))
            return null;
        try {
            if (!ScanPaths.check(record).isRegularFile() || Files.size(record) > 32768)
                throw new VersionConflict("SYNC_INSTANCE_INVALID");
            Path root = Path.of(Files.readString(record));
            if (!root.isAbsolute() || !root.normalize().equals(root))
                throw new VersionConflict("SYNC_INSTANCE_INVALID");
            return root;
        } catch (IllegalArgumentException e) {
            throw new VersionConflict("SYNC_INSTANCE_INVALID");
        }
    }

    /// 写入前重新验签。解除绑定不要求游戏目录仍可访问，也不删除任何实例文件。
    JsonObject change(ProjectIdentity target, @Nullable Path root) throws IOException {
        ScanPaths.createDirectory(work);
        try (var channel = FileChannel.open(work.resolve("work.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             @Nullable var lock = channel.tryLock()) {
            if (lock == null)
                throw new OverlappingFileLockException();
            if (!Files.notExists(TransactionPaths.pending(work), NOFOLLOW_LINKS))
                throw new VersionConflict("SYNC_RECOVERY");
            if (root == null) {
                if (!Files.notExists(record, NOFOLLOW_LINKS)) {
                    ScanPaths.check(record);
                    Files.delete(record);
                }
                var result = new JsonObject();
                result.addProperty("bound", false);
                return result;
            }
            var instance = java.util.Objects.requireNonNull(target.instance(root, true));
            try (var lease = instance.lock(null)) {
                ScanPaths.createDirectory(record.getParent());
                Path temporary = Files.createTempFile(record.getParent(), "instance-", ".tmp");
                try {
                    Files.writeString(temporary, root.toString());
                    Files.move(temporary, record, ATOMIC_MOVE, REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temporary);
                }
            }
            var info = instance.describe();
            info.addProperty("bound", true);
            return info;
        } catch (OverlappingFileLockException e) {
            throw new VersionConflict("SYNC_INSTANCE_BUSY");
        }
    }

    /// 同一项目的普通输入不要求配置验签密钥。检测到启动器元数据后才读取项目公钥。
    static @Nullable AuthoringInstance detect(Path file, JsonObject config, Path root, boolean bound)
            throws IOException, GeneralSecurityException {
        if (!bound && !AuthoringInstance.marked(root) && Files.notExists(root.resolve("modpack.cfg"), NOFOLLOW_LINKS))
            return null;
        return new ProjectIdentity(file, config).instance(root, bound);
    }
}
