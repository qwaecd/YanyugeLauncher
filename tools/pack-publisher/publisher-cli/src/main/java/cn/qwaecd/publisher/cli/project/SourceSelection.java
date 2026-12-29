package cn.qwaecd.publisher.cli.project;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import cn.qwaecd.publisher.core.snapshot.PackSource;
import cn.qwaecd.publisher.core.scan.ScanCache;
import cn.qwaecd.publisher.core.scan.ScanResult;
import cn.qwaecd.publisher.core.SourceResolver;
import cn.qwaecd.publisher.source.PlatformResolver;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// 对已识别的 Mod 逐个匹配来源，并将每个平台的结论并入报告。
@NotNullByDefault
final class SourceSelection {
    /// 本次实际有效的外部来源，保留配置顺序。
    final Map<String, List<PackSource>> links = new HashMap<>();
    /// 已查询文件的逐平台记录。
    private final Map<String, List<SourceResolver.Attempt>> attempts = new HashMap<>();
    /// 显式停用时不构造平台适配器。
    private final @Nullable SourceResolver resolver;
    /// 展示本次验证范围。
    private final String mode;

    /// 只在平台已启用且允许联网时解析配置指定的变量。
    SourceSelection(JsonObject settings, Set<String> flags, Path cache, @Nullable InetSocketAddress proxy) {
        @Unmodifiable List<String> providers = settings.getAsJsonArray("providers").asList().stream()
                .map(v -> v.getAsString()).filter(id -> settings.getAsJsonObject(id).get("enabled").getAsBoolean()).toList();
        boolean offline = flags.contains("--offline");
        boolean probe = settings.get("verification").getAsString().equals("probe");
        if (flags.contains("--no-external") || providers.isEmpty()) {
            mode = "DISABLED";
            resolver = null;
            return;
        }
        mode = offline ? "OFFLINE" : probe ? "PROBE" : "METADATA";
        var curse = settings.getAsJsonObject("curseforge");
        @Nullable String apiKey = !offline && providers.contains("curseforge") && curse.has("api_key_env")
                ? System.getenv(curse.get("api_key_env").getAsString()) : null;
        var options = new PlatformResolver.Options(providers, settings.get("strategy").getAsString().equals("first"),
                offline, flags.contains("--refresh"), probe, Duration.ofDays(settings.get("success_ttl_days").getAsLong()),
                Duration.ofHours(settings.get("miss_ttl_hours").getAsLong()));
        resolver = new PlatformResolver(cache, options, apiKey, proxy);
    }

    /// 明确未命中只触发文件级回退，错误平台不妨碍另一平台命中。
    void resolve(Path root, ScanResult scan, List<String> warnings, List<String> errors, ScanProgress progress,
                 @Nullable ProjectSettings settings)
            throws InterruptedException {
        boolean noKey = false;
        @Unmodifiable List<ScanResult.Entry> queries = scan.files().stream().filter(entry -> entry.modIds() != null
                && entry.status().equals("candidate") && !entry.reason().equals("FORCE_LOCAL")).toList();
        int completed = 0;
        for (var entry : queries) {
            progress.resolving(entry.path(), completed++, queries.size());
            @Nullable @Unmodifiable List<PackSource> existing = settings == null ? null : settings.sources(entry);
            if (existing != null) {
                if (!existing.isEmpty())
                    links.put(entry.path(), existing);
                continue;
            }
            if (resolver == null)
                continue;
            try {
                var results = resolver.resolve(root.resolve(entry.path()), Objects.requireNonNull(entry.sha256()),
                        Objects.requireNonNull(entry.size()));
                attempts.put(entry.path(), results);
                var valid = new ArrayList<PackSource>();
                for (var attempt : results) {
                    if (attempt.source() != null)
                        valid.add(attempt.source());
                    if (attempt.status().equals("NO_KEY"))
                        noKey = true;
                    else if (!Set.of("MATCH", "MISS", "OFFLINE_MISS").contains(attempt.status()))
                        warnings.add(entry.path() + " " + attempt.provider() + " 来源异常或过期 [" + attempt.status() + "]");
                }
                if (valid.isEmpty())
                    warnings.add(entry.path() + " 无可用平台直链，回退自托管");
                else
                    links.put(entry.path(), List.copyOf(valid));
            } catch (IOException e) {
                errors.add(entry.path() + " 来源匹配期间输入不可读或已变化");
            }
        }
        if (noKey)
            warnings.add("未取得 CurseForge API Key，已跳过相关查询");
    }

    /// 平台响应与缓存仅输出公开匹配字段和状态码。
    void describe(JsonObject summary, JsonObject full, ScanCache cache) {
        long bytes = 0;
        int local = 0;
        int hits = 0;
        int fallback = 0;
        long fallbackBytes = 0;
        var gson = new Gson();
        for (var element : full.getAsJsonArray("files")) {
            var file = element.getAsJsonObject();
            if (!file.get("status").getAsString().equals("candidate"))
                continue;
            String path = file.get("path").getAsString();
            file.addProperty("digestCached", cache.reusedDigest(path));
            if (file.has("modIds"))
                file.addProperty("metadataCached", cache.reusedMetadata(file.get("sha256").getAsString()));
            var results = attempts.getOrDefault(path, List.of());
            file.add("platforms", gson.toJsonTree(results));
            hits += (int) results.stream().filter(SourceResolver.Attempt::cached).count();
            if (links.containsKey(path)) {
                file.addProperty("reason", "EXTERNAL");
            } else {
                if (file.get("reason").getAsString().equals("NOT_QUERIED"))
                    file.addProperty("reason", results.isEmpty() ? "DISABLED" : "FALLBACK");
                if (!results.isEmpty()) {
                    fallback++;
                    fallbackBytes += file.get("size").getAsLong();
                }
                local++;
                bytes += file.get("size").getAsLong();
            }
        }
        summary.addProperty("sourceStatus", mode);
        summary.addProperty("sourceCacheHits", hits);
        summary.addProperty("externalCount", links.size());
        summary.addProperty("fallbackCount", fallback);
        summary.addProperty("fallbackBytes", fallbackBytes);
        summary.addProperty("localCount", local);
        summary.addProperty("localBytes", bytes);
        summary.asMap().forEach(full::add);
    }
}
