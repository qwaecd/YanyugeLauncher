package cn.qwaecd.publisher.core.sync;

import cn.qwaecd.publisher.core.AuthoringInstance;
import cn.qwaecd.publisher.core.history.TransactionPaths;
import cn.qwaecd.publisher.core.history.WorkingCopy;
import cn.qwaecd.publisher.core.scan.PackScanner;
import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.scan.ScanRequest;
import cn.qwaecd.publisher.core.snapshot.BoundedFiles;
import cn.qwaecd.publisher.core.snapshot.ManifestV1;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.*;
import java.security.DigestInputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/// 一次输入切换。先下载、复查再逐文件移动，只触及计划明确列出的普通文件。中断后由本机日志恢复。
@NotNullByDefault
record SyncFiles(WorkingCopy copy, ScanRequest input, Path directory, @Unmodifiable List<Change> changes) {
    /// 路径相对输入目录。空摘要表示该侧没有文件。
    @NotNullByDefault
    record Change(String path, @Nullable String before, @Nullable String after) {
    }

    /// 仅允许同一输入目录撤销最近一次已完成的同步。
    static Path last(WorkingCopy copy) {
        return copy.work().resolve("sync").resolve(copy.key() + ".last.json");
    }

    /// 仅识别工具生成的标识，不把调用方提供的字符串解析为路径。
    private static JsonObject journal(Path record, WorkingCopy copy) throws IOException, GeneralSecurityException {
        try {
            byte @Unmodifiable [] raw = BoundedFiles.read(record, 4 * ManifestV1.LIMIT);
            var data = JsonParser.parseString(new String(raw, UTF_8)).getAsJsonObject();
            String id = data.get("id").getAsString();
            if (!copy.key().equals(data.get("input").getAsString()) || !UUID.fromString(id).toString().equals(id)
                    || !data.get("manifest").getAsString().matches("[a-f0-9]{64}")
                    || data.has("previous") && !copy.key().equals(data.getAsJsonObject("previous").get("input").getAsString()))
                throw new VersionConflict("SYNC_RECOVERY");
            return data;
        } catch (RuntimeException e) {
            throw new VersionConflict("SYNC_RECOVERY");
        }
    }

    /// 未决同步优先于正常检查。完成新发布后不再允许撤销旧基线。
    static JsonObject status(WorkingCopy copy) throws IOException, GeneralSecurityException {
        var result = new JsonObject();
        Path pending = TransactionPaths.pending(copy.work());
        if (!Files.notExists(pending, NOFOLLOW_LINKS)) {
            result.addProperty("state", "RECOVERY");
            result.add("backup", journal(pending, copy).get("id"));
        } else if (!Files.notExists(last(copy), NOFOLLOW_LINKS)) {
            var data = journal(last(copy), copy);
            if (data.get("manifest").getAsString().equals(copy.hash()))
                result.add("backup", data.get("id"));
        }
        return result;
    }

    /// 先检查全部要恢复的文件，避免覆盖同步后继续进行的本地编辑。已中断的恢复允许从中间步骤继续。
    static void restore(WorkingCopy copy, ScanRequest input, String expected) throws IOException, GeneralSecurityException {
        Path pending = TransactionPaths.pending(copy.work());
        boolean interrupted = !Files.notExists(pending, NOFOLLOW_LINKS);
        Path record = interrupted ? pending : last(copy);
        if (Files.notExists(record, NOFOLLOW_LINKS))
            throw new VersionConflict("SYNC_BACKUP_CHANGED");
        var data = journal(record, copy);
        if (!data.get("id").getAsString().equals(expected)
                || !interrupted && !data.get("manifest").getAsString().equals(copy.hash()))
            throw new VersionConflict("SYNC_BACKUP_CHANGED");
        Path directory = copy.work().resolve("sync").resolve(expected);
        ScanPaths.check(directory);
        var changes = new ArrayList<Change>();
        var seen = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        try {
            var gson = new Gson();
            for (var entry : data.getAsJsonArray("changes")) {
                var change = gson.fromJson(entry, Change.class);
                if (!seen.add(change.path()) || !ScanPaths.writable(input, change.path())
                        || Objects.equals(change.before(), change.after()))
                    throw new VersionConflict("SYNC_RECOVERY");
                @Nullable String now = hash(input.root().resolve(change.path()));
                if (!interrupted && !Objects.equals(now, change.after()))
                    throw new VersionConflict("SYNC_BACKUP_CHANGED");
                if (!Objects.equals(now, change.before())) {
                    if (now != null && !now.equals(change.after()) || change.before() != null
                            && !change.before().equals(hash(directory.resolve("previous").resolve(change.path()))))
                        throw new VersionConflict("SYNC_BACKUP_CHANGED");
                }
                changes.add(change);
            }
        } catch (RuntimeException e) {
            throw new VersionConflict("SYNC_RECOVERY");
        }
        if (!interrupted)
            Files.move(record, pending, ATOMIC_MOVE);
        AuthoringInstance.pending(input.root(), expected, true);
        new SyncFiles(copy, input, directory, List.copyOf(changes)).rollback();
    }

    /// 在下载和写日志以前拒绝超出范围、同名目录、祖先文件或大小写别名占位的路径。
    private static void destination(ScanRequest input, String path, boolean existing) throws VersionConflict {
        if (!ScanPaths.writable(input, path))
            throw new VersionConflict("SYNC_PATH", path);
        Path file = input.root().resolve(path);
        try {
            if (!ScanPaths.check(file).isRegularFile() || !existing)
                throw new VersionConflict("SYNC_PATH", path);
        } catch (NoSuchFileException e) {
            if (existing)
                throw new VersionConflict("SYNC_CHANGED", path);
        } catch (IOException e) {
            throw new VersionConflict("SYNC_PATH", path);
        }
    }

    /// 仅在确定需要下载或移除时建立字节变动记录，策略调整不会重新下载未变化文件。
    static SyncFiles create(WorkingCopy copy, ScanRequest input, List<SyncPlan.Item> selected) throws IOException {
        var changes = new ArrayList<Change>();
        for (var change : selected) {
            if (!(change instanceof SyncPlan.FileChange item))
                continue;
            String path = item.path();
            @Nullable String before = item.mine() == null ? null : item.mine().sha256();
            @Nullable String after = item.theirs() == null ? null : item.theirs().get("sha256").getAsString();
            if (item.mine() != null && !path.equals(item.mine().path())) {
                String old = item.mine().path();
                destination(input, old, true);
                if (path.equalsIgnoreCase(old))
                    throw new VersionConflict("SYNC_PATH", path);
                changes.add(new Change(old, before, null));
                before = null;
            }
            if (!Objects.equals(before, after)) {
                destination(input, path, before != null);
                changes.add(new Change(path, before, after));
            } else if (item.mine() != null && item.theirs() != null && !item.mine().sameModIds(item.theirs())) {
                throw new VersionConflict("SYNC_MOD_METADATA", path);
            }
        }
        Path root = copy.work().resolve("sync");
        ScanPaths.createDirectory(root);
        Path dir = Files.createDirectory(root.resolve(UUID.randomUUID().toString()));
        return new SyncFiles(copy, input, dir, List.copyOf(changes));
    }

    /// 新文件单独暂存，下载器以 CREATE_NEW 写入。备份与暂存永远不在扫描范围内。
    Path incoming(String path) throws IOException {
        Path file = directory.resolve("incoming").resolve(path);
        ScanPaths.createDirectory(Objects.requireNonNull(file.getParent()));
        return file;
    }

    /// 复用扫描器的敏感信息及模组文件边界。部分下载、受保护文件、归档和额外文件一律不安装。
    void validateIncoming(Map<String, JsonObject> team) throws IOException {
        @Unmodifiable List<String> paths = changes.stream().filter(change -> change.after() != null).map(Change::path).toList();
        if (paths.isEmpty())
            return;
        var subset = new ScanRequest(directory.resolve("incoming"), paths, input.exclude(), input.directories(),
                input.defaultRequired(), input.optional(), input.required(), input.rules(), input.forceLocal(), Set.of());
        var result = PackScanner.scan(subset, path -> {});
        if (!result.errors().isEmpty() || result.files().size() != paths.size()
                || result.files().stream().anyMatch(entry -> !entry.status().equals("candidate")))
            throw new VersionConflict("SYNC_PATH");
        for (var file : result.files()) {
            @Nullable var signed = team.get(file.path());
            if (signed == null || !signed.get("sha256").getAsString().equals(file.sha256()))
                throw new VersionConflict("SYNC_CHANGED", file.path());
            if (!file.sameModIds(signed))
                throw new VersionConflict("SYNC_MOD_METADATA", file.path());
        }
    }

    /// 提交点之前保留旧输入及原始基线，程序意外退出仍可按实际摘要反向恢复。
    void begin(String next) throws IOException, GeneralSecurityException {
        var data = new JsonObject();
        data.addProperty("id", directory.getFileName().toString());
        data.addProperty("input", copy.key());
        data.addProperty("manifest", next);
        data.add("changes", new Gson().toJsonTree(changes));
        @Nullable var previous = WorkingCopy.read(copy.file());
        if (previous != null)
            data.add("previous", previous);
        if (data.toString().getBytes(UTF_8).length > 4 * ManifestV1.LIMIT)
            throw new VersionConflict("SYNC_PATH");
        WorkingCopy.write(TransactionPaths.pending(copy.work()), data);
    }

    /// 逐个比对本地旧值和下载的新值。只有本次操作的已知状态才能进入下一步。
    void install(Set<String> emptyDirectories) throws IOException, GeneralSecurityException {
        AuthoringInstance.pending(input.root(), directory.getFileName().toString(), true);
        for (String name : emptyDirectories)
            ScanPaths.createDirectory(input.root().resolve(name));
        for (var change : changes) {
            Path file = input.root().resolve(change.path());
            if (change.before() != null)
                move(file, directory.resolve("previous").resolve(change.path()), change.before());
            if (change.after() != null)
                move(incoming(change.path()), file, change.after());
        }
    }

    /// 完成后保留私有备份，切换撤销入口，同时解除构建与发布阻塞。
    void finish() throws IOException {
        AuthoringInstance.pending(input.root(), directory.getFileName().toString(), false);
        Files.move(TransactionPaths.pending(copy.work()), last(copy), ATOMIC_MOVE, REPLACE_EXISTING);
    }

    /// 只移动核验通过的文件，拒绝替换新出现的文件、目录或链接。
    private static void move(Path from, Path to, String expected) throws IOException, GeneralSecurityException {
        ScanPaths.createDirectory(Objects.requireNonNull(to.getParent()));
        if (!Files.notExists(to, NOFOLLOW_LINKS) || !expected.equals(hash(from)))
            throw new VersionConflict("SYNC_CHANGED");
        try {
            Files.move(from, to, ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            throw new VersionConflict("SYNC_VOLUME");
        }
    }

    /// 禁止跟随任一祖先的链接，避免依赖修改时间或缓存。
    private static @Nullable String hash(Path file) throws IOException, GeneralSecurityException {
        if (Files.notExists(file, NOFOLLOW_LINKS))
            return null;
        if (!ScanPaths.check(file).isRegularFile())
            throw new VersionConflict("SYNC_PATH");
        var digest = MessageDigest.getInstance("SHA-256");
        try (var stream = new DigestInputStream(Files.newInputStream(file, NOFOLLOW_LINKS), digest)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /// 失败前已移动的项逆序撤回。备份缺失、用户再次编辑或目录结构不符时保留日志，禁止继续写入。
    void rollback() throws IOException, GeneralSecurityException {
        for (int i = changes.size() - 1; i >= 0; i--) {
            var change = changes.get(i);
            Path file = input.root().resolve(change.path());
            Path backup = directory.resolve("previous").resolve(change.path());
            @Nullable String installed = hash(file);
            if (Objects.equals(change.before(), installed))
                continue;
            if (change.before() != null && !change.before().equals(hash(backup)))
                throw new VersionConflict("SYNC_RECOVERY");
            if (installed != null) {
                if (!installed.equals(change.after()))
                    throw new VersionConflict("SYNC_RECOVERY");
                move(file, incoming(change.path()), installed);
            }
            if (change.before() != null)
                move(backup, file, change.before());
        }
        Path marker = TransactionPaths.pending(copy.work());
        var data = JsonParser.parseString(new String(BoundedFiles.read(marker, 4 * ManifestV1.LIMIT), UTF_8)).getAsJsonObject();
        if (data.has("previous"))
            WorkingCopy.write(copy.file(), data.getAsJsonObject("previous"));
        else
            Files.deleteIfExists(copy.file());
        AuthoringInstance.pending(input.root(), directory.getFileName().toString(), false);
        Files.move(marker, directory.resolve("restored.json"), ATOMIC_MOVE);
    }

    /// 未开始切换时只删除本次创建的临时树，不触碰输入、已提交的备份和未决事务。
    void discard() throws IOException {
        try (var paths = Files.walk(directory)) {
            for (var file : paths.sorted(Comparator.reverseOrder()).toList())
                Files.delete(file);
        }
    }
}
