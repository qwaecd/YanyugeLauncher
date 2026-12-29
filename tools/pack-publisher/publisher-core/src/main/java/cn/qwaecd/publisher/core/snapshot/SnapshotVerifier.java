package cn.qwaecd.publisher.core.snapshot;

import cn.qwaecd.publisher.core.scan.ScanPaths;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SignatureException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// 复验完整候选及已有目录的归属，不创建文件或选择版本。
@NotNullByDefault
public final class SnapshotVerifier {
    /// 仅提供无状态操作。
    private SnapshotVerifier() {
    }

    /// 只有具备项目归属记录、签名和完整文件集的旧候选才可以原地复用。
    public static @Nullable SignedManifest existing(BuildRequest request, List<PublicKey> anchors, @Nullable SignedManifest history)
            throws IOException, GeneralSecurityException {
        Path dir = request.output();
        if (Files.notExists(dir, NOFOLLOW_LINKS))
            return null;
        Path receipt = request.work().resolve("candidates").resolve(dir.getFileName() + ".sha256");
        if (!ScanPaths.check(receipt).isRegularFile() || Files.size(receipt) != 64)
            throw new IOException("UNMANAGED_TARGET");
        if (!ScanPaths.check(dir).isDirectory())
            throw new IOException("UNMANAGED_TARGET");
        String recorded = Files.readString(receipt);
        try {
            var snapshot = SignedManifest.load(dir, anchors, request.url());
            if (!recorded.equals(snapshot.hash()))
                throw new IOException("UNMANAGED_TARGET");
            layout(dir, snapshot.json(), false);
            return snapshot;
        } catch (NoSuchFileException missing) {
            // 仅允许补齐已登记历史中缺失的内容。存在但被改写的文件一律拒绝。
            if (history == null || !history.hash().equals(recorded))
                throw new IOException("INCOMPLETE_CANDIDATE", missing);
            Path manifest = dir.resolve("manifest.json");
            Path signature = dir.resolve("manifest.json.sig");
            if (!Files.notExists(manifest, NOFOLLOW_LINKS) && !Arrays.equals(BoundedFiles.read(manifest, ManifestV1.LIMIT), history.raw())
                    || !Files.notExists(signature, NOFOLLOW_LINKS) && !Arrays.equals(BoundedFiles.read(signature, 64), history.signature()))
                throw new SignatureException();
            layout(dir, history.json(), true);
            return null;
        }
    }

    /// 对新候选额外逐字节对照原始快照，验证旧目标时拒绝未在清单内的文件或目录。
    public static String verify(Path directory, List<PublicKey> anchors, String url, byte @Nullable @Unmodifiable [] expected)
            throws IOException, GeneralSecurityException {
        byte @Unmodifiable [] raw = BoundedFiles.read(directory.resolve("manifest.json"), ManifestV1.LIMIT);
        byte @Unmodifiable [] sig = BoundedFiles.read(directory.resolve("manifest.json.sig"), 64);
        PackKeys.verify(anchors, url, raw, sig);
        if (expected != null && !Arrays.equals(expected, raw))
            throw new SignatureException();
        layout(directory, SignedManifest.parse(raw), false);
        return SignedManifest.digest(raw);
    }

    /// 只有按已验签历史补齐候选时，才允许缺少对象，仍检查其余对象和目录归属。
    private static void layout(Path directory, JsonObject manifest, boolean restoring)
            throws IOException, GeneralSecurityException {
        Set<Path> layout = new HashSet<>(List.of(directory, directory.resolve("manifest.json"),
                directory.resolve("manifest.json.sig")));
        for (var item : manifest.getAsJsonArray("files")) {
            var file = item.getAsJsonObject();
            if (!ScanPaths.valid(file.get("path").getAsString()))
                throw new SignatureException();
            String hash = file.get("sha256").getAsString();
            for (var source : file.getAsJsonArray("sources")) {
                var link = source.getAsJsonObject();
                if (!link.get("type").getAsString().equals("http"))
                    continue;
                String relative = ManifestV1.object(hash);
                if (!relative.equals(link.get("url").getAsString()))
                    throw new SignatureException();
                Path object = directory.resolve(relative);
                for (Path p = object.getParent(); !p.equals(directory); p = p.getParent())
                    layout.add(p);
                if (restoring && Files.notExists(object, NOFOLLOW_LINKS))
                    continue;
                if (ScanPaths.check(object).size() != file.get("size").getAsLong())
                    throw new SignatureException();
                if (!layout.add(object))
                    continue;
                try (var in = Files.newInputStream(object, NOFOLLOW_LINKS)) {
                    var digest = MessageDigest.getInstance("SHA-256");
                    new DigestInputStream(in, digest).transferTo(java.io.OutputStream.nullOutputStream());
                    if (!hash.equals(HexFormat.of().formatHex(digest.digest())))
                        throw new SignatureException();
                }
            }
        }
        try (var tree = Files.walk(directory)) {
            for (Path path : (Iterable<Path>) tree::iterator) {
                if (!layout.contains(path))
                    throw new IOException("UNMANAGED_CONTENT");
                if (restoring)
                    ScanPaths.ordinary(path);
            }
        }
    }
}
