package cn.qwaecd.publisher.core;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// 构建隔离的候选，验签和复读对象均通过后才替换本工具管理的目标。
@NotNullByDefault
public final class SnapshotBuilder {
    /// 成功产物的标识与实际自托管对象数。
    @NotNullByDefault
    public record Result(long revision, String manifestSha256, int objects) {
    }

    /// 仅提供一次性构建。
    private SnapshotBuilder() {
    }

    /// 构建调用方持有工作锁。外部来源以目标相对路径为键。
    public static Result build(BuildRequest request, Map<String, List<PackSource>> sources)
            throws GeneralSecurityException, IOException {
        Path target = request.output();
        if (target.startsWith(request.input()) || request.input().startsWith(target)
                || target.startsWith(request.work()) || request.work().startsWith(target))
            throw new IOException("OVERLAP");
        List<PublicKey> anchors = new ArrayList<>();
        for (Path key : request.trustedKeys())
            anchors.add(PackKeys.trusted(key));
        byte @Unmodifiable [] raw = ManifestV1.encode(request, sources);
        byte @Unmodifiable [] signature = PackKeys.sign(request.privateKey(), request.url(), raw);
        PackKeys.verify(anchors, request.url(), raw, signature);
        Path temp = request.work().resolve("temp");
        ScanPaths.createDirectory(temp);
        Path stage = Files.createTempDirectory(temp, "build-");
        try {
            Set<String> copied = new HashSet<>();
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
            String fingerprint = verify(stage, anchors, request.url(), raw);
            install(request, stage, anchors, fingerprint);
            return new Result(request.revision(), fingerprint, copied.size());
        } finally {
            if (Files.exists(stage, NOFOLLOW_LINKS))
                discard(stage);
        }
    }

    /// 有界读取两个固定文件。外部信任验签成功前不解析 JSON。
    private static byte @Unmodifiable [] read(Path path, int limit) throws IOException, SignatureException {
        if (!ScanPaths.check(path).isRegularFile())
            throw new SignatureException();
        try (var in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte @Unmodifiable [] data = in.readNBytes(limit + 1);
            if (data.length > limit)
                throw new SignatureException();
            return data;
        }
    }

    /// 对新候选额外逐字节对照原始快照，验证旧目标时拒绝未在清单内的文件或目录。
    static String verify(Path directory, List<PublicKey> anchors, String url, byte @Nullable @Unmodifiable [] expected)
            throws IOException, GeneralSecurityException {
        byte @Unmodifiable [] raw = read(directory.resolve("manifest.json"), ManifestV1.LIMIT);
        byte @Unmodifiable [] sig = read(directory.resolve("manifest.json.sig"), 64);
        PackKeys.verify(anchors, url, raw, sig);
        if (expected != null && !Arrays.equals(expected, raw))
            throw new SignatureException();
        var manifest = JsonParser.parseString(new String(raw, UTF_8)).getAsJsonObject();
        if (manifest.get("schemaVersion").getAsInt() != 1 || manifest.get("revision").getAsLong() < 1
                || manifest.get("id").getAsString().isBlank() || manifest.getAsJsonArray("files").isEmpty())
            throw new SignatureException();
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
                if (ScanPaths.check(object).size() != file.get("size").getAsLong())
                    throw new SignatureException();
                if (!layout.add(object))
                    continue;
                for (Path p = object.getParent(); !p.equals(directory); p = p.getParent())
                    layout.add(p);
                try (var in = Files.newInputStream(object, NOFOLLOW_LINKS)) {
                    var digest = MessageDigest.getInstance("SHA-256");
                    new DigestInputStream(in, digest).transferTo(java.io.OutputStream.nullOutputStream());
                    if (!hash.equals(HexFormat.of().formatHex(digest.digest())))
                        throw new SignatureException();
                }
            }
        }
        try (var tree = Files.walk(directory)) {
            if (tree.anyMatch(p -> !layout.contains(p)))
                throw new IOException("UNMANAGED_CONTENT");
        }
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw));
    }

    /// 先核对候选记录及旧目录，再以同一文件系统内的目录移动切换。写记录失败时回退。
    private static void install(BuildRequest request, Path stage, List<PublicKey> anchors, String fingerprint)
            throws IOException, GeneralSecurityException {
        Path target = request.output();
        ScanPaths.createDirectory(Objects.requireNonNull(target.getParent()));
        Path records = request.work().resolve("candidates");
        ScanPaths.createDirectory(records);
        Path record = records.resolve(target.getFileName() + ".sha256");
        Path previous = stage.resolveSibling("old-" + UUID.randomUUID());
        boolean replace = Files.exists(target, NOFOLLOW_LINKS);
        if (replace && (!ScanPaths.check(target).isDirectory() || !Files.isRegularFile(record, NOFOLLOW_LINKS)
                || Files.size(record) != 64 || !Files.readString(record).equals(verify(target, anchors, request.url(), null))))
            throw new IOException("UNMANAGED_TARGET");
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
