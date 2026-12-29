package cn.qwaecd.publisher.core.history;

import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.snapshot.BoundedFiles;
import cn.qwaecd.publisher.core.snapshot.ManifestV1;

import cn.qwaecd.publisher.core.snapshot.SignedManifest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SignatureException;
import java.util.Objects;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/// 同一订阅的不同输入目录各自记录实际采用的版本。发布历史只证明序号已使用。
@NotNullByDefault
public record WorkingCopy(Path work, String key) {
    /// 项目内路径相对项目根目录计算，保证交接暂存目录移动之后仍能找到原记录。
    public static WorkingCopy at(Path work, String url, Path input) throws GeneralSecurityException {
        Path project = Objects.requireNonNull(work.toAbsolutePath().normalize().getParent());
        Path root = input.toAbsolutePath().normalize();
        String path = root.startsWith(project) ? project.relativize(root).toString() : root.toString();
        return new WorkingCopy(work, SignedManifest.digest((url + "\n" + path).getBytes(UTF_8)));
    }

    /// 只在本机记录输入标识，不将目录名、原始配置或凭据写入发布物。
    public Path file() {
        return work.resolve("bases").resolve(key + ".json");
    }

    /// 读取受保护的本地归属记录。记录本身不授予发布权限，使用前仍要与签名历史比对。
    public static @Nullable JsonObject read(Path path) throws IOException, SignatureException {
        if (Files.notExists(path, NOFOLLOW_LINKS))
            return null;
        byte @Unmodifiable [] raw = BoundedFiles.read(path, ManifestV1.LIMIT);
        try {
            var data = JsonParser.parseString(new String(raw, UTF_8)).getAsJsonObject();
            if (!data.get("manifest").getAsString().matches("[a-f0-9]{64}")
                    || !data.get("input").getAsString().matches("[a-f0-9]{64}"))
                throw new SignatureException("INVALID_BASE");
            return data;
        } catch (RuntimeException e) {
            throw new SignatureException("INVALID_BASE");
        }
    }

    /// 已采用的摘要。查阅状态、扫描和预演不会更新它。
    public @Nullable String hash() throws IOException, SignatureException {
        @Nullable var data = read(file());
        if (data == null)
            return null;
        if (!key.equals(data.get("input").getAsString()))
            throw new SignatureException("INVALID_BASE");
        return data.get("manifest").getAsString();
    }

    /// 文件与归属在同一个原子替换中生效。
    public static void write(Path path, JsonObject record) throws IOException {
        Path parent = Objects.requireNonNull(path.getParent());
        ScanPaths.createDirectory(parent);
        Path temp = Files.createTempFile(parent, ".base-", ".tmp");
        try {
            Files.writeString(temp, record.toString());
            Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /// 构建归属与正式采用记录使用同一份非敏感字段。
    private JsonObject receipt(String hash, ProjectSnapshot snapshot) {
        var data = new JsonObject();
        data.addProperty("input", key);
        data.addProperty("manifest", hash);
        data.add("settings", new com.google.gson.Gson().toJsonTree(snapshot));
        return data;
    }

    /// 新回执必须始终可被下一次构建、同步和恢复读取。
    private void save(Path path, String hash, ProjectSnapshot snapshot) throws IOException {
        var data = receipt(hash, snapshot);
        if (data.toString().getBytes(UTF_8).length > ManifestV1.LIMIT)
            throw new IOException("INVALID_SETTINGS");
        write(path, data);
    }

    /// 只有本地构建过的项目才可在发布后推进对应的输入基线。中转机只登记签名历史。
    public void built(String hash, ProjectSnapshot snapshot) throws IOException {
        save(work.resolve("candidates").resolve(hash + ".origin"), hash, snapshot);
    }

    /// 核对本地构建回执，迟到的复验不得推进另一个目录或已切换的工作副本。
    static void published(Path work, SignedManifest current) throws IOException, SignatureException {
        @Nullable var data = read(work.resolve("candidates").resolve(current.hash() + ".origin"));
        if (data == null || !current.hash().equals(data.get("manifest").getAsString()))
            return;
        var copy = new WorkingCopy(work, data.get("input").getAsString());
        if (Objects.equals(copy.hash(), current.baseHash()))
            write(copy.file(), data);
    }

    /// 仅在实际输入已复核或完成同步后调用。
    public void adopt(SignedManifest current, ProjectSnapshot snapshot) throws IOException {
        save(file(), current.hash(), snapshot);
    }
}
