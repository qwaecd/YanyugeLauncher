package cn.qwaecd.publisher.core;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import cn.qwaecd.publisher.core.ScanResult.Entry;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import static java.nio.file.FileVisitResult.CONTINUE;
import static java.nio.file.FileVisitResult.SKIP_SUBTREE;

/// 递归扫描本地候选；扫描器不保留跨请求缓存。
@NotNullByDefault
public final class PackScanner {
    /// 本次输入和策略。
    private final ScanRequest request;
    /// 相对路径进度监听器。
    private final Consumer<String> progress;
    /// 同一路径只产生一条记录。
    private final Map<String, Entry> entries = new TreeMap<>();
    /// 去重的非阻塞诊断。
    private final Set<String> warnings = new TreeSet<>();
    /// 独立阻塞项。
    private final Set<String> errors = new TreeSet<>();
    /// 顶层身份及持有这些身份的文件。
    private final Map<String, List<String>> owners = new TreeMap<>();
    /// 按配置文本复用 Glob。
    private final Map<String, Pattern> patterns = new HashMap<>();

    /// 可选、仅本次使用的工作目录缓存。
    private final @Nullable ScanCache cache;

    /// 每次请求创建独立状态。
    private PackScanner(ScanRequest request, Consumer<String> progress, @Nullable ScanCache cache) {
        this.cache = cache;
        this.request = request;
        this.progress = progress;
    }

    /// 只读扫描，不进行联网、签名或写入。
    public static ScanResult scan(ScanRequest request, Consumer<String> progress) {
        return new PackScanner(request, progress, null).run();
    }

    /// 在调用方持有工作锁时启用可再生缓存。
    public static ScanResult scan(ScanRequest request, Consumer<String> progress, ScanCache cache) {
        return new PackScanner(request, progress, cache).run();
    }

    /// 汇总跨文件约束，按相对路径输出。
    private ScanResult run() {
        for (String item : new TreeSet<>(request.include())) {
            if (!ScanPaths.valid(item)) {
                errors.add("INVALID_PATH");
                continue;
            }
            Path path = request.root().resolve(item);
            try {
                if (ScanPaths.reserved(request, path)) {
                    skip(path, "PRIVATE", true);
                    continue;
                }
                ScanPaths.check(path);
                Files.walkFileTree(path, new Visitor());
            } catch (IOException | SecurityException | InvalidPathException e) {
                skip(path, e instanceof NoSuchFileException ? "MISSING" : "UNSAFE_OR_UNREADABLE", true);
            }
        }
        owners.forEach((id, files) -> {
            Collections.sort(files);
            if (files.size() > 1)
                warnings.add("DUPLICATE_ID " + id + " " + String.join(", ", files));
        });
        var missing = new TreeSet<>(request.optional());
        missing.addAll(request.required());
        missing.removeAll(owners.keySet());
        missing.forEach(id -> warnings.add("MISSING_ID " + id));
        checkTargets();
        if (entries.values().stream().noneMatch(e -> e.status().equals("candidate")))
            errors.add("EMPTY_SCAN");
        return new ScanResult(List.copyOf(entries.values()), List.copyOf(warnings), List.copyOf(errors));
    }

    /// 不跟随链接。过滤目录时同时剪枝，避免读取受保护子树。
    @NotNullByDefault
    private final class Visitor extends SimpleFileVisitor<Path> {
        /// 排除匹配目录、私有数据、目录连接和非法路径。
        @Override
        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
            return accept(dir, attrs) ? CONTINUE : SKIP_SUBTREE;
        }

        /// 普通文件按独立错误处理，继续收集后续问题。
        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
            String name = relative(file);
            if (!entries.containsKey(name) && accept(file, attrs)) {
                try {
                    inspect(file, name, attrs);
                    if (entries.containsKey(name) && entries.get(name).status().equals("candidate"))
                        progress.accept(name);
                } catch (IOException | SecurityException e) {
                    skip(file, "READ_FAILED", true);
                }
            }
            return CONTINUE;
        }

        /// 不回显异常中的本机路径。
        @Override
        public FileVisitResult visitFileFailed(Path file, IOException error) {
            skip(file, "UNSAFE_OR_UNREADABLE", true);
            return CONTINUE;
        }

        /// 遍历中途失败也保留其余目录结果。
        @Override
        public FileVisitResult postVisitDirectory(Path dir, @Nullable IOException error) {
            if (error != null)
                skip(dir, "READ_FAILED", true);
            return CONTINUE;
        }
    }

    /// 报告路径固定使用正斜杠。
    private String relative(Path file) {
        return request.root().relativize(file).toString().replace(java.io.File.separatorChar, '/');
    }

    /// 已知私有路径不展示名称或后代内容。
    private void skip(Path file, String reason, boolean blocked) {
        String key = relative(file);
        String display = reason.equals("PRIVATE") || reason.equals("SENSITIVE") ? "<protected>" : key;
        if (blocked)
            errors.add(reason + " " + display);
        else if (reason.equals("PRIVATE"))
            warnings.add(reason + " " + display);
        if (blocked || !entries.containsKey(key))
            entries.put(key, new Entry(display, blocked ? "blocked" : "excluded", reason,
                    null, null, null, null, null, null, null));
    }

    /// 按整条相对路径匹配规则。
    private boolean matches(String pattern, String path) {
        return patterns.computeIfAbsent(pattern, ScanPaths::glob).matcher(path).matches();
    }

    /// 排除的父目录不能通过再次显式包含子文件绕过。
    private boolean accept(Path path, BasicFileAttributes attrs) {
        String name = relative(path);
        if (ScanPaths.reserved(request, path)) {
            skip(path, "PRIVATE", false);
        } else if (!ScanPaths.valid(name) || attrs.isSymbolicLink() || attrs.isOther()
                || !(attrs.isDirectory() || attrs.isRegularFile())) {
            skip(path, "UNSAFE_OR_UNREADABLE", true);
        } else {
            for (String pattern : request.exclude()) {
                for (int end = name.length(); end > 0; end = name.lastIndexOf('/', end - 1)) {
                    if (matches(pattern, name.substring(0, end))) {
                        skip(path, "EXCLUDED", false);
                        return false;
                    }
                }
            }
            return true;
        }
        return false;
    }

    /// 先完整读取原始字节，再尝试解析可选的 Mod 描述。
    private void inspect(Path file, String name, BasicFileAttributes attrs) throws IOException {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jar.disabled")) {
            skip(file, "DISABLED", false);
            return;
        }
        if (lower.matches(".*(\\.(pem|key|der|p12|pfx|jks|keystore)|/id_(rsa|ed25519)|private[-_]?key.*)")
                || lower.equals("id_rsa") || lower.equals("id_ed25519") || HandoffArchive.marked(file, attrs.size())) {
            skip(file, "SENSITIVE", true);
            return;
        }
        @Nullable String known = cache == null ? null : cache.lookup(file, name, attrs);
        @Nullable String sha = known == null ? digest(file) : known;
        if (sha == null) {
            skip(file, "SENSITIVE", true);
            return;
        }
        boolean jar = lower.endsWith(".jar") && request.directories().stream()
                .anyMatch(dir -> name.startsWith(dir + "/"));
        @Nullable ModMetadata metadata = jar ? (cache == null ? ModMetadata.read(file) : cache.metadata(file, sha)) : null;
        var after = ScanPaths.ordinary(file);
        if (attrs.size() != after.size() || !attrs.lastModifiedTime().equals(after.lastModifiedTime())
                || !Objects.equals(attrs.fileKey(), after.fileKey())) {
            skip(file, "CHANGED", true);
            return;
        }
        if (cache != null && known == null)
            cache.remember(file, attrs, sha);
        if (metadata != null) {
            mod(name, attrs.size(), sha, metadata);
        } else if (jar) {
            warnings.add("UNKNOWN_JAR " + name);
            entries.put(name, new Entry(name, "candidate", "UNKNOWN_JAR", "other", "managed",
                    attrs.size(), sha, null, null, null));
        } else {
            ordinary(name, attrs.size(), sha);
        }
    }

    /// 有界内存计算 SHA-256，同时检查伪装为普通文件的 PEM 私钥头。
    private static @Nullable String digest(Path file) throws IOException {
        try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            var hash = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            byte @Unmodifiable [] marker = "PRIVATE KEY-----".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            int matched = 0;
            for (int n; (n = stream.read(buffer)) != -1;) {
                hash.update(buffer, 0, n);
                for (int i = 0; i < n; i++) {
                    if (buffer[i] == marker[matched]) {
                        if (++matched == marker.length)
                            return null;
                    } else {
                        matched = buffer[i] == marker[0] ? 1 : 0;
                    }
                }
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /// 同一 JAR 的所有身份共享一种权限；已识别的 Mod 不受普通文件规则影响。
    private void mod(String name, long size, String sha, ModMetadata metadata) {
        @Unmodifiable List<String> ids = metadata.ids();
        ids.forEach(id -> owners.computeIfAbsent(id, ignored -> new ArrayList<>()).add(name));
        boolean required = !Collections.disjoint(ids, request.required());
        boolean optional = !Collections.disjoint(ids, request.optional());
        boolean conflict = required && optional;
        if (conflict)
            errors.add("MOD_POLICY_CONFLICT " + name);
        if (!name.startsWith("mods/") || name.indexOf('/', 5) >= 0)
            warnings.add("CUSTOM_MOD_PATH " + name);
        boolean local = request.forceLocal().stream().anyMatch(p -> matches(p, name));
        entries.put(name, new Entry(name, conflict ? "blocked" : "candidate",
                conflict ? "MOD_POLICY_CONFLICT" : local ? "FORCE_LOCAL" : "NOT_QUERIED",
                "mod", "managed", size, sha, ids, required || !optional && request.defaultRequired(), metadata.loader()));
    }

    /// 应用默认策略及有序的逐字段覆盖。
    private void ordinary(String name, long size, String sha) {
        var rule = ordinaryPolicy(name, request.rules(), patterns);
        if ("mod".equals(rule.kind())) {
            errors.add("INVALID_KIND " + name);
            return;
        }
        entries.put(name, new Entry(name, "candidate", "LOCAL", rule.kind(), rule.policy(), size, sha, null, null, null));
    }

    /// 在还原上次发布选择时只追加与当前规则不同的覆盖，避免交接时反复累加相同规则。
    public static ScanRequest.Rule ordinaryPolicy(String name, List<ScanRequest.Rule> rules, Map<String, Pattern> patterns) {
        String kind = switch (name.contains("/") ? name.split("/", 2)[0] : "") {
            case "config", "defaultconfigs" -> "config";
            case "scripts", "kubejs" -> "script";
            case "resourcepacks" -> "resourcepack";
            case "shaderpacks" -> "shaderpack";
            default -> "other";
        };
        if (name.equals("options.txt"))
            kind = "config";
        String policy = name.startsWith("config/") ? "preserve"
                : name.equals("options.txt") || name.equals("servers.dat") ? "once" : "managed";
        for (var rule : rules) {
            if (patterns.computeIfAbsent(rule.match(), ScanPaths::glob).matcher(name).matches()) {
                if ("mod".equals(rule.kind()))
                    return rule;
                if (rule.kind() != null)
                    kind = rule.kind();
                if (rule.policy() != null)
                    policy = rule.policy();
            }
        }
        return new ScanRequest.Rule(name, kind, policy);
    }

    /// 使用与玩家端相同的大小写折叠方式预留禁用别名和父目录。
    private void checkTargets() {
        var paths = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (Entry entry : entries.values()) {
            if (!entry.status().equals("candidate"))
                continue;
            if (!paths.add(entry.path()) || entry.modIds() != null && !paths.add(entry.path() + ".disabled"))
                errors.add("PATH_CONFLICT " + entry.path());
        }
        for (String path : paths) {
            for (int i = path.indexOf('/'); i >= 0; i = path.indexOf('/', i + 1)) {
                if (paths.contains(path.substring(0, i)))
                    errors.add("PATH_CONFLICT " + path);
            }
        }
    }
}
