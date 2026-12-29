package cn.qwaecd.publisher.cli;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import cn.qwaecd.publisher.core.BuildRequest;
import cn.qwaecd.publisher.core.PackScanner;
import cn.qwaecd.publisher.core.PackSource;
import cn.qwaecd.publisher.core.ScanCache;
import cn.qwaecd.publisher.core.SnapshotBuilder;
import java.security.GeneralSecurityException;
import java.util.Map;
import cn.qwaecd.publisher.core.ScanPaths;
import cn.qwaecd.publisher.core.ScanRequest;
import cn.qwaecd.publisher.core.ScanResult;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Objects;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/// 将已校验配置转换为扫描请求，在私有工作目录锁内生成报告。
@NotNullByDefault
final class ScanCommand {
    /// 扫描调用侧可在完整复查之后、查询外部来源之前否决过期的文件选择。
    @NotNullByDefault
    @FunctionalInterface
    interface Progress extends java.util.function.Consumer<String> {
        /// 在工作锁内复核本次扫描。普通命令无需与页面选择比较。
        default void reviewed(ScanResult scan) throws IOException, GeneralSecurityException {
        }

        /// 仅报告实际参与匹配的模组数量及当前路径。命令行沿用原扫描输出。
        default void resolving(String path, int completed, int total) {
        }

        /// 平台来源已确定，开始本地构建和验签。
        default void signing() {
        }
    }

    /// 省略不存在的身份字段，尤其是降级的 JAR。
    private static final Gson GSON = new Gson();

    /// 工作目录相对于配置文件所在地。
    private final Path work;
    /// 用于识别和验证组包实例的项目配置文件。
    private final Path project;
    /// 与本地输入关联的上一次有效选择。
    private final ProjectSettings settings;
    /// 核心扫描参数，不传入任何凭据。
    private final ScanRequest request;
    /// 私钥引用只解析一次，扫描保护和实际签名、交接使用同一路径。
    private final @Nullable Path privateKey;
    /// 按配置顺序保存的可信公钥位置。
    private final @Unmodifiable List<Path> trustedKeys;

    /// 项目目录和配置只在命令内部使用。
    private final Path base;
    /// 经校验但未脱敏的项目配置，禁止直接序列化。
    private final JsonObject config;
    /// 构建时共用扫描锁，直至目标切换完成。
    private final boolean build;

    /// 命令级来源及快速模式开关。
    private final @Unmodifiable Set<String> flags;
    /// 仅用于平台请求，不进入扫描配置和报告。
    private final @Nullable InetSocketAddress proxy;

    /// 从字段数组复制字符串。
    private static @Unmodifiable List<String> list(JsonObject section, String name) {
        return section.getAsJsonArray(name).asList().stream().map(v -> v.getAsString()).toList();
    }

    /// 保留未指定的规则字段。
    private static @Nullable String field(JsonObject object, String key) {
        return object.has(key) ? object.get(key).getAsString() : null;
    }

    /// 解析相对路径，私钥只记录保护位置，不读取内容。
    ScanCommand(Path file, JsonObject config, boolean build, Set<String> flags, @Nullable InetSocketAddress proxy) {
        this(file, config, build, flags, proxy, new ProjectSettings());
    }

    /// 复用已经核对的项目设置，构建期间不再打开配置。
    ScanCommand(Path file, JsonObject config, boolean build, Set<String> flags, @Nullable InetSocketAddress proxy,
                ProjectSettings settings) {
        this.settings = settings;
        this.project = file;
        this.proxy = proxy;
        this.flags = Set.copyOf(flags);
        this.config = config;
        this.build = build;
        base = Objects.requireNonNull(file.getParent());
        work = base.resolve(".publisher");
        JsonObject input = config.getAsJsonObject("input");
        JsonObject mods = config.getAsJsonObject("mods");
        JsonObject signing = config.getAsJsonObject("signing");
        JsonObject publish = config.getAsJsonObject("publish");
        Set<Path> excluded = new HashSet<>();
        excluded.add(file);
        excluded.add(work);
        excluded.add(base.resolve(config.getAsJsonObject("output").get("directory").getAsString()).normalize());
        if (publish.has("storage_config"))
            excluded.add(base.resolve(publish.get("storage_config").getAsString()).normalize());
        @Nullable String variable = field(signing, "private_key_env");
        @Nullable String key = signing.has("private_key_file") ? field(signing, "private_key_file")
                : variable == null ? null : System.getenv(variable);
        privateKey = key == null || key.isBlank() ? null : base.resolve(key).normalize();
        if (privateKey != null)
            excluded.add(privateKey);
        trustedKeys = list(signing, "trusted_public_keys").stream().map(path -> base.resolve(path).normalize()).toList();
        excluded.addAll(trustedKeys);
        var rules = new ArrayList<ScanRequest.Rule>();
        for (var element : config.getAsJsonArray("rules")) {
            var rule = element.getAsJsonObject();
            rules.add(new ScanRequest.Rule(rule.get("match").getAsString(), field(rule, "kind"), field(rule, "policy")));
        }
        request = new ScanRequest(base.resolve(input.get("root").getAsString()), list(input, "include"),
                list(input, "exclude"), list(mods, "directories"), mods.get("default_required").getAsBoolean(),
                Set.copyOf(list(mods, "optional")), Set.copyOf(list(mods, "required")), rules,
                list(config.getAsJsonObject("sources"), "force_local"), excluded);
    }

    /// 项目交接复用构建时的路径保护与文件规则，不查询平台或加载缓存。
    ScanRequest request() {
        return request;
    }

    /// 签名及交接需要已经配置的私钥路径，单纯扫描无需提供。
    Path privateKey() throws java.security.InvalidKeyException {
        if (privateKey == null)
            throw new java.security.InvalidKeyException();
        return privateKey;
    }

    /// 交接保留全部可信公钥，以便后续校验历史版本。
    @Unmodifiable List<Path> trustedKeys() {
        return trustedKeys;
    }

    /// 限制外部更新说明的大小与来源，交接时也不能通过它复制签名文件或配置。
    String changelogFile() throws IOException {
        Path file = base.resolve(config.getAsJsonObject("pack").get("changelog_file").getAsString()).normalize();
        if (request.protectedPaths().contains(file) || !ScanPaths.check(file).isRegularFile()
                || Files.size(file) > 4 * 1024 * 1024)
            throw new IOException();
        return Files.readString(file);
    }

    /// 只创建已经核对父目录的单级工作目录。
    private static void directory(Path path) throws IOException {
        if (Files.notExists(path, NOFOLLOW_LINKS))
            Files.createDirectory(path);
        if (!ScanPaths.check(path).isDirectory())
            throw new IOException();
    }

    /// 工作目录被占用时立即返回空值；输入树内不创建报告或锁。
    @Nullable JsonObject run(Progress progress, List<String> warnings, List<String> errors,
                             boolean strict, boolean details) throws IOException, GeneralSecurityException, InterruptedException {
        if (work.startsWith(request.root()) || request.root().startsWith(work))
            throw new IOException();
        ScanPaths.check(Objects.requireNonNull(work.getParent()));
        directory(work);
        try (FileChannel channel = FileChannel.open(work.resolve("work.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             @Nullable java.nio.channels.FileLock lock = channel.tryLock()) {
            if (lock == null)
                return null;
            @Nullable var editor = InstanceBinding.detect(project, config, request.root(), settings.bound);
            try (@Nullable var lease = editor == null ? null : editor.lock(null)) {
                if (editor != null && build) {
                    if (settings.receiptDigest == null)
                        throw new cn.qwaecd.publisher.core.VersionConflict("SYNC_REQUIRED");
                    editor.checkLoader(config.getAsJsonObject("game").get("loader_version").getAsString());
                }
                @Nullable var result = execute(progress, warnings, errors, strict, details, flags.contains("--fast"));
                if (result != null && editor != null)
                    result.add("instance", editor.describe());
                return result;
            }
        } catch (OverlappingFileLockException e) {
            return null;
        }
    }

    /// 快速模式下复制发现摘要不符时，仅以完整读取方式重试一次。
    private JsonObject execute(Progress progress, List<String> warnings, List<String> errors,
                               boolean strict, boolean details, boolean fast)
            throws IOException, GeneralSecurityException, InterruptedException {
        Path cachePath = work.resolve("cache");
        var cache = new ScanCache(cachePath, fast);
        var result = PackScanner.scan(request, progress, cache);
        progress.reviewed(result);
        var selection = new SourceSelection(config.getAsJsonObject("sources"), flags, cachePath, proxy);
        result.warnings().forEach(w -> warnings.add(message(w)));
        result.errors().forEach(e -> errors.add(message(e)));
        selection.resolve(request.root(), result, warnings, errors, progress,
                flags.contains("--refresh") || flags.contains("--no-external") ? null : settings);
        if (fast)
            warnings.add("快速模式可能漏检同大小且修改时间相同的外部文件变化");
        if (strict && !warnings.isEmpty())
            errors.add("严格模式不允许扫描警告");
        JsonObject data = new JsonObject();
        if (build && errors.isEmpty()) {
            progress.signing();
            try {
                build(result, data, selection.links);
            } catch (IOException e) {
                if (fast && "INPUT_CHANGED".equals(e.getMessage())) {
                    warnings.clear();
                    warnings.add("输入变化，已重新计算全部摘要");
                    return execute(progress, warnings, errors, strict, details, false);
                }
                errors.add("构建或目录切换失败");
                report(result, warnings, errors, details, selection, cache, data);
                throw e;
            } catch (GeneralSecurityException e) {
                errors.add("密钥、签名或完整性校验失败");
                report(result, warnings, errors, details, selection, cache, data);
                throw e;
            }
        }
        try {
            return report(result, warnings, errors, details, selection, cache, data);
        } catch (IOException e) {
            if (!data.has("verified"))
                throw e;
            warnings.add("已生成并验证候选，报告或日志未完整写入");
            data.remove("report");
            return data;
        }
    }

    /// 解析最终目标、密钥路径和更新说明。自动序号由验签后的订阅历史决定。
    private void build(ScanResult scan, JsonObject data, Map<String, List<PackSource>> sources)
            throws IOException, GeneralSecurityException {
        JsonObject pack = config.getAsJsonObject("pack");
        JsonObject game = config.getAsJsonObject("game");
        String name = config.getAsJsonObject("publish").get("target").getAsString();
        String url = config.getAsJsonObject("targets").getAsJsonObject(name).get("public_url").getAsString();
        Path output = base.resolve(config.getAsJsonObject("output").get("directory").getAsString()).resolve(name).normalize();
        @Nullable String change = pack.has("changelog_file") ? changelogFile() : field(pack, "changelog");
        var revision = pack.get("revision");
        var job = new BuildRequest(request.root(), work, output, url,
                pack.get("id").getAsString(), pack.get("name").getAsString(), pack.get("version").getAsString(),
                revision.getAsString().equals("auto") ? 0 : revision.getAsLong(), change,
                game.get("minecraft").getAsString(), game.get("loader").getAsString(), game.get("loader_version").getAsString(),
                privateKey(), trustedKeys, scan);
        var result = SnapshotBuilder.build(job, sources, flags.contains("--allow-unchanged"), settings.snapshot());
        data.addProperty("unchanged", result.unchanged());
        data.addProperty("reusedObjects", result.reusedObjects());
        data.addProperty("target", name);
        data.addProperty("revision", result.revision());
        data.addProperty("manifestSha256", result.manifestSha256());
        data.addProperty("objects", result.objects());
        data.addProperty("verified", true);
    }

    /// 保留原因码及安全上下文，核心不依赖中文提示。
    static String message(String diagnostic) {
        String code = diagnostic.split(" ", 2)[0];
        String label = switch (code) {
            case "PRIVATE" -> "受保护的私有路径";
            case "SENSITIVE" -> "疑似密钥，需排除";
            case "MISSING" -> "包含路径不存在";
            case "UNKNOWN_JAR" -> "无法识别 Mod，按普通文件自托管";
            case "DUPLICATE_ID" -> "多个文件声明相同 Mod ID";
            case "MISSING_ID" -> "未找到配置的 Mod ID";
            case "CUSTOM_MOD_PATH" -> "管理页可能无法管理此目录的 Mod";
            case "MOD_POLICY_CONFLICT" -> "同一文件同时声明为可选和必需";
            case "PATH_CONFLICT" -> "目标或禁用别名冲突";
            case "EMPTY_SCAN" -> "没有可发布文件";
            case "CHANGED" -> "扫描期间文件发生变化";
            default -> "路径不安全或文件读取失败";
        };
        return label + " [" + diagnostic + "]";
    }

    /// 完整报告保留阻塞项；默认命令结果只携带汇总、报告位置及来源检查范围。
    private JsonObject report(ScanResult result, List<String> warnings, List<String> errors,
                              boolean details, SourceSelection selection,
                              ScanCache cache, JsonObject data) throws IOException {
        Path reports = work.resolve("reports");
        directory(reports);
        String name = (build ? "build-" : "scan-") + System.currentTimeMillis() + "-" + UUID.randomUUID() + ".json";
        data.addProperty("schemaVersion", 1);
        data.addProperty("report", ".publisher/reports/" + name);

        @Unmodifiable List<ScanResult.Entry> candidates = result.files().stream().filter(f -> f.status().equals("candidate")).toList();
        data.addProperty("fileCount", candidates.size());
        data.addProperty("totalBytes", candidates.stream().mapToLong(e -> Objects.requireNonNull(e.size())).sum());
        data.addProperty("modCount", candidates.stream().filter(e -> e.modIds() != null).count());
        data.addProperty("excludedCount", result.files().stream().filter(e -> e.status().equals("excluded")).count());
        data.addProperty("blockedCount", errors.size());
        JsonObject full = data.deepCopy();
        full.add("files", GSON.toJsonTree(result.files()));
        selection.describe(data, full, cache);
        full.add("warnings", GSON.toJsonTree(warnings));
        full.add("errors", GSON.toJsonTree(errors));
        Files.writeString(reports.resolve(name), GSON.toJson(full), CREATE_NEW);
        retain(reports, build ? "build" : "scan");
        log(data);
        return details ? full : data;
    }

    /// 每日私有日志只记录计数和报告位置。拒绝写入链接及非本工具创建的日志。
    private void log(JsonObject summary) throws IOException {
        Path logs = work.resolve("logs");
        directory(logs);
        LocalDate today = LocalDate.now();
        String kind = build ? "build" : "scan";
        Path target = logs.resolve(kind + "-" + today + ".log");
        String marker = "# pack-publisher " + kind + " v1";
        if (Files.notExists(target, NOFOLLOW_LINKS))
            Files.writeString(target, marker + "\n", CREATE_NEW);
        if (ownedLog(target, marker))
            Files.writeString(target, GSON.toJson(summary) + "\n", APPEND, NOFOLLOW_LINKS);
        try (var files = Files.newDirectoryStream(logs, kind + "-????-??-??.log")) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                if (name.matches(kind + "-[0-9]{4}-[0-9]{2}-[0-9]{2}\\.log")
                        && name.compareTo(kind + "-" + today.minusDays(13) + ".log") < 0 && ownedLog(file, marker))
                    Files.delete(file);
            }
        }
    }

    /// 确认日志归属只读取固定长度前缀。
    private static boolean ownedLog(Path path, String marker) throws IOException {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS))
            return false;
        try (var input = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            return new String(input.readNBytes(marker.length() + 1), java.nio.charset.StandardCharsets.UTF_8)
                    .equals(marker + "\n");
        }
    }

    /// 仅轮转以本工具随机标识命名且自报路径一致的扫描报告。
    private static void retain(Path reports, String kind) throws IOException {
        try (var paths = Files.list(reports)) {
            @Unmodifiable List<Path> old = paths.filter(p -> p.getFileName().toString().matches(kind + "-[0-9]{13}-[a-f0-9-]{36}\\.json"))
                    .filter(p -> Files.isRegularFile(p, NOFOLLOW_LINKS)).sorted(Comparator.reverseOrder()).skip(30).toList();
            for (Path file : old) {
                try {
                    @Nullable JsonObject report = GSON.fromJson(Files.readString(file), JsonObject.class);
                    if (report != null && report.has("files") && report.has("report") && report.get("report").isJsonPrimitive()
                            && (".publisher/reports/" + file.getFileName()).equals(report.get("report").getAsString()))
                        Files.delete(file);
                } catch (com.google.gson.JsonParseException | IllegalStateException ignored) {
                    // 无法确认归属的内容保留。
                }
            }
        }
    }
}
