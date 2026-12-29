// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import javafx.application.Platform;
import org.jackhuang.hmcl.download.ComponentRemoteVersion;
import org.jackhuang.hmcl.download.ComponentRemoteVersionList;
import org.jackhuang.hmcl.download.DefaultCacheRepository;
import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.download.DownloadProvider;
import org.jackhuang.hmcl.game.DownloadInfo;
import org.jackhuang.hmcl.game.DownloadType;
import org.jackhuang.hmcl.game.GameComponentType;
import org.jackhuang.hmcl.game.GameInstanceManifest;
import org.jackhuang.hmcl.game.GameInstancePatch;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jackhuang.hmcl.util.versioning.GameVersionNumber;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/// Shared synthetic publications and temporary HMCL repositories for integration tests.
@NotNullByDefault
abstract class PackFixture {
    /// Public verification key for the independent vector. Requires no fixture instance.
    static final String VECTOR_KEY = "MCowBQYDK2VwAyEAcXveVLkMqzZT27SglVeDT0DCSwU39LF4VOd7bi0Am7w=";

    /// Exact independent signing vector with no trailing newline.
    static final String VECTOR = """
            {"schemaVersion":1,"id":"test","name":"Test","version":"v1","revision":1,"game":{"minecraft":"1.20.1","loader":{"type":"forge","version":"47"}},"files":[]}""";

    /// The test publisher keeps its private key in memory only.
    final KeyPair signer = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();

    /// Loopback-only context for the transient publisher.
    final PackTrust trust = PackTrust.development(List.of(encoded(signer)), true);

    /// Metadata client with the same anchors as the instance adapter.
    final PackClient client = new PackClient(trust);

    /// Bound only to IPv4 loopback, on an ephemeral port.
    final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

    /// Default test subscription.
    final URI main = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/main/");

    /// Exact response bodies for both directories.
    final Map<String, byte[]> responses = new ConcurrentHashMap<>();

    /// Counts requests including attempted redirects.
    final AtomicInteger requests = new AtomicInteger();

    /// Allows fixture initialization failures to surface as test errors.
    PackFixture() throws Exception {
    }

    /// Encodes an X.509 public key without exporting private material.
    static String encoded(KeyPair pair) {
        return Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
    }

    /// Starts only the isolated fixture.
    @BeforeEach
    void start() {
        server.createContext("/", this::respond);
        server.start();
    }

    /// Always releases the bound port.
    @AfterEach
    void stop() {
        server.stop(0);
    }

    /// Serves chunked bodies, redirects, stalled responses or a missing file.
    void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            if (path.startsWith("/redirect/")) {
                exchange.getResponseHeaders().add("Location", main.resolve("manifest.json").toString());
                exchange.sendResponseHeaders(302, -1);
                return;
            }
            if (path.startsWith("/slow/")) {
                exchange.sendResponseHeaders(200, 0);
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return;
            }
            byte @Nullable [] body = responses.get(path);
            if (body == null) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(body);
        }
    }

    /// Signs the literal wire format independently from the verifier.
    void publish(URI directory, String json) throws Exception {
        publish(directory, json, signer);
    }

    /// Sign a replacement publication with a separate in-memory key for trust isolation tests.
    void publish(URI directory, String json, KeyPair pair) throws Exception {
        Signature signature = Signature.getInstance("Ed25519");
        signature.initSign(pair.getPrivate());
        signature.update(("YanyugeServer/v1\n" + directory + "\n" + json).getBytes(StandardCharsets.UTF_8));
        responses.put(directory.getPath() + "manifest.json", json.getBytes(StandardCharsets.UTF_8));
        responses.put(directory.getPath() + "manifest.json.sig", signature.sign());
    }

    /// Run UI operations on the toolkit thread without blocking its background completion callbacks.
    static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(10, TimeUnit.SECONDS);
    }

    /// Use a normal versions layout as the live repository, without touching desktop settings.
    DefaultDependencyManager target(Path root) throws IOException {
        var repository = new PackWorkspace(root.resolve("versions"));
        repository.refresh();
        var cache = new DefaultCacheRepository(root.resolve("cache"));
        Path jar = Files.writeString(root.resolve("fixture.jar"), "client");
        String hash = DigestUtils.digestToString("SHA-1", jar);
        cache.cacheFile(jar, "SHA-1", hash);
        return new DefaultDependencyManager(repository, new FixtureProvider(hash), cache);
    }

    /// Resolve only the two exact components and the cached synthetic client.
    @NotNullByDefault
    private static final class FixtureProvider extends DownloadProvider {
        /// Content address of the synthetic client.
        private final String hash;

        /// No real component service is needed.
        FixtureProvider(String hash) {
            this.hash = hash;
        }

        /// Return a single matching version so a different pin fails resolution.
        @Override
        public @Unmodifiable Task<ComponentRemoteVersionList<?>> getVersionsAsync(
                GameComponentType type, @Nullable GameVersionNumber minecraft, boolean refresh) {
            boolean game = type == GameComponentType.GAME;
            if (!game) {
                assertEquals(GameComponentType.FORGE, type);
                assertEquals("1.20.1", String.valueOf(minecraft));
            }
            var version = new ComponentRemoteVersion(type, GameVersionNumber.asGameVersion("1.20.1"),
                    game ? "1.20.1" : "47", null, ComponentRemoteVersion.Type.RELEASE, List.of()) {
                /// Supply synthetic patches to the real GameBuilder.
                @Override
                public Task<GameInstancePatch> getInstallTask(DefaultDependencyManager manager,
                                                               GameInstanceManifest base, Path mods) {
                    assertEquals(manager.getGameRepository().getInstanceRoot(base.id()).resolve("mods"), mods);
                    var patch = new GameInstancePatch(type.getPatchId()).withVersion(getSelfVersion());
                    return Task.completed(game ? patch.withMainClass("fixture.Main").withDownload(Map.of(
                            DownloadType.CLIENT, new DownloadInfo("https://example.invalid/client.jar", hash))) : patch);
                }
            };
            return Task.completed(ComponentRemoteVersionList.of(type, new TreeSet<>(List.of(version))));
        }
    }

    /// Use the same installer as the home page with a test-only trust context.
    PackInstall installer(DefaultDependencyManager target) {
        return new PackInstall(target, trust);
    }

    /// Sign one file, including the default-enabled optional mod case.
    void publishFile(String path) throws Exception {
        byte[] payload = "fixture".getBytes(StandardCharsets.UTF_8);
        responses.put("/main/files/mod", payload);
        publish(main, VECTOR.replace("[]", """
                [{"path":"%s","kind":"mod","policy":"managed","modIds":["fixture"],"required":false,
                "size":7,"sha256":"%s","sources":[{"type":"http","url":"files/mod"}]}]
                """.formatted(path, DigestUtils.digestToString("SHA-256", payload))));
    }

    /// Build a registered desktop-layout instance without touching the user's settings.
    DefaultDependencyManager registered(Path root) throws IOException {
        Path folder = Files.createDirectories(root.resolve("versions/Test"));
        Files.writeString(folder.resolve("Test.json"), """
                {"mainClass":"fixture.Main","root":true,"patches":[{"id":"game","version":"1.20.1"},{"id":"forge","version":"47"}]}""");
        return target(root);
    }

    /// Publish a distinct managed payload under the same pack ID and instance display name on both tracks.
    void publishRevision(URI directory, int revision, String value) throws Exception {
        byte[] payload = value.getBytes(StandardCharsets.UTF_8);
        responses.put(directory.getPath() + "files/channel", payload);
        publish(directory, VECTOR.replace("\"revision\":1", "\"revision\":" + revision)
                .replace("\"v1\"", "\"v" + revision + "\"").replace("[]", """
                        [{"path":"config/channel.txt","kind":"config","policy":"managed",
                          "size":%d,"sha256":"%s","sources":[{"type":"http","url":"files/channel"}]}]
                        """.formatted(payload.length, DigestUtils.digestToString("SHA-256", payload))));
    }
}
