package cn.qwaecd.publisher.source;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import cn.qwaecd.publisher.core.SourceResolver.Attempt;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// 两个平台共用临时回环服务，不请求真实平台、凭据或下载地址。
@NotNullByDefault
class PlatformResolverTest {
    /// 内容 abc 的固定 SHA-256。
    private static final String HASH = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    /// 同版本的第一个文件故意不匹配。
    private static final String MOD = """
            {"project_id":"p","id":"v","files":[
            {"size":3,"hashes":{"sha1":"bad"},"url":"https://example.org/wrong"},
            {"size":3,"hashes":{"sha1":"a9993e364706816aba3e25717850c26c9cd0d89d"},"url":"https://example.org/right"}]}
            """;
    /// 单个精确指纹和 SHA-1。
    private static final String CURSE = """
            {"data":{"exactMatches":[{"file":{"modId":42,"id":77,"fileLength":3,"fileFingerprint":1621425345,
            "hashes":[{"algo":1,"value":"a9993e364706816aba3e25717850c26c9cd0d89d"}],"downloadUrl":"https://example.org/cf"}}]}}
            """;
    /// 隔离文件与缓存。
    @TempDir
    Path root;
    /// 仅在测试内核对请求头。
    private final String token = UUID.randomUUID().toString();
    /// 回环请求次数。
    private final AtomicInteger calls = new AtomicInteger();
    /// 监听临时端口。
    private final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    /// 双平台端点。
    private final URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    /// 可变 HTTP 状态。
    private volatile int status = 200;
    /// 可变 Modrinth 响应。
    private volatile String mod = MOD;
    /// 可变 CurseForge 响应。
    private volatile String curse = CURSE;
    /// 缓存时间偏移。
    private int days;

    /// 允许监听初始化失败直接报告。
    PlatformResolverTest() throws IOException {
    }

    /// 核对平台方法、指纹和凭据隔离。
    @BeforeEach
    void start() throws IOException {
        Files.writeString(root.resolve("mod.jar"), "abc");
        server.createContext("/", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                if (status == 408) {
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                boolean cf = exchange.getRequestURI().getPath().equals("/v1/fingerprints/432");
                @Nullable String header = exchange.getRequestHeaders().getFirst("x-api-key");
                boolean valid = cf ? exchange.getRequestMethod().equals("POST") && token.equals(header)
                        && new String(exchange.getRequestBody().readAllBytes(), UTF_8).equals("{\"fingerprints\":[1621425345]}")
                        : header == null && exchange.getRequestURI().toString()
                        .equals("/v2/version_file/a9993e364706816aba3e25717850c26c9cd0d89d?algorithm=sha1");
                byte @Unmodifiable [] body = (cf ? curse : mod).getBytes(UTF_8);
                exchange.sendResponseHeaders(valid ? status : 400, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
    }

    /// 释放端口。
    @AfterEach
    void stop() {
        server.stop(0);
    }

    /// 注入时间和回环端点。
    private PlatformResolver resolver(boolean first, boolean offline, boolean refresh, @Nullable String key) {
        var options = new PlatformResolver.Options(List.of("modrinth", "curseforge"), first, offline,
                refresh, false, Duration.ofDays(30), Duration.ofHours(24));
        return new PlatformResolver(root, options, key, Clock.fixed(Instant.EPOCH.plus(Duration.ofDays(days)), ZoneOffset.UTC),
                new PlatformClient(endpoint, endpoint, Duration.ofSeconds(3)));
    }

    /// 显式代理接收平台请求，缓存和后续默认客户端不继承代理。
    @Test
    void proxyIsPerClient() throws Exception {
        var destination = URI.create("http://127.0.0.1:1/");
        var client = new PlatformClient(destination, destination, Duration.ofSeconds(3), server.getAddress());
        var identity = FileIdentity.read(root.resolve("mod.jar"), HASH, 3, true);
        assertEquals("MATCH", client.query("curseforge", identity, token).status());
        assertEquals(1, calls.get());
        var direct = new PlatformClient(endpoint, endpoint, Duration.ofSeconds(3));
        assertEquals("MATCH", direct.query("modrinth", identity, null).status());
        assertEquals(2, calls.get());
    }

    /// 使用稳定的输入进行一次双平台查询。
    private @Unmodifiable List<Attempt> query(boolean first, boolean offline, boolean refresh) throws Exception {
        return resolver(first, offline, refresh, token).resolve(root.resolve("mod.jar"), HASH, 3);
    }

    /// 验证平台顺序、同版多文件、重命名复用、强制刷新和过期离线命中。
    @Test
    void both() throws Exception {
        var hits = query(false, false, false);
        assertEquals(List.of("MATCH", "MATCH"), hits.stream().map(Attempt::status).toList());
        assertEquals("https://example.org/right", hits.get(0).source().url());
        assertEquals("77", hits.get(1).source().fileId());
        assertTrue(resolver(false, true, false, null).resolve(root.resolve("renamed.jar"), HASH, 3)
                .stream().allMatch(Attempt::cached));
        assertEquals(2, calls.get());
        assertEquals(1, query(true, false, true).size());
        assertEquals(3, calls.get());
        days = 31;
        assertTrue(query(false, true, false).stream().allMatch(a -> a.status().equals("STALE")));
        assertEquals(3, calls.get());
        assertFalse(query(false, false, false).get(0).cached());
        assertEquals(5, calls.get());
        try (var files = Files.walk(root.resolve("sources"))) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                assertFalse(Files.readString(file).contains(token));
                Files.writeString(file, "{");
            }
        }
        assertTrue(query(false, true, false).stream().allMatch(a -> a.status().equals("OFFLINE_MISS")));
        assertEquals(5, calls.get());
    }

    /// 禁止猜测无直链文件，错误长度和摘要也不能进入清单。
    @Test
    void reject() throws Exception {
        mod = MOD.replace("https://example.org/right", "https://example.org/right?private=1");
        curse = CURSE.replace("\"https://example.org/cf\"", "null");
        assertTrue(query(false, false, true).stream().allMatch(a -> a.source() == null));
        mod = MOD.replace("\"size\":3", "\"size\":4");
        curse = CURSE.replace("a999", "b999");
        assertTrue(query(false, false, true).stream().allMatch(a -> a.source() == null));
        mod = "{";
        curse = CURSE;
        var attempts = query(false, false, true);
        assertEquals("UNAVAILABLE", attempts.get(0).status());
        assertEquals("MATCH", attempts.get(1).status());
    }

    /// 短超时与单平台模式，不用真实外网。
    @Test
    void timeout() throws Exception {
        status = 408;
        var onlyMod = new PlatformResolver.Options(List.of("modrinth"), false, false, false, false,
                Duration.ofDays(30), Duration.ofDays(1));
        var resolver = new PlatformResolver(root, onlyMod, null, Clock.systemUTC(),
                new PlatformClient(endpoint, endpoint, Duration.ofMillis(100)));
        assertEquals("UNAVAILABLE", resolver.resolve(root.resolve("mod.jar"), HASH, 3).get(0).status());
    }

    /// 只有明确的 404 做负缓存，不缓存限流和服务故障。
    @ParameterizedTest
    @ValueSource(ints = {404, 429, 500})
    void transientErrors(int code) throws Exception {
        status = code;
        var result = resolver(false, false, false, null).resolve(root.resolve("mod.jar"), HASH, 3);
        assertEquals("NO_KEY", result.get(1).status());
        assertEquals(1, calls.get());
        status = 200;
        assertEquals(code == 404, query(false, false, false).get(0).cached());
        days = 2;
        assertEquals("MATCH", query(false, false, false).get(0).status());
    }
}
