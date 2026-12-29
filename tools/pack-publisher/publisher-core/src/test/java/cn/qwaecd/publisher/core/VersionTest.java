package cn.qwaecd.publisher.core;

import cn.qwaecd.publisher.core.history.PublicationHistory;
import cn.qwaecd.publisher.core.publish.Publication;
import cn.qwaecd.publisher.core.scan.PackScanner;
import cn.qwaecd.publisher.core.scan.ScanRequest;
import cn.qwaecd.publisher.core.snapshot.BuildRequest;
import cn.qwaecd.publisher.core.snapshot.ManifestV1;
import cn.qwaecd.publisher.core.snapshot.PackKeys;
import cn.qwaecd.publisher.core.snapshot.PackSource;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.annotations.Nullable;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.security.SignatureException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/// 合成已存储和公开成功状态，验证候选序号、差异、复用与恢复。
@NotNullByDefault
class VersionTest {
    /// 独立临时项目。
    @TempDir
    Path root;
    /// 完整目录拼写作为订阅标识。
    private String url = "https://example.org:443/pack/";
    /// 单个测试的外部验签锚点。
    private @Unmodifiable List<PublicKey> keys = List.of();

    /// 准备两个同内容文件和临时密钥。
    @BeforeEach
    void setup() throws Exception {
        PackKeys.generate(root.resolve("keys"));
        keys = List.of(PackKeys.trusted(root.resolve("keys/public-key.pem")));
        Path dir = Files.createDirectories(root.resolve("input/config"));
        Files.writeString(dir.resolve("a"), "abc");
        Files.writeString(dir.resolve("b"), "abc");
    }

    /// 每次重新扫描，避免复用已过时的输入。
    private BuildRequest request(String target, long revision, String version) {
        return request(target, revision, version, "1.21.1", "neoforge", "21.1.233");
    }

    /// 使用指定游戏组件，确保仅切换加载器也能独立验证签名、序号和文件差异。
    private BuildRequest request(String target, long revision, String version,
                                 String minecraft, String loader, String loaderVersion) {
        Path input = root.resolve("input");
        var scan = PackScanner.scan(new ScanRequest(input, List.of("config"), List.of(), List.of("mods"),
                true, Set.of(), Set.of(), List.of(), List.of(), Set.of()), ignored -> {});
        return new BuildRequest(input, root.resolve(".publisher"), root.resolve("dist").resolve(target), url,
                "pack", "Name", version, revision, null, minecraft, loader, loaderVersion,
                root.resolve("keys/private-key.pem"), List.of(root.resolve("keys/public-key.pem")), scan);
    }

    /// 与 CLI 使用相同的只读检查入口。
    private SnapshotChecks checks(BuildRequest job) throws Exception {
        return new SnapshotChecks(job.output(), job.work(), job.url(), keys, job.id(), job.minecraft(),
                job.loader(), job.loaderVersion());
    }

    /// 可精确模拟单个对象写入失败，并记录已完成对象。
    @NotNullByDefault
    private static final class Store implements StorageBackend {
        /// 远端内容。
        final Map<String, byte[]> data = new java.util.concurrent.ConcurrentHashMap<>();
        /// 同时记录成功和失败的写入尝试。
        final java.util.concurrent.atomic.AtomicInteger puts = new java.util.concurrent.atomic.AtomicInteger();
        /// 拒绝写入的前缀。
        String fail = "none";

        /// 模拟不提供摘要的目录。
        public @Nullable Stat stat(String key) {
            return data.containsKey(key) ? new Stat(data.get(key).length, null) : null;
        }

        /// 以独立流读取。
        public java.io.InputStream read(String key) {
            return new java.io.ByteArrayInputStream(data.get(key));
        }

        /// 允许模拟上传或提交中断。
        public void put(String key, Path source, String hash) throws IOException {
            puts.incrementAndGet();
            if (key.equals(fail) || key.startsWith(fail + "/"))
                throw new IOException();
            data.put(key, Files.readAllBytes(source));
        }

        /// 支持单文件替换。
        public Capabilities capabilities() {
            return new Capabilities(false, true);
        }

        /// 无连接资源。
        public void close() {}
    }

    /// 状态、预演、计划拒绝均不得触发对象上传或产生事务与历史。
    @Test
    void readOnlyModesNeverWrite() throws Exception {
        url = "http://127.0.0.1:1/pack/";
        var site = new Store();
        var job = request("dev", 0, "v1");
        SnapshotBuilder.build(job, Map.of());
        var service = new Publication(job.output(), job.work(), "dev", "local", "site", url, keys, true, true, 2);
        var checks = checks(job);
        var history = new PublicationHistory(job.work(), url, keys);
        var before = history.summary("dev");
        checks.verify(false, RemoteOptions.DEFAULT);
        checks.diff(true);
        service.run(site, checks, Publication.Mode.STATUS);
        service.run(site, checks, Publication.Mode.PREVIEW);
        /// 在任何上传前拒绝变更的计划。
        @NotNullByDefault
        class Reject implements Publication.Listener {
            /// 模拟浏览器预演计划已经失效。
            public void planned(Publication.Plan plan) throws IOException {
                assertFalse(plan.uploads().isEmpty());
                throw new IOException("rejected");
            }

            /// 拒绝后没有上传进度。
            public void progress(String phase, int completed, int total) {
                fail(phase);
            }
        }
        assertThrows(IOException.class, () -> service.run(site, checks, Publication.Mode.PUBLISH, RemoteOptions.DEFAULT, new Reject()));
        assertEquals(0, site.puts.get());
        history.checkTransactions("dev");
        assertEquals(before, history.summary("dev"));
        service.run(site, checks, Publication.Mode.PUBLISH);
        assertTrue(site.puts.get() > 0);
    }

    /// 已知中断可恢复，外部改动和不同目的地不可覆盖。
    @Test
    void transaction() throws Exception {
        var site = new Store();
        var job = request("dev", 0, "v1");
        SnapshotBuilder.build(job, Map.of());
        var service = new Publication(job.output(), job.work(), "dev", "local", "site", url, keys, true, true, 2);
        site.fail = "files";
        assertThrows(IOException.class, () -> service.run(site, checks(job), Publication.Mode.PUBLISH));
        assertTrue(site.data.isEmpty());
        site.fail = "manifest.json";
        assertThrows(IOException.class, () -> service.run(site, checks(job), Publication.Mode.PUBLISH));
        assertTrue(site.data.containsKey("manifest.json.sig"));
        assertThrows(VersionConflict.class, () -> SnapshotBuilder.build(job, Map.of()));
        var other = new Publication(job.output(), job.work(), "dev", "local", "other", url, keys, true, true, 1);
        assertThrows(VersionConflict.class, () -> other.run(site, checks(job), Publication.Mode.PUBLISH));
        site.fail = "none";
        site.data.put("manifest.json", new byte[]{1});
        assertThrows(VersionConflict.class, () -> service.run(site, checks(job), Publication.Mode.PUBLISH));
        site.data.remove("manifest.json");
        assertTrue(service.run(site, checks(job), Publication.Mode.PUBLISH).get("recovering").getAsBoolean());
        String object = site.data.keySet().stream().filter(k -> k.startsWith("files/")).findFirst().orElseThrow();
        site.data.put(object, new byte[3]);
        assertEquals(1, service.run(site, checks(job), Publication.Mode.PUBLISH).get("uploadObjects").getAsInt());
        SnapshotBuilder.build(request("dev", 0, "v2"), Map.of());
        site.fail = "manifest.json";
        assertThrows(IOException.class, () -> service.run(site, checks(job), Publication.Mode.PUBLISH));
        site.fail = "none";
        assertTrue(service.run(site, checks(job), Publication.Mode.PUBLISH).get("recovering").getAsBoolean());
        assertEquals(2, MetadataPair.read(site).verified(keys, url).revision());
    }

    /// 匿名地址延迟，先保留 STORED，重试原清单升级为 PUBLISHED。
    @Test
    void publicRetry() throws Exception {
        var site = new Store();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/pack/";
        server.start();
        try {
            var job = request("dev", 0, "v1");
            SnapshotBuilder.build(job, Map.of());
            var service = new Publication(job.output(), job.work(), "dev", "local", "site", url, keys, false, false, 1);
            var pending = service.run(site, checks(job), Publication.Mode.PUBLISH);
            assertTrue(pending.get("publicPending").getAsBoolean());
            assertEquals("manifest.json", pending.getAsJsonObject("publicError").get("path").getAsString());
            var status = service.run(site, checks(job), Publication.Mode.STATUS);
            assertEquals("UNAVAILABLE", status.get("publicState").getAsString());
            assertEquals("HTTP_ERROR", status.getAsJsonObject("publicError").get("reason").getAsString());
            assertEquals("STORED", checks(job).diff(true).baseline());
            assertEquals("NONE", checks(job).diff(false).baseline());
            server.createContext("/pack/", exchange -> {
                byte[] bytes = site.data.get(exchange.getRequestURI().getPath().substring(6));
                exchange.sendResponseHeaders(200, bytes.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            assertEquals("PUBLISHED", service.run(site, checks(job), Publication.Mode.PUBLISH).get("state").getAsString());
            assertEquals("SYNCED", service.run(site, checks(job), Publication.Mode.STATUS).get("publicState").getAsString());
            assertEquals("PUBLISHED", checks(job).diff(false).baseline());
        } finally {
            server.stop(0);
        }
    }

    /// 未发布重建不消耗序号；手动跳号、覆盖阻塞和同址跨目标中转。
    @Test
    void lifecycle() throws Exception {
        var first = request("staging", 0, "v1");
        var history = new PublicationHistory(first.work(), url, keys);
        assertEquals(1, SnapshotBuilder.build(first, Map.of()).revision());
        assertEquals(1, SnapshotBuilder.build(request("staging", 0, "v2"), Map.of()).revision());
        var jumped = request("staging", 7, "v3");
        var result = SnapshotBuilder.build(jumped, Map.of());
        assertEquals(7, result.revision());
        assertEquals(1, result.reusedObjects());
        assertTrue(Files.notExists(first.work().resolve("history")));
        history.record(first.output(), "staging", "local", PublicationHistory.State.STORED);
        assertEquals("NONE", checks(first).diff(false).baseline());
        assertEquals("STORED", checks(first).diff(true).baseline());
        var second = request("production", 0, "v3");
        var restored = SnapshotBuilder.build(second, Map.of());
        assertTrue(restored.unchanged());
        assertEquals(result.manifestSha256(), restored.manifestSha256());
        assertEquals(-1, Files.mismatch(first.output().resolve("manifest.json.sig"), second.output().resolve("manifest.json.sig")));
        history.record(second.output(), "production", "cos", PublicationHistory.State.PUBLISHED);
        assertEquals("PUBLISHED", checks(first).diff(false).baseline());
        assertThrows(VersionConflict.class, () -> SnapshotBuilder.build(request("staging", 6, "v3"), Map.of()));
        assertThrows(VersionConflict.class, () -> SnapshotBuilder.build(request("staging", 7, "v4"), Map.of()));
        assertThrows(VersionConflict.class, () -> SnapshotBuilder.build(jumped, Map.of(), true));
        assertEquals(8, SnapshotBuilder.build(second, Map.of(), true).revision());
        assertEquals(8, SnapshotBuilder.build(request("production", 0, "v4"), Map.of()).revision());
        history.record(second.output(), "production", "cos", PublicationHistory.State.PUBLISHED);
        assertThrows(VersionConflict.class, () -> checks(first));
        url = "https://example.org/pack/";
        var isolated = request("other", 0, "v1");
        assertEquals(1, SnapshotBuilder.build(isolated, Map.of()).revision());
        assertThrows(SignatureException.class, () -> SignedManifest.load(first.output(), keys, url));
    }

    /// 只换加载器时必须占用新序号。回退也走真实存储校验，并能复验包含多次换版的历史。
    @ParameterizedTest
    @CsvSource({"neoforge,21.1.233,21.1.234", "forge,52.0.1,52.0.2", "fabric,0.16.0,0.16.1"})
    void loaderChanges(String loader, String initial, String upgraded) throws Exception {
        var site = new Store();
        var first = request("dev", 2, "v1", "1.21.1", loader, initial);
        var service = new Publication(first.output(), first.work(), "dev", "local", "site", url, keys, true, true, 1);
        SnapshotBuilder.build(first, Map.of());
        service.run(site, checks(first), Publication.Mode.PUBLISH);
        for (long revision : List.of(1L, 2L)) {
            var blocked = request("dev", revision, "v1", "1.21.1", loader, upgraded);
            assertEquals("REVISION_CONFLICT", assertThrows(VersionConflict.class,
                    () -> SnapshotBuilder.build(blocked, Map.of())).getMessage());
        }
        assertEquals(2, checks(first).verify(false).revision());

        var next = request("dev", 10, "v1", "1.21.1", loader, upgraded);
        assertEquals(10, SnapshotBuilder.build(next, Map.of()).revision());
        assertThrows(VersionConflict.class, () -> checks(first));
        var diff = checks(next).diff(true);
        assertEquals(List.of("game.loader.version"), diff.metadata());
        assertEquals(initial, diff.previousLoaderVersion());
        assertEquals(upgraded, diff.loaderVersion());
        assertEquals(0, diff.newLocalBytes());
        assertEquals(0, service.run(site, checks(next), Publication.Mode.PUBLISH).get("uploadObjects").getAsInt());

        var rollback = request("dev", 0, "v1", "1.21.1", loader, initial);
        assertEquals(11, SnapshotBuilder.build(rollback, Map.of()).revision());
        assertEquals(upgraded, checks(rollback).diff(true).previousLoaderVersion());
        service.run(site, checks(rollback), Publication.Mode.PUBLISH);
        assertEquals(initial, MetadataPair.read(site).verified(keys, url).loaderVersion());
        assertEquals(11, checks(rollback).verify(false).revision());
        assertTrue(SnapshotBuilder.build(rollback, Map.of()).unchanged());
    }

    /// 包身份、MC、加载器类型和未知游戏字段原样固定，不能借可换版的加载器放宽。
    @Test
    void fixedIdentity() throws Exception {
        var first = request("dev", 1, "v1");
        SnapshotBuilder.build(first, Map.of());
        var original = checks(first).current();
        var history = new PublicationHistory(first.work(), url, keys);
        history.record(first.output(), "dev", "local", PublicationHistory.State.PUBLISHED);
        for (var blocked : List.of(request("dev", 2, "v2", "1.21.2", "neoforge", "21.2.0"),
                request("dev", 2, "v2", "1.21.1", "fabric", "0.16.1")))
            assertEquals("IDENTITY_CONFLICT", assertThrows(VersionConflict.class,
                    () -> SnapshotBuilder.build(blocked, Map.of())).getMessage());
        var changed = original.json().deepCopy();
        changed.addProperty("id", "another");
        assertThrows(VersionConflict.class, () -> original.compatible(changed));
        var extended = original.json().deepCopy();
        extended.getAsJsonObject("game").getAsJsonObject("loader").addProperty("unknown", 1);
        assertThrows(VersionConflict.class, () -> original.compatible(extended));
        assertEquals(first.loaderVersion(), original.loaderVersion());
    }

    /// 其余已知加载器继续允许更新文件，但不得切换加载器版本。
    @ParameterizedTest
    @ValueSource(strings = {"legacyfabric", "cleanroom", "liteloader", "quilt"})
    void pinnedLoader(String loader) throws Exception {
        var first = request("dev", 1, "v1", "1.21.1", loader, "1");
        SnapshotBuilder.build(first, Map.of());
        new PublicationHistory(first.work(), url, keys).record(first.output(), "dev", "local", PublicationHistory.State.STORED);
        var blocked = request("dev", 2, "v2", "1.21.1", loader, "2");
        assertThrows(VersionConflict.class, () -> SnapshotBuilder.build(blocked, Map.of()));
        var allowed = request("dev", 2, "v2", "1.21.1", loader, "1");
        assertEquals(2, SnapshotBuilder.build(allowed, Map.of()).revision());
    }

    /// 复用已验证的原始字节，缺失目标从历史与当前扫描恢复。
    @Test
    void noChanges() throws Exception {
        var job = request("test", 0, "v1");
        SnapshotBuilder.build(job, Map.of());
        Path manifest = job.output().resolve("manifest.json");
        var time = Files.getLastModifiedTime(manifest);
        new PublicationHistory(job.work(), url, keys).record(job.output(), "test", "local", PublicationHistory.State.PUBLISHED);
        Files.delete(job.privateKey());
        assertTrue(SnapshotBuilder.build(job, Map.of()).unchanged());
        assertEquals(time, Files.getLastModifiedTime(manifest));
        Files.delete(job.output().resolve(ManifestV1.object(java.util.Objects.requireNonNull(job.scan().files().get(0).sha256()))));
        assertTrue(SnapshotBuilder.build(job, Map.of()).unchanged());
        assertEquals(1, checks(job).verify(false).localObjects());
        Path saved = Files.move(job.output(), root.resolve("saved"));
        assertTrue(SnapshotBuilder.build(job, Map.of()).unchanged());
        assertEquals(-1, Files.mismatch(saved.resolve("manifest.json"), manifest));
        assertEquals(1, checks(job).verify(false).localObjects());
    }

    /// 文件内容、策略、增删和版本信息独立比较。相同内容只计算一次新增体积。
    @Test
    void changes() throws Exception {
        var first = request("test", 0, "v1");
        SnapshotBuilder.build(first, Map.of());
        assertEquals(3, checks(first).diff(false).newLocalBytes());
        new PublicationHistory(first.work(), url, keys).record(first.output(), "test", "local", PublicationHistory.State.PUBLISHED);
        Path dir = first.input().resolve("config");
        Files.delete(dir.resolve("a"));
        Files.writeString(dir.resolve("b"), "changed");
        Files.writeString(dir.resolve("c"), "changed");
        Files.writeString(dir.resolve("d"), "abc");
        var second = request("test", 0, "v2");
        assertEquals(2, SnapshotBuilder.build(second, Map.of()).revision());
        var diff = checks(second).diff(false);
        assertEquals(7, diff.newLocalBytes());
        assertEquals(List.of("config/c", "config/d"), diff.added());
        assertEquals(List.of("config/a"), diff.removed());
        assertEquals(List.of("version"), diff.metadata());
        assertEquals(List.of("size", "sha256", "sources"), diff.changed().get(0).fields());
        assertThrows(VersionConflict.class, () -> new SnapshotChecks(second.output(), second.work(), url, keys,
                "other", second.minecraft(), second.loader(), second.loaderVersion()));
    }

    /// 相同内容的策略变化和平台切换均必须产生可解释的差异。
    @Test
    void policyAndSources() throws Exception {
        Path mod = Files.createDirectories(root.resolve("input/config/mods")).resolve("demo.jar");
        try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(mod))) {
            zip.putNextEntry(new java.util.zip.ZipEntry("fabric.mod.json"));
            zip.write("{\"id\":\"demo\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        var base = request("test", 0, "v1");
        var history = new PublicationHistory(base.work(), url, keys);
        for (boolean first : List.of(true, false)) {
            var scan = PackScanner.scan(new ScanRequest(base.input(), List.of("config"), List.of(),
                    List.of("config/mods"), first, Set.of(), Set.of(), first ? List.of()
                    : List.of(new ScanRequest.Rule("config/a", null, "managed")), List.of(), Set.of()), ignored -> {});
            var job = new BuildRequest(base.input(), base.work(), base.output(), url, base.id(), base.name(),
                    base.version(), 0, null, base.minecraft(), base.loader(), base.loaderVersion(),
                    base.privateKey(), base.trustedKeys(), scan);
            var link = new PackSource("modrinth", "p", first ? "old" : "new", "https://example.org/mod.jar");
            SnapshotBuilder.build(job, Map.of("config/mods/demo.jar", List.of(link)));
            if (first)
                history.record(job.output(), "test", "local", PublicationHistory.State.PUBLISHED);
        }
        var diff = checks(base).diff(false);
        assertEquals(2, diff.revision());
        assertEquals(0, diff.newLocalBytes());
        assertEquals(List.of("policy"), diff.changed().get(0).fields());
        assertEquals(List.of("required", "sources"), diff.changed().get(1).fields());
        assertTrue(diff.changed().get(1).after().get("sources").toString().contains("new"));
    }

    /// 两个候选在占号前独立生成，登记一个后另一个必须拒绝，即便序号相同。
    @Test
    void sameRevisionDifferentBytes() throws Exception {
        var first = request("test", 1, "v1");
        var other = request("other", 1, "v2");
        SnapshotBuilder.build(first, Map.of());
        SnapshotBuilder.build(other, Map.of());
        var history = new PublicationHistory(first.work(), url, keys);
        history.record(first.output(), "test", "local", PublicationHistory.State.PUBLISHED);
        assertThrows(VersionConflict.class, () -> checks(other));
        assertThrows(VersionConflict.class, () -> history.record(other.output(), "other", "cos", PublicationHistory.State.STORED));
    }

    /// 即使 JSON 可解析，仍拒绝重复键、非法数值、危险路径和错误文件策略。
    @Test
    void protocol() throws Exception {
        var job = request("test", 0, "v1");
        SnapshotBuilder.build(job, Map.of());
        String raw = Files.readString(job.output().resolve("manifest.json"));
        for (String text : List.of(raw.replace("\"id\":", "\"id\":\"x\",\"id\":"),
                raw.replace("\"revision\":1", "\"revision\":1.0"), raw.replace("config/a", "../escape"),
                raw.replace("config/a", "logs/a"), raw.replace("preserve", "invalid")))
            assertThrows(SignatureException.class, () -> SignedManifest.parse(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    /// 拒绝伪造的归档数据和覆盖待恢复候选。
    @Test
    void blocked() throws Exception {
        var job = request("test", 0, "v1");
        SnapshotBuilder.build(job, Map.of());
        var history = new PublicationHistory(job.work(), url, keys);
        history.record(job.output(), "test", "local", PublicationHistory.State.PUBLISHED);
        Path txn = Files.createDirectories(job.work().resolve("transactions/pending")).resolve("state.json");
        Files.writeString(txn, "{\"target\":\"test\",\"url\":\"" + url + "\"}");
        assertEquals("TRANSACTION_PENDING", assertThrows(VersionConflict.class,
                () -> SnapshotBuilder.build(job, Map.of())).getMessage());
        assertEquals(1, checks(job).verify(false).revision());
        try (var paths = Files.walk(job.work().resolve("history"))) {
            Path archived = paths.filter(p -> p.endsWith("manifest.json")).findFirst().orElseThrow();
            Files.writeString(archived, "{}");
        }
        assertThrows(SignatureException.class, history::read);
    }

    /// 只在下载器边界使用本机 HTTP 替身。真实清单仍须先通过 PackSource 的 HTTPS 校验。
    @Test
    void syncDownloadUsesOnlyListedSources() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        var visited = new java.util.concurrent.CopyOnWriteArrayList<String>();
        byte @Unmodifiable [] expected = Files.readAllBytes(root.resolve("input/config/a"));
        server.createContext("/", exchange -> {
            try (exchange) {
                String name = exchange.getRequestURI().getPath();
                visited.add(name);
                if (name.equals("/redirect")) {
                    exchange.getResponseHeaders().add("Location", origin + "/unlisted");
                    exchange.sendResponseHeaders(302, -1);
                } else {
                    exchange.sendResponseHeaders(200, expected.length);
                    exchange.getResponseBody().write(name.equals("/corrupt") ? new byte[expected.length] : expected);
                }
            }
        });
        server.start();
        try (var remote = new RemoteVerification(RemoteOptions.DEFAULT)) {
            var file = new com.google.gson.JsonObject();
            file.addProperty("path", "mods/test.jar");
            file.addProperty("size", expected.length);
            file.addProperty("sha256", SignedManifest.digest(expected));
            var sources = new com.google.gson.JsonArray();
            file.add("sources", sources);
            for (var name : List.of("/redirect", "/corrupt", "/valid")) {
                var source = new com.google.gson.JsonObject();
                source.addProperty("type", "modrinth");
                source.addProperty("url", origin + name);
                sources.add(source);
            }
            Path staged = root.resolve("download");
            remote.download(new Store(), file, staged);
            assertEquals(List.of("/redirect", "/corrupt", "/valid"), visited);
            assertArrayEquals(expected, Files.readAllBytes(staged));
            sources.remove(2);
            var failure = assertThrows(RemoteFailure.Mismatch.class,
                    () -> remote.download(new Store(), file, root.resolve("failed")));
            assertEquals("SHA256_MISMATCH", failure.failure.reason());
            assertFalse(failure.failure.message().contains(origin));
        } finally {
            server.stop(0);
        }
    }

    /// 回环验证按对象去重，单个等长损坏即失败。
    @Test
    void remote() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/main/";
        var job = request("test", 0, "v1");
        SnapshotBuilder.build(job, Map.of());
        var check = checks(job);
        var corrupt = new java.util.concurrent.atomic.AtomicBoolean();
        server.createContext("/main/", exchange -> {
            try (exchange) {
                Path object = job.output().resolve(exchange.getRequestURI().getPath().substring(6)).normalize();
                if (!object.startsWith(job.output()) || !Files.isRegularFile(object)) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                byte[] bytes = Files.readAllBytes(object);
                if (corrupt.get() && object.startsWith(job.output().resolve("files")))
                    bytes[0]++;
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            assertEquals(1, check.verify(true).remoteSourcesChecked());
            corrupt.set(true);
            assertThrows(SignatureException.class, () -> check.verify(true));
        } finally {
            server.stop(0);
        }
    }
}
