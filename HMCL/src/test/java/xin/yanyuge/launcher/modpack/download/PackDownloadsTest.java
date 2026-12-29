// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.download;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.jackhuang.hmcl.addon.repository.ModrinthRemoteAddonRepository;
import org.jackhuang.hmcl.download.DefaultCacheRepository;
import org.jackhuang.hmcl.download.DownloadCandidate;
import org.jackhuang.hmcl.download.DownloadCandidates;
import org.jackhuang.hmcl.download.DownloadProvider;
import org.jackhuang.hmcl.game.GameComponentType;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jackhuang.hmcl.util.gson.JsonUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import xin.yanyuge.launcher.modpack.manifest.PackManifest;
import xin.yanyuge.launcher.modpack.publication.PackPublication;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static xin.yanyuge.launcher.modpack.manifest.PackManifest.*;

/// Exercises real HMCL downloads and cache writes with deterministic loopback candidates.
@NotNullByDefault
class PackDownloadsTest {
    /// Payload used for matching size and digest.
    private static final String DATA = "verified";

    /// Expected key in the shared HMCL repository.
    private static final String HASH = DigestUtils.digestToString("SHA-256", DATA.getBytes(UTF_8));

    /// Each test has independent cache, staging and instance files.
    private final Path root;

    /// Private staging directory.
    private final Path staging;

    /// HMCL cache isolated from the player's installation.
    private final DefaultCacheRepository cache;

    /// In-process test server, inaccessible from the network.
    private final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

    /// Subscription retaining a nested path.
    private final URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/packs/main/");

    /// Ordered HTTP requests and metadata lookups.
    private final List<String> calls = new CopyOnWriteArrayList<>();

    /// Constructs a fresh synthetic layout.
    PackDownloadsTest(@TempDir Path root) throws IOException {
        this.root = root;
        staging = Files.createDirectory(root.resolve("staging"));
        cache = new DefaultCacheRepository(root.resolve("common"));
    }

    /// Routes signed external hosts through a fixture mirror and disables retry delays.
    @NotNullByDefault
    private final class Provider extends DownloadProvider {
        /// Keeps the actual path and models a configured multi-candidate mirror.
        @Override
        public DownloadCandidates getDownloadCandidates(List<String> urls) {
            URI original = URI.create(urls.get(0));
            String path = original.getPath();
            if (path.equals("/mirror"))
                return DownloadCandidates.of(candidate("/missing"), candidate("/ok"));
            return DownloadCandidates.of(candidate(path));
        }

        /// Directs all payload traffic to the isolated fixture.
        private DownloadCandidate candidate(String path) {
            String url = base.resolve(path).toString();
            return new DownloadCandidate(DownloadCandidate.of(url).url(), url, 0,
                    Duration.ofSeconds(2), Duration.ofSeconds(2));
        }
    }

    /// Starts the local file origin.
    @BeforeEach
    void start() {
        server.createContext("/", this::respond);
        server.start();
    }

    /// Closes the test origin.
    @AfterEach
    void stop() {
        server.stop(0);
    }

    /// Supplies failures, a disallowed redirect and different forms of content mismatch.
    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            calls.add(path);
            if (path.equals("/missing")) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            if (path.equals("/redirect")) {
                exchange.getResponseHeaders().set("Location", "http://localhost:" + base.getPort() + "/ok");
                exchange.sendResponseHeaders(302, -1);
                return;
            }
            String body = switch (path) {
                case "/bad" -> "tampered";
                case "/short" -> "x";
                case "/long" -> DATA + "extra";
                default -> DATA;
            };
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(body.getBytes(UTF_8));
        }
    }

    /// Creates a single target with signed-size semantics.
    private Entry entry(Source... sources) {
        return new Entry("mods/test.jar", Kind.MOD, List.of("test"), true, Policy.MANAGED,
                DATA.length(), HASH, List.of(sources));
    }

    /// Supplies deterministic exact-version results without real platform credentials.
    private PackDownloads downloads(Entry entry) {
        var pack = new PackManifest(1, "pack", "Test", "v1", 1, null, null,
                new Game("1.20.1", GameComponentType.FORGE, "47"), List.of(entry));
        return new PackDownloads(new Provider(), cache, new PackPublication(base, "", "", pack),
                (provider, source, file) -> {
                    if (source instanceof Modrinth mod) {
                        calls.add("modrinth:" + mod.versionId());
                        if (mod.versionId().equals("unavailable"))
                            throw new IOException("platform offline");
                        return List.of("https://cdn.example/ok");
                    }
                    calls.add("curse:" + ((CurseForge) source).fileId());
                    return List.of("https://cdn.example/curse");
                });
    }

    /// Checks the verified result is separate from any live file.
    private Path stage(Entry entry, @Nullable Path local) throws Exception {
        Path output = downloads(entry).stage(entry, staging, local).run();
        assertEquals(staging, output.getParent());
        assertEquals(DATA, Files.readString(output));
        return output;
    }

    /// A direct hit never queries metadata. A damaged cache requires a pinned lookup.
    @Test
    void directAndCache() throws Exception {
        Entry direct = entry(new Modrinth("project", "version", URI.create("https://cdn.example/ok")));
        stage(direct, null);
        Entry idOnly = entry(new CurseForge(1, 42, null));
        stage(idOnly, null);
        assertEquals(List.of("/ok"), calls);
        Path cached = cache.checkExistentFile(null, "SHA-256", HASH).orElseThrow();
        Files.writeString(cached, "tampered");
        stage(idOnly, null);
        assertEquals(List.of("/ok", "curse:42", "/curse"), calls);
        assertEquals(DATA, Files.readString(cached));
    }

    /// SHA-256 cache keys do not broaden the legacy SHA-1 namespace or allow path components.
    @Test
    void cacheKeys() throws Exception {
        Path source = Files.writeString(root.resolve("source"), DATA);
        String sha1 = DigestUtils.digestToString("SHA-1", source);
        cache.cacheFile(source, "SHA-1", sha1);
        assertTrue(cache.checkExistentFile(null, "SHA-1", sha1).isPresent());
        assertThrows(IOException.class, () -> cache.cacheFile(source, "SHA-1", HASH));
        assertThrows(IOException.class, () -> cache.cacheFile(source, "SHA-256", sha1));
        assertThrows(IOException.class, () -> cache.tryCacheFile(source, "SHA-256", "../" + HASH.substring(3)));
    }

    /// Platform exhaustion does not invent a self-hosted backup or stage unrelated entries.
    @Test
    void declaredSourcesOnly() {
        Entry pinned = entry(new Modrinth("project", "unavailable", null));
        PackDownloads batch = downloads(pinned);
        assertThrows(IllegalArgumentException.class, () -> batch.stage(entry(new Http(URI.create("other"))), staging, null));
        assertThrows(IOException.class, () -> batch.stage(pinned, staging, null).run());
        assertEquals(List.of("modrinth:unavailable"), calls);
    }

    /// The original file remains independent from the staged copy.
    @Test
    void localCopy() throws Exception {
        Path live = Files.writeString(root.resolve("test.jar"), DATA);
        Path copy = stage(entry(new Http(URI.create("files/ok"))), live);
        Files.writeString(copy, "changed");
        assertEquals(DATA, Files.readString(live));
        assertTrue(calls.isEmpty());
    }

    /// An expired direct link is refreshed before switching platform.
    @Test
    void refresh() throws Exception {
        stage(entry(new CurseForge(1, 2, null),
                new Modrinth("p", "exact", URI.create("https://cdn.example/missing"))), null);
        assertEquals(List.of("/missing", "modrinth:exact", "/ok"), calls);
    }

    /// A failed exact lookup and a failed transfer never expose the provider's address.
    @Test
    void categorizedFailures() {
        var offline = entry(new Modrinth("p", "unavailable", null));
        var unavailable = assertThrows(DownloadFailure.class, () -> stage(offline, null));
        assertEquals(DownloadFailure.Kind.PLATFORM, unavailable.kind());
        var bad = entry(new Modrinth("p", "unavailable", URI.create("https://cdn.example/bad")));
        var mismatch = assertThrows(DownloadFailure.class, () -> stage(bad, null));
        assertEquals(DownloadFailure.Kind.CHECKSUM, mismatch.kind());
        assertEquals("mods/test.jar", mismatch.path);
        assertFalse(mismatch.toString().contains("cdn.example"));
    }

    /// A bad digest cannot prevent fallback to another declared platform.
    @Test
    void fallback() throws Exception {
        stage(entry(new CurseForge(1, 7, null),
                new Modrinth("p", "unavailable", URI.create("https://cdn.example/bad"))), null);
        assertEquals(List.of("/bad", "modrinth:unavailable", "curse:7", "/curse"), calls);
    }

    /// Relative paths use the original publication directory.
    @Test
    void relative() throws Exception {
        stage(entry(new Http(URI.create("files/a.jar"))), null);
        assertEquals(List.of("/packs/main/files/a.jar"), calls);
    }

    /// Absolute URLs go through the provider's mirror order.
    @Test
    void mirror() throws Exception {
        stage(entry(new Http(URI.create("https://files.example/mirror"))), null);
        assertEquals(List.of("/missing", "/ok"), calls);
    }

    /// Exhaustion cannot change local content, commit metadata or retain a corrupt cache entry.
    @ParameterizedTest
    @ValueSource(strings = {"bad", "short", "long", "missing", "redirect"})
    void failed(String endpoint) throws Exception {
        Path live = Files.writeString(root.resolve("test.jar"), "original");
        Entry entry = entry(new Http(URI.create("https://files.example/" + endpoint)));
        assertThrows(IOException.class, () -> downloads(entry).stage(entry, staging, live).run());
        assertEquals(List.of("/" + endpoint), calls);
        assertEquals("original", Files.readString(live));
        assertTrue(cache.checkExistentFile(null, "SHA-256", HASH).isEmpty());
        try (var files = Files.list(staging)) {
            assertEquals(0, files.count());
        }
    }

    /// A missing raw URL must not trigger implicit CDN guessing.
    @Test
    void curseFile() {
        String response = """
                {"data":{"modId":31,"id":32,"downloadUrl":"https://cdn.example/file"}}
                """;
        CurseForge pin = new CurseForge(31, 32, null);
        assertEquals(List.of("https://cdn.example/file"), PlatformFiles.curseFiles(response, pin));
        assertTrue(PlatformFiles.curseFiles(response.replace("\"https://cdn.example/file\"", "null"), pin).isEmpty());
        assertTrue(PlatformFiles.curseFiles(response, new CurseForge(31, 33, null)).isEmpty());
        assertTrue(PlatformFiles.curseFiles(response, new CurseForge(33, 32, null)).isEmpty());
    }

    /// Modrinth responses must match both IDs and may contain more than one artifact.
    @Test
    void secondaryArtifact() {
        var version = JsonUtils.fromNonNullJson("""
                {"id":"pinned","project_id":"project","files":[
                  {"size":8,"url":"https://cdn.example/other","hashes":{"sha256":"wrong"}},
                  {"size":9,"url":"https://cdn.example/size"},
                  {"size":8,"url":"https://cdn.example/ok"}]}
                """, ModrinthRemoteAddonRepository.ProjectVersion.class);
        var pin = new Modrinth("project", "pinned", null);
        Entry entry = entry(pin);
        assertEquals(List.of("https://cdn.example/ok"), PlatformFiles.matching(version, pin, entry));
        assertTrue(PlatformFiles.matching(version, new Modrinth("other", "pinned", null), entry).isEmpty());
        assertTrue(PlatformFiles.matching(version, new Modrinth("project", "latest", null), entry).isEmpty());
    }
}
