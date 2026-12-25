package cn.qwaecd.publisher.core;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
        Path input = root.resolve("input");
        var scan = PackScanner.scan(new ScanRequest(input, List.of("config"), List.of(), List.of("mods"),
                true, Set.of(), Set.of(), List.of(), List.of(), Set.of()), ignored -> {});
        return new BuildRequest(input, root.resolve(".publisher"), root.resolve("dist").resolve(target), url,
                "pack", "Name", version, revision, null, "1.21.1", "neoforge", "21.1.233",
                root.resolve("keys/private-key.pem"), List.of(root.resolve("keys/public-key.pem")), scan);
    }

    /// 与 CLI 使用相同的只读检查入口。
    private SnapshotChecks checks(BuildRequest job) throws Exception {
        return new SnapshotChecks(job.output(), job.work(), job.url(), keys, job.id(), job.minecraft(),
                job.loader(), job.loaderVersion());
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
