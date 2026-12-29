package cn.qwaecd.publisher.cli.project;

import cn.qwaecd.publisher.core.scan.ScanCache;
import cn.qwaecd.publisher.core.scan.ScanDiagnostic;
import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.scan.ScanResult;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.APPEND;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/// 仅在工作锁保护下写报告及轮转本工具拥有的日志。
@NotNullByDefault
public record ScanReport(Path work, boolean build) {
    /// 省略不存在的身份字段，尤其是降级的 JAR。
    private static final Gson GSON = new Gson();

    /// 只创建已经核对父目录的单级工作目录。
    static void directory(Path path) throws IOException {
        if (Files.notExists(path, NOFOLLOW_LINKS))
            Files.createDirectory(path);
        if (!ScanPaths.check(path).isDirectory())
            throw new IOException();
    }

    /// 保留原因码及安全上下文，核心不依赖中文提示。
    public static String message(ScanDiagnostic diagnostic) {
        String code = diagnostic.code();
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
        @Nullable String context = diagnostic.path() == null ? diagnostic.detail() : diagnostic.path();
        if (code.equals("PRIVATE") || code.equals("SENSITIVE"))
            context = "<protected>";
        return label + " [" + code + (context == null ? "" : " " + context) + "]";
    }

    /// 完整报告保留阻塞项；默认命令结果只携带汇总、报告位置及来源检查范围。
    JsonObject write(ScanResult result, List<String> warnings, List<String> errors,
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
