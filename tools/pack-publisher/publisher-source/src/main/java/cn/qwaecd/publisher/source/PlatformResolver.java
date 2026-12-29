package cn.qwaecd.publisher.source;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import cn.qwaecd.publisher.core.snapshot.PackSource;
import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.SourceResolver;
import com.google.gson.Gson;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// 逐平台查询和版本化的内容寻址缓存。查询异常不写入长期缓存。
@NotNullByDefault
public final class PlatformResolver implements SourceResolver {
    /// 单次任务使用的顺序、时效和网络策略。
    @NotNullByDefault
    public record Options(@Unmodifiable List<String> providers, boolean first, boolean offline, boolean refresh,
                          boolean probe, Duration successTtl, Duration missTtl) {
        /// 拒绝未知后端和重复平台。
        public Options {
            providers = List.copyOf(providers);
            if (!Set.of("modrinth", "curseforge").containsAll(providers) || offline && refresh
                    || Set.copyOf(providers).size() != providers.size())
                throw new IllegalArgumentException();
        }
    }

    /// 只缓存已验证的公开链接和明确未命中。
    @NotNullByDefault
    private record Cached(int version, String hash, long size, String provider, long time,
                          @Nullable PackSource source) {
    }

    /// 缓存编码器。
    private static final Gson JSON = new Gson();
    /// 来源缓存根。
    private final Path cache;
    /// 查询配置。
    private final Options options;
    /// 本次进程取得的密钥，不参与序列化。
    private final @Nullable String apiKey;
    /// 测试可替换时钟。
    private final Clock clock;
    /// 仅发生在线查询时使用。
    private final PlatformClient client;

    /// 生产适配器固定使用两个官方 HTTPS 入口。
    public PlatformResolver(Path cache, Options options, @Nullable String apiKey) {
        this(cache, options, apiKey, null);
    }

    /// 显式代理用于本次平台匹配和直链探测。
    public PlatformResolver(Path cache, Options options, @Nullable String apiKey, @Nullable InetSocketAddress proxy) {
        this(cache, options, apiKey, Clock.systemUTC(), new PlatformClient(URI.create("https://api.modrinth.com/"),
                URI.create("https://api.curseforge.com/"), Duration.ofSeconds(10), proxy));
    }

    /// 测试注入本地服务和固定时间。
    PlatformResolver(Path cache, Options options, @Nullable String apiKey, Clock clock, PlatformClient client) {
        this.cache = cache.resolve("sources");
        this.options = options;
        this.apiKey = apiKey;
        this.clock = clock;
        this.client = client;
    }

    /// 按序处理各平台。离线时永远不发请求，仅允许过期成功记录继续使用。
    @Override
    public @Unmodifiable List<Attempt> resolve(Path file, String hash, long size) throws IOException, InterruptedException {
        if (!hash.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException();
        List<Attempt> attempts = new ArrayList<>();
        @Nullable FileIdentity identity = null;
        for (String provider : options.providers()) {
            Path path = cache.resolve(hash.substring(0, 2)).resolve(hash + "-" + provider + ".json");
            @Nullable Attempt attempt = options.refresh() ? null : cached(path, provider, hash, size);
            if (attempt == null) {
                if (options.offline()) {
                    attempt = new Attempt(provider, "OFFLINE_MISS", false, null);
                } else if (provider.equals("curseforge") && (apiKey == null || apiKey.isBlank())) {
                    attempt = new Attempt(provider, "NO_KEY", false, null);
                } else {
                    if (identity == null)
                        identity = FileIdentity.read(file, hash, size, options.providers().contains("curseforge"));
                    attempt = client.query(provider, identity, apiKey);
                    if (attempt.source() != null || attempt.status().equals("MISS"))
                        save(path, new Cached(1, hash, size, provider, clock.millis(), attempt.source()));
                }
            }
            if (attempt.source() != null && options.probe() && !options.offline() && !client.reachable(attempt.source()))
                attempt = new Attempt(provider, "PROBE_FAILED", attempt.cached(), null);
            attempts.add(attempt);
            if (options.first() && attempt.source() != null)
                break;
        }
        return List.copyOf(attempts);
    }

    /// 缓存损坏、版本不符或时间倒退时按未命中重新查询。
    private @Nullable Attempt cached(Path path, String provider, String hash, long size) {
        try {
            var attrs = ScanPaths.check(path);
            if (!attrs.isRegularFile() || attrs.size() > 65536)
                return null;
            @Nullable Cached record = JSON.fromJson(Files.readString(path), Cached.class);
            if (record == null || record.version() != 1 || !provider.equals(record.provider())
                    || !hash.equals(record.hash()) || size != record.size() || record.time() < 0)
                return null;
            @Nullable PackSource source = record.source();
            if (source != null && !provider.equals(source.type()))
                return null;
            long age = clock.millis() - record.time();
            if (age < 0)
                return null;
            boolean stale = age >= (source == null ? options.missTtl() : options.successTtl()).toMillis();
            if (stale && (!options.offline() || source == null))
                return null;
            return new Attempt(provider, stale ? "STALE" : source == null ? "MISS" : "MATCH", true, source);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /// 同目录原子替换。缓存不可写时仍返回本次查询结果。
    private static void save(Path path, Cached value) {
        try {
            ScanPaths.createDirectory(path.getParent());
            if (Files.exists(path, NOFOLLOW_LINKS) && !Files.isRegularFile(path, NOFOLLOW_LINKS))
                return;
            Path temp = Files.createTempFile(path.getParent(), "source-", ".tmp");
            try {
                Files.writeString(temp, JSON.toJson(value));
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException ignored) {
            // 缓存是可再生数据。
        }
    }
}
