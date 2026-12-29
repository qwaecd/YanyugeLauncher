// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.scene.Scene;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import org.jackhuang.hmcl.download.ComponentRemoteVersion;
import org.jackhuang.hmcl.download.ComponentRemoteVersionList;
import org.jackhuang.hmcl.download.DefaultCacheRepository;
import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.download.DownloadProvider;
import org.jackhuang.hmcl.game.DownloadInfo;
import org.jackhuang.hmcl.game.DownloadType;
import org.jackhuang.hmcl.game.GameComponentType;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.game.GameInstanceManifest;
import org.jackhuang.hmcl.game.GameInstancePatch;
import org.jackhuang.hmcl.game.ModpackHelper;
import org.jackhuang.hmcl.modpack.ModpackConfiguration;
import org.jackhuang.hmcl.modpack.server.ServerModpackManifest;
import org.jackhuang.hmcl.modpack.server.ServerModpackProvider;
import org.jackhuang.hmcl.setting.GameSettings;
import org.jackhuang.hmcl.setting.GameSettingsPresetID;
import org.jackhuang.hmcl.setting.LauncherSettings;
import org.jackhuang.hmcl.task.FetchTask;
import org.jackhuang.hmcl.task.FileDownloadTask;
import org.jackhuang.hmcl.task.Schedulers;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.task.TaskExecutor;
import org.jackhuang.hmcl.task.TaskListener;
import org.jackhuang.hmcl.task.UnboundedExecutorService;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jackhuang.hmcl.util.gson.JsonUtils;
import org.jackhuang.hmcl.util.versioning.GameVersionNumber;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import xin.yanyuge.launcher.Distribution;
import xin.yanyuge.launcher.modpack.download.PackDownloads;
import xin.yanyuge.launcher.modpack.subscription.PackSettings.Subscription;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/// Local-only integration tests with ephemeral keys and isolated HMCL metadata.
@NotNullByDefault
class PackSubscriptionTest {
    /// Exact independent signing vector with no trailing newline.
    private static final String VECTOR = """
            {"schemaVersion":1,"id":"test","name":"Test","version":"v1","revision":1,"game":{"minecraft":"1.20.1","loader":{"type":"forge","version":"47"}},"files":[]}""";

    /// The test publisher keeps its private key in memory only.
    private final KeyPair signer = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();

    /// Loopback-only context for the transient publisher.
    private final PackTrust trust = PackTrust.development(List.of(encoded(signer)), true);

    /// Metadata client with the same anchors as the instance adapter.
    private final PackClient client = new PackClient(trust);

    /// Bound only to IPv4 loopback, on an ephemeral port.
    private final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

    /// Default test subscription.
    private final URI main = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/main/");

    /// Exact response bodies for both directories.
    private final Map<String, byte[]> responses = new ConcurrentHashMap<>();

    /// Counts requests including attempted redirects.
    private final AtomicInteger requests = new AtomicInteger();

    /// Allows fixture initialization failures to surface as test errors.
    PackSubscriptionTest() throws Exception {
    }

    /// Encodes an X.509 public key without exporting private material.
    private static String encoded(KeyPair pair) {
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
    private void respond(HttpExchange exchange) throws IOException {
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
    private void publish(URI directory, String json) throws Exception {
        publish(directory, json, signer);
    }

    /// Sign a replacement publication with a separate in-memory key for trust isolation tests.
    private void publish(URI directory, String json, KeyPair pair) throws Exception {
        Signature signature = Signature.getInstance("Ed25519");
        signature.initSign(pair.getPrivate());
        signature.update(("YanyugeServer/v1\n" + directory + "\n" + json).getBytes(StandardCharsets.UTF_8));
        responses.put(directory.getPath() + "manifest.json", json.getBytes(StandardCharsets.UTF_8));
        responses.put(directory.getPath() + "manifest.json.sig", signature.sign());
    }

    /// Invalid input never selects a fallback, contacts a host or accepts a private-key envelope.
    @Test
    void developmentInput() throws Exception {
        for (String url : List.of("", "http://example.com/main/", "http://127.0.0.1/test/", "https://test.invalid:/pack/",
                "https://example.com/main", "https://example.com/../test/", "https://example.com/test/?q",
                "https://user@example.com/test/", "https://example.com/test/#part", PackSettings.MAIN.toString()))
            assertThrows(IllegalArgumentException.class, () -> Subscription.parse(url, encoded(signer)));
        for (String key : List.of("", "invalid", encoded(signer) + "suffix", "-----BEGIN PRIVATE KEY-----"))
            assertThrows(GeneralSecurityException.class, () -> Subscription.parse(main.toString(), key));
        String url = "https://example.com:443/test-2.0/";
        var source = Subscription.parse(" " + url + " ", "-----BEGIN PUBLIC KEY-----\n"
                + encoded(signer) + "\n-----END PUBLIC KEY-----");
        assertEquals(url, source.uri().toString());
        assertEquals(encoded(signer), source.publicKey());
        assertEquals(DigestUtils.digestToString("SHA-256", signer.getPublic().getEncoded()), source.fingerprint());
        assertEquals(0, requests.get());
    }

    /// Preserve unrecognized workspace data until an explicit reset and isolate a damaged historical key.
    @Test
    void unknownWorkspaceSettings() throws Exception {
        var json = new JsonObject();
        json.addProperty("yanyugeDevelopmentPacks", "unsupported");
        var settings = LauncherSettings.fromJson(json);
        var property = settings.developmentPacksProperty();
        assertNotNull(property.getRawJson());
        assertEquals(json.get("yanyugeDevelopmentPacks"),
                JsonParser.parseString(settings.toJson()).getAsJsonObject().get("yanyugeDevelopmentPacks"));
        property.set(PackSettings.DEFAULT);
        assertNull(property.getRawJson());
        var damaged = new Subscription(main.toString(), "invalid");
        var installed = PackTrust.installed(PackSettings.DEFAULT.approve(damaged));
        installed.checkDirectory(PackSettings.MAIN);
        assertThrows(IOException.class, () -> installed.checkDirectory(main));
        assertEquals(0, requests.get());
    }

    /// A scoped preview cannot authorize a different directory, and an approved key cannot take over an older instance.
    @Test
    void scopedKeys() throws Exception {
        assumeTrue(Distribution.DEVELOPMENT);
        var source = Subscription.parse(main.toString(), encoded(signer));
        URI other = main.resolve("/other/");
        publish(main, VECTOR);
        publish(other, VECTOR);
        var preview = new PackClient(PackTrust.custom(source));
        assertThrows(IOException.class, () -> preview.fetch(other));
        assertThrows(IOException.class, () -> preview.fetch(PackSettings.MAIN));
        var settings = PackSettings.DEFAULT.select(source);
        assertThrows(IOException.class, () -> new PackClient(PackTrust.installed(settings)).fetch(main));
        assertEquals(0, requests.get());
        var first = preview.fetch(main);
        var second = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var replacement = Subscription.parse(main.toString(), encoded(second));
        String failure = PackSettingsPane.preview(replacement);
        assertFalse(failure.contains("revision") || failure.contains(main.toString()) || failure.contains(replacement.publicKey()));
        var approved = settings.approve(source).approve(replacement);
        var saved = new PackClient(PackTrust.installed(approved));
        assertThrows(IOException.class, () -> saved.fetch(other));
        publish(main, VECTOR.replace("\"revision\":1", "\"revision\":2"), second);
        assertThrows(IOException.class, () -> preview.fetch(main));
        assertEquals(2, saved.fetch(main).manifest().revision());
        assertThrows(IOException.class, () -> saved.check(first));
        assertThrows(IOException.class, () -> PackTrust.production().reverify(first));
        var https = Subscription.parse("https://example.com/test/", encoded(signer));
        var different = URI.create("https://example.com/other/");
        publish(different, VECTOR);
        var installed = PackTrust.installed(approved.approve(https));
        assertThrows(IOException.class, () -> installed.verify(different, responses.get("/other/manifest.json"),
                responses.get("/other/manifest.json.sig")));
    }

    /// Exercise first installation, HMCL persistence, reset, startup update and local Mod policy with a non-main URL.
    @Test
    void customInstallAndReset(@TempDir Path root) throws Exception {
        assumeTrue(Distribution.DEVELOPMENT);
        var manager = target(root);
        URI directory = main.resolve("/different/preview/");
        var source = Subscription.parse(directory.toString(), encoded(signer));
        var settings = new LauncherSettings();
        assertFalse(settings.toJson().contains("yanyugeDevelopmentPacks"));
        var active = PackSettings.DEFAULT.select(source).approve(source);
        settings.developmentPacksProperty().set(active);
        var reloaded = LauncherSettings.fromJson(JsonParser.parseString(settings.toJson()).getAsJsonObject());
        assertEquals(active, reloaded.developmentPacksProperty().get());
        publishRevision(directory, 1, "first");
        var installer = new PackInstall(manager, PackTrust.custom(source));
        var id = installer.install(source.uri()).run();
        var repository = manager.getGameRepository();
        repository.refresh();
        var instance = installer.verifyInstalled(repository.getInstance(id));
        String original = Files.readString(instance.getModpackConfigurationFile());
        assertFalse(original.contains(encoded(signer)));
        var other = Subscription.parse(main.toString(), encoded(KeyPairGenerator.getInstance("Ed25519").generateKeyPair()));
        var switched = active.select(other);
        reloaded.developmentPacksProperty().set(switched);
        assertEquals(directory, new PackSubscriptions(instance, PackTrust.installed(switched)).load().orElseThrow().directory());
        reloaded.developmentPacksProperty().set(switched.select(null));
        var restored = LauncherSettings.fromJson(JsonParser.parseString(reloaded.toJson()).getAsJsonObject());
        var defaults = Objects.requireNonNull(restored.developmentPacksProperty().get());
        assertNull(defaults.custom());
        assertEquals(original, Files.readString(instance.getModpackConfigurationFile()));
        publishRevision(directory, 2, "second");
        var game = new PackGame();
        try {
            var check = new PackCheck(instance, manager, () -> PackTrust.installed(defaults), game);
            assertEquals(PackCheck.Result.LAUNCH, check.run(true).run(), check::message);
        } finally {
            game.release();
        }
        var anchors = PackTrust.installed(defaults);
        var updated = new PackSubscriptions(instance, anchors).load().orElseThrow();
        assertEquals(directory, updated.directory());
        assertEquals(2, updated.manifest().revision());
        assertEquals("second", Files.readString(instance.getRunDirectory().resolve("config/channel.txt")));
        assertNotSame(PackModAccess.READ_ONLY, PackModAccess.load(instance, List.of(), defaults));
        assertSame(PackModAccess.READ_ONLY, PackModAccess.load(instance, List.of()));
    }

    /// Editors keep their local changes while players continue to receive signed updates.
    @Test
    void authoringInstance(@TempDir Path root) throws Exception {
        assumeTrue(Distribution.DEVELOPMENT);
        var manager = target(root);
        var source = Subscription.parse(main.toString(), encoded(signer));
        var approved = PackTrust.installed(PackSettings.DEFAULT.approve(source));
        publishRevision(main, 1, "first");
        var installer = new PackInstall(manager, PackTrust.custom(source));
        var id = installer.install(main).run();
        manager.getGameRepository().refresh();
        var instance = installer.verifyInstalled(manager.getGameRepository().getInstance(id));
        var signed = new PackSubscriptions(instance, approved).load().orElseThrow();
        assertFalse(PackAuthoring.active(instance, signed));
        assertThrows(IOException.class, () -> PackAuthoring.set(instance, trust, true));
        PackAuthoring.set(instance, approved, true);
        assertTrue(PackAuthoring.active(instance, signed));
        var file = instance.getInstanceRoot().resolve("config/channel.txt");
        Files.writeString(file, "editing");
        publishRevision(main, 2, "second");
        int before = requests.get();
        var game = new PackGame();
        var check = new PackCheck(instance, manager, () -> approved, game);
        try {
            assertEquals(PackCheck.Result.LAUNCH, check.run(true).run(), check::message);
            assertThrows(IOException.class, () -> PackAuthoring.set(instance, approved, false));
        } finally {
            game.release();
        }
        assertEquals(before, requests.get());
        assertEquals("editing", Files.readString(file));
        assertEquals(PackCheck.Result.DONE, check.manual(false).run(), check::message);
        assertTrue(check.message().contains("v2"));
        assertEquals(before + 2, requests.get());
        assertEquals("editing", Files.readString(file));
        assertEquals(signed, new PackSubscriptions(instance, approved).load().orElseThrow());
        assertFalse(game.launching());
        var home = instance.getInstanceRoot().resolve(".hmcl/state/yanyuge-pack");
        var pending = Files.createFile(home.resolve("publisher.pending"));
        assertEquals(PackCheck.Result.FAILED, check.manual(false).run());
        assertEquals(before + 2, requests.get());
        assertEquals(PackCheck.Result.REPAIR, check.run(false).run());
        assertThrows(IOException.class, () -> PackAuthoring.set(instance, approved, false));
        Files.delete(pending);
        PackAuthoring.set(instance, approved, false);
        assertFalse(PackAuthoring.active(instance, signed));
        assertEquals("editing", Files.readString(file));
        assertEquals(PackCheck.Result.CONFIRM, check.manual(false).run(), check::message);
        PackAuthoring.set(instance, approved, true);
        assertEquals(PackCheck.Result.FAILED, check.manual(true).run());
        assertEquals("editing", Files.readString(file));
        PackAuthoring.set(instance, approved, false);
        try {
            assertEquals(PackCheck.Result.LAUNCH, check.run(true).run(), check::message);
        } finally {
            game.release();
        }
        assertEquals("second", Files.readString(file));
    }

    /// The development footer offers both actions even on an empty repository, without opening a window.
    @Test
    @EnabledIf("org.jackhuang.hmcl.JavaFXLauncher#isStarted")
    void installMenu() throws Exception {
        fx(() -> {
            var owner = new com.jfoenix.controls.JFXButton();
            var footer = xin.yanyuge.launcher.ui.LauncherHome.installActions(owner, new PackLaunch());
            if (Distribution.DEVELOPMENT) {
                var actions = assertInstanceOf(javafx.scene.layout.VBox.class, footer).getChildren();
                assertEquals(2, actions.size());
                var standard = assertInstanceOf(ButtonBase.class, actions.get(0));
                var test = assertInstanceOf(ButtonBase.class, actions.get(1));
                assertEquals(PackLaunch.title(), standard.getText());
                assertNotEquals(standard.getText(), test.getText());
                assertEquals(44, test.getMinHeight());
            } else {
                assertInstanceOf(ButtonBase.class, footer);
            }
            return true;
        });
    }

    /// Drive the actual JavaFX actions against signed metadata without opening a player workspace or starting a game.
    @Test
    @EnabledIf("org.jackhuang.hmcl.JavaFXLauncher#isStarted")
    void settingsPreview() throws Exception {
        assumeTrue(Distribution.DEVELOPMENT);
        URI directory = main.resolve("/preview/");
        publishRevision(directory, 7, "preview");
        var settings = new LauncherSettings();
        var completed = new CompletableFuture<String>();
        var pane = fx(() -> {
            var editor = new PackSettingsPane(settings);
            new Scene(editor, 580, 420);
            editor.applyCss();
            editor.layout();
            var url = (TextField) editor.lookup("#pack-address");
            var key = (TextField) editor.lookup("#pack-key");
            var verify = (ButtonBase) editor.lookup("#pack-verify");
            var result = (Label) editor.lookup("#pack-result");
            var invalid = PseudoClass.getPseudoClass("pack-invalid");
            verify.fire();
            assertTrue(url.getPseudoClassStates().contains(invalid));
            assertFalse(key.getPseudoClassStates().contains(invalid));
            url.setText(directory.toString());
            key.setText("invalid");
            ((ButtonBase) editor.lookup("#pack-save")).fire();
            assertNull(settings.developmentPacksProperty().get());
            assertFalse(result.getText().isBlank());
            assertFalse(url.getPseudoClassStates().contains(invalid));
            assertTrue(key.getPseudoClassStates().contains(invalid));
            assertTrue(result.getPseudoClassStates().contains(invalid));
            key.setText(encoded(signer));
            assertTrue(result.getText().isEmpty());
            assertFalse(key.getPseudoClassStates().contains(invalid));
            assertFalse(result.getPseudoClassStates().contains(invalid));
            result.textProperty().addListener((observable, old, value) -> {
                if (!verify.isDisabled())
                    completed.complete(value);
            });
            verify.fire();
            assertTrue(verify.isDisabled());
            return editor;
        });
        String summary = completed.get(12, TimeUnit.SECONDS);
        assertTrue(summary.contains("Test (test)") && summary.contains("revision 7") && summary.contains("v7"), summary);
        assertTrue(summary.contains("1.20.1") && summary.contains("forge 47"));
        fx(() -> {
            assertNull(settings.developmentPacksProperty().get());
            ((ButtonBase) pane.lookup("#pack-save")).fire();
            assertEquals(Subscription.parse(directory.toString(), encoded(signer)),
                    Objects.requireNonNull(settings.developmentPacksProperty().get()).custom());
            ((ButtonBase) pane.lookup("#pack-reset")).fire();
            assertNull(Objects.requireNonNull(settings.developmentPacksProperty().get()).custom());
            assertTrue(((TextField) pane.lookup("#pack-key")).getText().isEmpty());
            var continued = new AtomicInteger();
            var dialog = new PackSettingsPane(settings, continued::incrementAndGet);
            new Scene(dialog, 500, 400);
            dialog.applyCss();
            dialog.layout();
            ((TextField) dialog.lookup("#pack-address")).setText(directory.toString());
            ((TextField) dialog.lookup("#pack-key")).setText(encoded(signer));
            ((ButtonBase) dialog.lookup("#pack-save")).fire();
            assertEquals(1, continued.get());
            assertEquals(directory.toString(), ((TextField) pane.lookup("#pack-address")).getText());
            assertNull(dialog.lookup("#pack-reset"));
            return true;
        });
        assertEquals(2, requests.get());
    }

    /// Run UI operations on the toolkit thread without blocking its background completion callbacks.
    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(10, TimeUnit.SECONDS);
    }

    /// Cross-checks a Node.js-generated vector, including byte and directory binding.
    @Test
    void interoperability() throws Exception {
        String key = "MCowBQYDK2VwAyEAcXveVLkMqzZT27SglVeDT0DCSwU39LF4VOd7bi0Am7w=";
        byte[] signature = Base64.getDecoder().decode(
                "FZChUNJ4w8V02XuAlumUURciofJsIVP2D9hzAE0MykH/B569abbYD/W1vIiSwCBt9E4CUvteNKAnTt9rrq4cCA==");
        URI url = URI.create("https://packs.example.com/main/");
        PackTrust ring = PackTrust.development(List.of(encoded(signer), key), false);
        byte[] bytes = VECTOR.getBytes(StandardCharsets.UTF_8);
        assertEquals("test", ring.verify(url, bytes, signature).manifest().id());
        assertThrows(IOException.class, () -> ring.verify(url.resolve("/pre-test/"), bytes, signature));
        assertThrows(IOException.class, () -> ring.verify(url, (VECTOR + "\n").getBytes(StandardCharsets.UTF_8), signature));
        assertThrows(IOException.class, () -> trust.verify(url, bytes, signature));
    }

    /// No request leaves the client for an invalid directory.
    @ParameterizedTest
    @ValueSource(strings = {"http://example.com/main/", "http://localhost/main/", "file:///main/",
            "https://example.com/main", "https://example.com/a/../main/", "https://example.com/%2e%2e/",
            "https://example.com/main/?x", "https://user@example.com/main/", "https://example.com/main/#fragment"})
    void invalidDirectory(String url) {
        assertThrows(IOException.class, () -> client.fetch(URI.create(url)));
        assertEquals(0, requests.get());
    }

    /// Neither HTTPS-only mode nor a redirect may reach a plain HTTP target.
    @Test
    void transport() throws Exception {
        PackClient secure = new PackClient(PackTrust.development(List.of(encoded(signer)), false));
        assertThrows(IOException.class, () -> secure.fetch(main));
        assertEquals(0, requests.get());
        assertThrows(IOException.class, () -> client.fetch(main.resolve("/redirect/")));
        assertEquals(1, requests.get());
        assertThrows(IOException.class, () -> client.fetch(main));
        publish(main, VECTOR);
        responses.put("/main/manifest.json.sig", new byte[65]);
        assertThrows(IOException.class, () -> client.fetch(main));
        responses.put("/main/manifest.json", new byte[PackTrust.MAX_BYTES + 1]);
        assertThrows(IOException.class, () -> client.fetch(main));
        PackClient shortBudget = new PackClient(trust, Duration.ofMillis(100));
        assertThrows(HttpTimeoutException.class, () -> shortBudget.fetch(main.resolve("/slow/")));
    }

    /// Malformed JSON is only parsed after signature verification.
    @Test
    void verificationOrder() throws Exception {
        publish(main, VECTOR);
        responses.put("/main/manifest.json", new byte[]{'{'});
        assertTrue(assertThrows(IOException.class, () -> client.fetch(main)).getMessage().contains("signature"));
        publish(main, "{");
        assertTrue(assertThrows(IOException.class, () -> client.fetch(main)).getMessage().contains("manifest"));
        responses.remove("/main/manifest.json.sig");
        assertThrows(IOException.class, () -> client.fetch(main));
    }

    /// Separate paths and instance names survive restart. Checking alone cannot commit an update.
    @Test
    void subscriptions(@TempDir Path root) throws Exception {
        URI preview = main.resolve("/pre-test/");
        publish(main, VECTOR.replace("Test", "测试"));
        publish(preview, VECTOR.replace("test", "preview"));
        Path first = Files.createDirectory(root.resolve("first"));
        Path second = Files.createDirectory(root.resolve("second")).resolve("modpack.json");
        new PackSubscriptions(first.resolve("modpack.json"), trust).saveInstalled(client.fetch(main));
        PackSubscriptions other = new PackSubscriptions(second, trust);
        other.saveInstalled(client.fetch(preview));
        Path renamed = Files.move(first, root.resolve("renamed")).resolve("modpack.json");
        PackSubscriptions store = new PackSubscriptions(renamed, trust);
        var current = store.load().orElseThrow();
        assertEquals(main, current.directory());
        assertEquals("测试", current.manifest().name());
        assertEquals("YanyugeServer", JsonUtils.fromJsonFile(renamed,
                ModpackConfiguration.typeOf(JsonObject.class)).getType());
        assertEquals(preview, client.check(other.load().orElseThrow()).directory());
        assertThrows(IOException.class, () -> store.saveInstalled(other.load().orElseThrow()));
        publish(main, VECTOR.replace("\"revision\":1", "\"revision\":3"));
        var next = client.check(current);
        assertEquals(3, next.manifest().revision());
        assertEquals(current, store.load().orElseThrow());
        store.saveInstalled(next);
        assertEquals(next, store.load().orElseThrow());
        assertThrows(IOException.class, () -> store.saveInstalled(current));
        assertEquals(1, other.load().orElseThrow().manifest().revision());
    }

    /// Valid signatures cannot authorize an incompatible successor or reuse a revision for new bytes.
    @Test
    void incompatible() throws Exception {
        publish(main, VECTOR);
        var installed = client.fetch(main);
        assertEquals(installed, client.check(installed));
        String newer = VECTOR.replace("\"revision\":1", "\"revision\":2");
        for (String json : List.of(VECTOR.replace("\"revision\":1", "\"revision\":0"),
                VECTOR + " ", newer.replace("test", "another"), newer.replace("forge", "fabric"),
                VECTOR.replace("47", "48"), newer.replace("1.20.1", "1.21"))) {
            publish(main, json);
            assertThrows(IOException.class, () -> client.check(installed));
        }
    }

    /// A higher revision changes only one supported pin. A standalone envelope write cannot install it.
    @ParameterizedTest
    @ValueSource(strings = {"neoforge", "fabric", "forge", "quilt", "legacyfabric", "liteloader", "cleanroom"})
    void loaderPolicy(String type, @TempDir Path root) throws Exception {
        var vector = VECTOR.replace("forge", type);
        publish(main, vector);
        var installed = client.fetch(main);
        var store = new PackSubscriptions(root.resolve("modpack.cfg"), trust);
        store.saveInstalled(installed);
        publish(main, vector.replace("\"revision\":1", "\"revision\":2").replace("47", "46"));
        if (List.of("neoforge", "fabric", "forge").contains(type)) {
            var candidate = client.check(installed);
            assertEquals("46", candidate.manifest().game().loaderVersion());
            assertThrows(IOException.class, () -> store.saveInstalled(candidate));
        } else {
            assertThrows(IOException.class, () -> client.check(installed));
        }
        assertEquals(installed, store.load().orElseThrow());
    }

    /// Missing, foreign and corrupt state stay distinct. No failed write replaces the existing file.
    @Test
    void ownership(@TempDir Path root) throws Exception {
        Path file = root.resolve("modpack.json");
        PackSubscriptions store = new PackSubscriptions(file, trust);
        assertTrue(store.load().isEmpty());
        publish(main, VECTOR);
        var publication = client.fetch(main);
        String foreign = "{\"type\":\"Server\",\"manifest\":{}}";
        Files.writeString(file, foreign);
        assertTrue(store.load().isEmpty());
        assertThrows(IOException.class, () -> store.saveInstalled(publication));
        assertEquals(foreign, Files.readString(file));
        Files.writeString(file, "{");
        assertThrows(IOException.class, store::load);
        assertThrows(IOException.class, () -> store.saveInstalled(publication));
        assertEquals("{", Files.readString(file));
        Files.delete(file);
        store.saveInstalled(publication);
        String saved = Files.readString(file);
        for (String broken : List.of(saved.replace("/main/", "/pre-test/"), saved.replace("Test", "Other"),
                saved.replace("YanyugeServer", "Server"), saved.replace("\"version\":\"v1\"", "\"version\":\"v2\""),
                saved.replace("\"id\":\"test\"", "\"id\":\"other\""), saved.replace("\"signature\"", "\"missing\""))) {
            assertNotEquals(saved, broken);
            Files.writeString(file, broken);
            assertThrows(IOException.class, store::load);
        }
    }

    /// Reloads the original signed file list and rejects a different trust set at commit time.
    @Test
    void retainedFiles(@TempDir Path root) throws Exception {
        String json = VECTOR.replace("[]", """
                [{"path":"mods/a.jar","kind":"mod","policy":"managed","required":false,
                "modIds":["a","b"],"size":42,"sha256":"%s",
                "sources":[{"type":"http","url":"files/a.jar"}]}]
                """.formatted("ab".repeat(32)));
        publish(main, json);
        var candidate = client.fetch(main);
        Path file = root.resolve("modpack.json");
        KeyPair other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        PackTrust wrong = PackTrust.development(List.of(encoded(other)), true);
        PackSubscriptions untrusted = new PackSubscriptions(file, wrong);
        assertThrows(IOException.class, () -> untrusted.saveInstalled(candidate));
        assertTrue(Files.notExists(file));
        new PackSubscriptions(file, trust).saveInstalled(candidate);
        assertThrows(IOException.class, untrusted::load);
        var loaded = new PackSubscriptions(file, trust).load().orElseThrow();
        assertEquals(candidate, loaded);
        assertEquals(List.of("a", "b"), loaded.manifest().files().get(0).modIds());
    }

    /// P3 stages a verified relative payload without committing or altering the subscription.
    @Test
    void stagePublication(@TempDir Path root) throws Exception {
        byte[] payload = "fixture".getBytes(StandardCharsets.UTF_8);
        responses.put("/main/files/config", payload);
        publish(main, VECTOR.replace("[]", """
                [{"path":"config/test.toml","kind":"config","policy":"preserve","size":7,
                "sha256":"%s","sources":[{"type":"http","url":"files/config"}]}]
                """.formatted(DigestUtils.digestToString("SHA-256", payload))));
        var publication = client.fetch(main);
        var provider = new DownloadProvider();
        var cache = new DefaultCacheRepository(root.resolve("common"));
        var batch = new PackDownloads(provider, cache, trust, publication);
        Path staging = Files.createDirectory(root.resolve("staging"));
        Path staged = batch.stage(publication.manifest().files().get(0), staging, null).run();
        assertArrayEquals(payload, Files.readAllBytes(staged));
        assertEquals(3, requests.get());
        assertTrue(Files.notExists(root.resolve("modpack.json")));
        assertTrue(Files.notExists(root.resolve("config")));
        var forged = new PackTrust.Publication(main, VECTOR, publication.signature(), publication.manifest());
        assertThrows(IOException.class, () -> new PackDownloads(provider, cache, trust, forged));
    }

    /// Use a normal versions layout as the live repository, without touching desktop settings.
    private DefaultDependencyManager target(Path root) throws IOException {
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
    private PackInstall installer(DefaultDependencyManager target) {
        return new PackInstall(target, trust);
    }

    /// Sign one file, including the default-enabled optional mod case.
    private void publishFile(String path) throws Exception {
        byte[] payload = "fixture".getBytes(StandardCharsets.UTF_8);
        responses.put("/main/files/mod", payload);
        publish(main, VECTOR.replace("[]", """
                [{"path":"%s","kind":"mod","policy":"managed","modIds":["fixture"],"required":false,
                "size":7,"sha256":"%s","sources":[{"type":"http","url":"files/mod"}]}]
                """.formatted(path, DigestUtils.digestToString("SHA-256", payload))));
    }

    /// Loading is not emptiness. The listener must detach before a second snapshot arrives.
    @Test
    void waitForSnapshot(@TempDir Path root) {
        var repository = new PackWorkspace(root.resolve("versions"));
        var ready = new AtomicInteger();
        PackLaunch.afterLoad(repository, ready::incrementAndGet);
        assertEquals(0, ready.get());
        repository.refresh();
        repository.refresh();
        assertEquals(1, ready.get());
        assertEquals(0, requests.get());
    }

    /// The first-install branch is independent of inherited integrity settings.
    @Test
    void routeHomeClick() {
        var launched = new AtomicInteger();
        var chosen = new AtomicInteger();
        var installed = new AtomicInteger();
        var ordinary = new GameInstanceID("Ordinary");
        PackLaunch.route(false, 0, null, ignored -> fail(), () -> fail(), installed::incrementAndGet);
        PackLaunch.route(false, 1, null, ignored -> fail(), chosen::incrementAndGet, () -> fail());
        PackLaunch.route(false, 1, ordinary, selected -> {
            assertSame(ordinary, selected);
            launched.incrementAndGet();
        }, () -> fail(), () -> fail());
        PackLaunch.route(true, 1, ordinary, ignored -> fail(), () -> fail(), installed::incrementAndGet);
        assertEquals(1, launched.get());
        assertEquals(1, chosen.get());
        assertEquals(2, installed.get());
        assertEquals(0, requests.get());
    }

    /// A bad file leaves no live instance. A fresh attempt fetches once and launches once.
    @Test
    void retryFirstInstall(@TempDir Path root) throws Exception {
        var target = target(root);
        var repository = target.getGameRepository();
        publishFile("mods/optional.jar");
        responses.put("/main/files/mod", "corrupt".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> installer(target).install(main).run());
        assertTrue(Files.notExists(root.resolve("versions/Test")));
        assertEquals(0, repository.getInstanceCount());
        publishFile("mods/optional.jar");
        requests.set(0);
        var launched = new AtomicInteger();
        var retry = installer(target);
        var attempt = retry.install(main).thenComposeAsync(id -> PackLaunch.refresh(repository, retry, id, Runnable::run, instance -> {
            assertEquals("Test", id.id());
            assertEquals(root.resolve("versions/Test"), instance.getRunDirectory());
            assertEquals(root.resolve("versions/Test/modpack.cfg"), instance.getModpackConfigurationFile());
            launched.incrementAndGet();
        }));
        assertTrue(attempt.executor().test());
        assertEquals(1, launched.get());
        assertEquals(3, requests.get());
        assertEquals("fixture", Files.readString(root.resolve("versions/Test/mods/optional.jar")));
        assertEquals("client", Files.readString(root.resolve("versions/Test/Test.jar")));
        var instance = repository.getInstance(new GameInstanceID("Test"));
        assertEquals(main, new PackSubscriptions(instance, trust).load().orElseThrow().directory());
        assertTrue(Files.notExists(root.resolve("mods")));
        try (var paths = Files.list(root)) {
            assertFalse(paths.anyMatch(path -> path.getFileName().toString().startsWith(".yanyuge-install-")));
        }
    }

    /// Count registered and unregistered owners without modifying either.
    @Test
    void preserveOrdinaryInstance(@TempDir Path root) throws Exception {
        Path ordinary = Files.createDirectories(root.resolve("versions/Test"));
        Files.writeString(ordinary.resolve("Test.json"), "{\"mainClass\":\"ordinary.Main\"}");
        Files.createDirectory(root.resolve("versions/Test-2"));
        var target = target(root);
        assertEquals(1, target.getGameRepository().getInstanceCount());
        publish(main, VECTOR);
        assertEquals("Test-3", installer(target).install(main).run().id());
        assertEquals("{\"mainClass\":\"ordinary.Main\"}", Files.readString(ordinary.resolve("Test.json")));
        assertTrue(Files.notExists(ordinary.resolve("modpack.cfg")));
        assertEquals(2, requests.get());
    }

    /// A missing binding during refresh must not hand an ordinary instance to launch.
    @Test
    void lostBindingBeforeLaunch(@TempDir Path root) throws Exception {
        var manager = target(root);
        var install = installer(manager);
        publish(main, VECTOR);
        var id = install.install(main).run();
        Files.delete(root.resolve("versions/Test/modpack.cfg"));
        assertThrows(IOException.class, () -> PackLaunch.refresh(manager.getGameRepository(), install, id,
                Runnable::run, ignored -> fail()).run());
        assertEquals(2, requests.get());
    }

    /// Dynamic HMCL paths must remain reserved even when P1 accepts the entry.
    @ParameterizedTest
    @ValueSource(strings = {"TEST.json", "Test.jar/file", "MODPACK.cfg"})
    void rejectMetadata(String path, @TempDir Path root) throws Exception {
        publishFile(path);
        assertThrows(IOException.class, () -> installer(target(root)).install(main).run());
        assertEquals(2, requests.get());
        assertTrue(Files.notExists(root.resolve("versions/Test")));
    }

    /// An external directory must never receive files through a redirected versions parent.
    @Test
    void rejectLink(@TempDir Path root) throws Exception {
        Path outside = Files.createDirectory(root.resolve("outside"));
        try {
            Files.createSymbolicLink(root.resolve("versions"), outside);
        } catch (IOException | UnsupportedOperationException e) {
            // Standard Windows users can create junctions without symbolic link privileges.
            if (!System.getProperty("os.name").startsWith("Windows"))
                org.junit.jupiter.api.Assumptions.abort("Symbolic links unavailable");
            var junction = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                    "New-Item -ItemType Junction -Path versions -Target (Resolve-Path outside).Path -ErrorAction Stop")
                    .directory(root.toFile()).start();
            assertEquals(0, junction.waitFor());
        }
        publish(main, VECTOR);
        assertThrows(IOException.class, () -> installer(target(root)).install(main).run());
        assertTrue(Files.notExists(outside.resolve("Test")));
    }

    /// Refuse to overwrite another owner arriving after the initial name check.
    @Test
    void occupiedDestination(@TempDir Path root) throws Exception {
        Path destination = root.resolve("versions/Test");
        publishFile("mods/optional.jar");
        server.createContext("/main/files/mod", exchange -> {
            Files.createDirectory(destination);
            Files.writeString(destination.resolve("player.txt"), "keep");
            respond(exchange);
        });
        assertThrows(IOException.class, () -> installer(target(root)).install(main).run());
        assertEquals("keep", Files.readString(destination.resolve("player.txt")));
        assertTrue(Files.notExists(destination.resolve("modpack.cfg")));
    }

    /// Resolve the real inheritance chain and consume the first-install exemption.
    @Test
    void inheritedChecks() {
        var preset = new GameSettings.Preset(GameSettingsPresetID.NIL);
        var local = new GameSettings.Instance();
        var settings = GameSettings.resolve(preset, local);
        assertTrue(PackCheck.enabled(settings, false));
        assertFalse(PackCheck.enabled(settings, true));
        preset.notCheckGameProperty().setValue(true);
        assertFalse(PackCheck.enabled(settings, false));
        local.getOverrideProperties().add(GameSettings.PROPERTY_NOT_CHECK_GAME);
        local.notCheckGameProperty().setValue(false);
        assertTrue(PackCheck.enabled(settings, false));
        preset.notCheckGameProperty().setValue(false);
        local.notCheckGameProperty().setValue(true);
        assertFalse(PackCheck.enabled(settings, false));
    }

    /// Build a registered desktop-layout instance without touching the user's settings.
    private DefaultDependencyManager registered(Path root) throws IOException {
        Path folder = Files.createDirectories(root.resolve("versions/Test"));
        Files.writeString(folder.resolve("Test.json"), """
                {"mainClass":"fixture.Main","root":true,"patches":[{"id":"game","version":"1.20.1"},{"id":"forge","version":"47"}]}""");
        return target(root);
    }

    /// Ordinary instances and the original Server provider must never enter the custom check.
    @Test
    void ordinaryAndServer(@TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        var check = new PackCheck(instance, manager, () -> fail(), new PackGame());
        assertFalse(check.managed());
        Files.writeString(instance.getModpackConfigurationFile(), "{\"type\":\"Server\",\"manifest\":{}}");
        assertFalse(check.managed());
        assertEquals(0, requests.get());
        assertTrue(Files.notExists(instance.getInstanceRoot().resolve(".hmcl")));
    }

    /// One manual click follows the clicked instance, waits for consent and never admits a game.
    @Test
    void manualUpdate(@TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        var store = new PackSubscriptions(instance, trust);
        URI channel = main.resolve("/another/");
        publishRevision(channel, 1, "first");
        store.saveInstalled(client.fetch(channel));
        Path file = Files.createDirectories(instance.getInstanceRoot().resolve("config")).resolve("channel.txt");
        Files.writeString(file, "first");
        var game = new PackGame();
        var check = new PackCheck(instance, manager, () -> trust, game);
        assertTrue(check.managed());
        requests.set(0);
        assertEquals(PackCheck.Result.DONE, check.manual(false).run(), check::message);
        assertTrue(check.message().contains("v1"));
        assertEquals(2, requests.get());
        assertFalse(game.launching());

        publishRevision(channel, 2, "second");
        assertEquals(PackCheck.Result.CONFIRM, check.manual(false).run(), check::message);
        assertTrue(check.message().contains("v2"));
        assertEquals(4, requests.get());
        assertEquals("first", Files.readString(file));
        assertEquals(1, store.load().orElseThrow().manifest().revision());
        assertFalse(game.launching());
        var update = check.manual(true);
        assertTrue(update.executor().test());
        assertEquals(PackCheck.Result.DONE, update.getResult(), check::message);
        assertEquals(5, requests.get());
        assertEquals("second", Files.readString(file));
        assertEquals(2, store.load().orElseThrow().manifest().revision());
        assertFalse(game.launching());
        try (var ignored = PackUpdate.gameLease(instance)) {
            assertFalse(check.pending());
        }
    }

    /// A new revision with the same label requires consent. A changed plan or bad signature cannot write.
    @Test
    void manualReview(@TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        var store = new PackSubscriptions(instance, trust);
        publish(main, VECTOR);
        store.saveInstalled(client.fetch(main));
        var game = new PackGame();
        var check = new PackCheck(instance, manager, () -> trust, game);
        publish(main, VECTOR.replace("\"revision\":1", "\"revision\":2"));
        assertEquals(PackCheck.Result.CONFIRM, check.manual(false).run(), check::message);
        assertTrue(check.message().contains("2"));
        assertEquals(PackCheck.Result.DONE, check.manual(true).run(), check::message);
        assertEquals(2, store.load().orElseThrow().manifest().revision());

        publishRevision(main, 3, "third");
        assertEquals(PackCheck.Result.CONFIRM, check.manual(false).run(), check::message);
        Path file = Files.createDirectories(instance.getInstanceRoot().resolve("config")).resolve("channel.txt");
        Files.writeString(file, "changed after review");
        assertEquals(PackCheck.Result.FAILED, check.manual(true).run());
        assertEquals("changed after review", Files.readString(file));
        assertEquals(2, store.load().orElseThrow().manifest().revision());
        publish(main, VECTOR, KeyPairGenerator.getInstance("Ed25519").generateKeyPair());
        assertEquals(PackCheck.Result.FAILED, check.manual(false).run());
        assertEquals("changed after review", Files.readString(file));
        int before = requests.get();
        Files.writeString(instance.getModpackConfigurationFile(), "{\"type\":\"YanyugeServer\",\"manifest\":");
        assertTrue(check.managed());
        assertEquals(PackCheck.Result.FAILED, check.manual(false).run());
        assertEquals(before, requests.get());
        assertFalse(game.launching());
    }

    /// A manual check explains local loader drift before any repair and refreshes the original instance.
    @Test
    void manualLoader(@TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        publish(main, VECTOR);
        var installed = client.fetch(main);
        new PackSubscriptions(instance, trust).saveInstalled(installed);
        Path live = instance.getManifestFile();
        String edited = Files.readString(live).replace("47", "47.2.0");
        Files.writeString(live, edited);
        var game = new PackGame();
        var pin = installed.manifest().game();
        var check = new PackCheck(instance, PackLoaderTest.manager(instance, pin), () -> trust, game);
        requests.set(0);
        assertEquals(PackCheck.Result.CONFIRM, check.manual(false).run(), check::message);
        assertTrue(check.message().contains("47.2.0"));
        assertEquals(edited, Files.readString(live));
        assertEquals(PackCheck.Result.DONE, check.manual(true).run(), check::message);
        assertEquals(2, requests.get());
        assertEquals("47", PackLoader.installed(instance.getRepository().getInstance(instance.getId()), pin));
        assertFalse(game.launching());
    }

    /// A same-release repair cannot write while a launch owns the instance, and can be retried afterwards.
    @Test
    void manualRepair(@TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        publishRevision(main, 1, "first");
        new PackSubscriptions(instance, trust).saveInstalled(client.fetch(main));
        Path file = Files.createDirectories(instance.getInstanceRoot().resolve("config")).resolve("channel.txt");
        Files.writeString(file, "changed");
        var check = new PackCheck(instance, manager, () -> trust, new PackGame());
        assertEquals(PackCheck.Result.CONFIRM, check.manual(false).run(), check::message);
        try (var ignored = PackUpdate.gameLease(instance)) {
            var repair = check.manual(true);
            assertTrue(repair.executor().test());
            assertEquals(PackCheck.Result.FAILED, repair.getResult(), check::message);
            assertEquals("changed", Files.readString(file));
        }
        assertEquals(PackCheck.Result.CONFIRM, check.manual(false).run(), check::message);
        assertEquals("changed", Files.readString(file));
        assertEquals(PackCheck.Result.DONE, check.manual(true).run(), check::message);
        assertEquals("first", Files.readString(file));
    }

    /// Fire the real HMCL buttons in an isolated scene. Acknowledging or cancelling never starts work.
    @Test
    @EnabledIf("org.jackhuang.hmcl.JavaFXLauncher#isStarted")
    void manualDialogs() throws Exception {
        fx(() -> {
            for (var result : List.of(PackCheck.Result.CONFIRM, PackCheck.Result.FAILED, PackCheck.Result.DONE)) {
                var clicks = new AtomicInteger();
                var dialog = PackManualUpdate.dialog(result, "Test · v1", clicks::incrementAndGet);
                new Scene(dialog, 450, 240);
                dialog.applyCss();
                dialog.layout();
                dialog.getCancelButton().fire();
                assertEquals(0, clicks.get());
                if (result != PackCheck.Result.DONE) {
                    var retry = PackManualUpdate.dialog(result, "Test · v1", clicks::incrementAndGet);
                    var action = assertInstanceOf(ButtonBase.class, retry.lookup(".dialog-accept"));
                    action.fire();
                    assertEquals(1, clicks.get());
                }
            }
            return true;
        });
    }

    /// No key lookup, hash or repair when checks are off, even for an externally disabled required mod.
    @Test
    void uncheckedRequired(@TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        publishFile("mods/required.jar");
        String json = new String(responses.get("/main/manifest.json"), StandardCharsets.UTF_8);
        publish(main, json.replace("false", "true"));
        new PackSubscriptions(instance, trust).saveInstalled(client.fetch(main));
        Path mods = Files.createDirectory(instance.getInstanceRoot().resolve("mods"));
        Files.writeString(mods.resolve("required.jar.disabled"), "changed");
        requests.set(0);
        var game = new PackGame();
        var check = new PackCheck(instance, manager, () -> fail(), game);
        assertTrue(check.managed());
        assertEquals(PackCheck.Result.LAUNCH, check.run(false).run());
        game.release();
        assertEquals(0, requests.get());
        assertTrue(Files.notExists(mods.resolve("required.jar")));
        assertEquals("changed", Files.readString(mods.resolve("required.jar.disabled")));
    }

    /// A single check follows the original directory and commits its newer publication before admission.
    @Test
    void updateBeforeLaunch(@TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        var store = new PackSubscriptions(instance, trust);
        URI preview = main.resolve("/pre-test/");
        publish(preview, VECTOR);
        store.saveInstalled(client.fetch(preview));
        publish(preview, VECTOR.replace("\"revision\":1", "\"revision\":3"));
        requests.set(0);
        var game = new PackGame();
        var check = new PackCheck(instance, manager, () -> trust, game);
        var task = check.run(true);
        assertTrue(task.executor().test());
        assertEquals(PackCheck.Result.LAUNCH, task.getResult());
        assertEquals(3, store.load().orElseThrow().manifest().revision());
        assertEquals(2, requests.get());
        assertThrows(IOException.class, () -> PackUpdate.gameLease(instance));
        game.release();
        try (var ignored = PackUpdate.gameLease(instance)) {
            assertEquals(2, requests.get());
        }
    }

    /// A component-only release can advance and roll back without replacing the account or instance ID.
    @Test
    void loaderOnly(@TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        Path live = instance.getManifestFile();
        Files.writeString(live, Files.readString(live).replace("\"root\":true", "\"root\":true,\"hidden\":true"));
        var store = new PackSubscriptions(instance, trust);
        publish(main, VECTOR);
        store.saveInstalled(client.fetch(main));
        for (int revision : List.of(3, 4)) {
            String version = revision == 3 ? "47.3.0" : "47";
            publish(main, VECTOR.replace("\"revision\":1", "\"revision\":" + revision).replace("47", version));
            var target = client.fetch(main);
            requests.set(0);
            var game = new PackGame();
            var check = new PackCheck(instance, PackLoaderTest.manager(instance, target.manifest().game()), () -> trust, game);
            var task = check.run(true);
            assertTrue(task.executor().test());
            assertEquals(PackCheck.Result.LAUNCH, task.getResult(), check::message);
            assertNotSame(instance, check.instance());
            assertTrue(check.instance().getManifest().isHidden());
            assertSame(instance.getRepository().getInstance(instance.getId()), check.instance());
            instance = check.instance();
            assertEquals(version, PackLoader.installed(instance, target.manifest().game()));
            assertEquals(target, store.load().orElseThrow());
            assertEquals(2, requests.get());
            game.release();
        }
    }

    /// An unexpected local pin is never replaced until explicitly approved, including same-revision repair.
    @ParameterizedTest
    @ValueSource(strings = {"confirm", "stale", "cancel"})
    void localLoaderDecision(String choice, @TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        publish(main, VECTOR);
        var installed = client.fetch(main);
        new PackSubscriptions(instance, trust).saveInstalled(installed);
        Path live = instance.getManifestFile();
        String edited = Files.readString(live).replace("47", "47.2.0");
        Files.writeString(live, edited);
        var game = new PackGame();
        var check = new PackCheck(instance, PackLoaderTest.manager(instance, installed.manifest().game()), () -> trust, game);
        requests.set(0);
        assertEquals(PackCheck.Result.CONFIRM, check.run(true).run(), check::message);
        assertTrue(check.message().contains("47.2.0"));
        assertFalse(game.launching());
        assertEquals(edited, Files.readString(live));
        if ("confirm".equals(choice)) {
            assertEquals(PackCheck.Result.LAUNCH, check.confirm().run(), check::message);
            assertEquals("47", PackLoader.installed(check.instance(), installed.manifest().game()));
            game.release();
        } else if ("stale".equals(choice)) {
            Files.writeString(live, edited + " ");
            assertEquals(PackCheck.Result.REPAIR, check.confirm().run());
            assertEquals(edited + " ", Files.readString(live));
        } else {
            var decision = new PackStartup.Decision(true, ignored -> fail());
            decision.cancel();
            decision.accept();
            assertEquals(edited, Files.readString(live));
        }
        assertEquals(2, requests.get());
    }

    /// Missing remote pins leave a matching old installation available only after the player's choice.
    @Test
    void unavailableLoader(@TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        publish(main, VECTOR);
        var store = new PackSubscriptions(instance, trust);
        var old = client.fetch(main);
        store.saveInstalled(old);
        publish(main, VECTOR.replace("\"revision\":1", "\"revision\":2").replace("47", "47.5"));
        var game = new PackGame();
        var check = new PackCheck(instance, manager, () -> trust, game);
        assertEquals(PackCheck.Result.ASK, check.run(true).run(), check::message);
        assertFalse(game.launching());
        assertEquals(old, store.load().orElseThrow());
        assertEquals(PackCheck.Result.LAUNCH, check.run(false).run());
        game.release();
    }

    /// A second process may finish a release while the first is waiting for a decision.
    @Test
    void refreshedOnContinue(@TempDir Path root) throws Exception {
        var manager = registered(root);
        var initial = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        publish(main, VECTOR);
        var installed = client.fetch(main);
        new PackSubscriptions(initial, trust).saveInstalled(installed);
        responses.clear();
        var game = new PackGame();
        var check = new PackCheck(initial, manager, () -> trust, game);
        assertEquals(PackCheck.Result.ASK, check.run(true).run());

        var second = new PackWorkspace(root.resolve("versions"));
        second.refresh();
        var instance = second.getInstance(initial.getId());
        publish(main, VECTOR.replace("\"revision\":1", "\"revision\":2").replace("47", "47.3"));
        var target = client.check(installed);
        var update = new PackUpdate(instance, trust, () -> false);
        update.apply(PackLoaderTest.manager(instance, target.manifest().game()), update.plan(target)).run();

        requests.set(0);
        assertEquals(PackCheck.Result.LAUNCH, check.run(false).run(), check::message);
        assertEquals("47.3", PackLoader.installed(check.instance(), target.manifest().game()));
        assertEquals(0, requests.get());
        game.release();
    }

    /// Failure requires a choice. Neither Cancel nor Continue sends another request.
    @ParameterizedTest
    @ValueSource(strings = {"missing", "invalid", "damaged", "timeout", "checksum"})
    void failedCheck(String source, @TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        publish(main, VECTOR);
        new PackSubscriptions(instance, trust).saveInstalled(client.fetch(main));
        if (source.equals("damaged"))
            Files.writeString(instance.getModpackConfigurationFile(), "{\"type\":\"YanyugeServer\",\"manifest\":");
        if (source.equals("invalid"))
            responses.put("/main/manifest.json.sig", new byte[64]);
        if (source.equals("missing"))
            responses.clear();
        if (source.equals("checksum")) {
            publishFile("mods/optional.jar");
            String json = new String(responses.get("/main/manifest.json"), StandardCharsets.UTF_8);
            publish(main, json.replace("\"revision\":1", "\"revision\":2"));
            responses.put("/main/files/mod", "corrupt".getBytes(StandardCharsets.UTF_8));
        }
        requests.set(0);
        var game = new PackGame();
        var check = new PackCheck(instance, manager, () -> {
            if (source.equals("timeout"))
                throw new HttpTimeoutException("https://example.invalid/private");
            return trust;
        }, game);
        assertTrue(check.managed());
        assertEquals(PackCheck.Result.ASK, check.run(true).run());
        assertFalse(check.message().contains("https://"));
        assertFalse(check.message().contains(root.toString()));
        if (source.equals("missing"))
            assertTrue(check.message().contains("404"));
        if (source.equals("checksum")) {
            assertTrue(check.message().contains("SHA-256"), check.message());
            assertTrue(check.message().contains("mods/optional.jar"));
            assertEquals(1, new PackSubscriptions(instance, trust).load().orElseThrow().manifest().revision());
        }
        int count = requests.get();
        var cancelled = new PackStartup.Decision(false, ignored -> fail());
        cancelled.cancel();
        cancelled.accept();
        AtomicInteger launches = new AtomicInteger();
        var continued = new PackStartup.Decision(false, retry -> {
            assertFalse(retry);
            assertEquals(PackCheck.Result.LAUNCH, assertDoesNotThrow(() -> check.run(retry).run()));
            launches.incrementAndGet();
        });
        continued.accept();
        continued.accept();
        game.release();
        assertEquals(1, launches.get());
        assertEquals(count, requests.get());
    }

    /// Publish a distinct managed payload under the same pack ID and instance display name on both tracks.
    private void publishRevision(URI directory, int revision, String value) throws Exception {
        byte[] payload = value.getBytes(StandardCharsets.UTF_8);
        responses.put(directory.getPath() + "files/channel", payload);
        publish(directory, VECTOR.replace("\"revision\":1", "\"revision\":" + revision)
                .replace("\"v1\"", "\"v" + revision + "\"").replace("[]", """
                        [{"path":"config/channel.txt","kind":"config","policy":"managed",
                          "size":%d,"sha256":"%s","sources":[{"type":"http","url":"files/channel"}]}]
                        """.formatted(payload.length, DigestUtils.digestToString("SHA-256", payload))));
    }

    /// Refresh through the home-page handoff and check that admission does not fetch a second publication.
    private GameInstanceID installChannel(DefaultDependencyManager manager, URI directory) throws Exception {
        int before = requests.get();
        var install = installer(manager);
        var installation = install.install(directory);
        assertTrue(installation.executor().test(), install::failure);
        var id = Objects.requireNonNull(installation.getResult());
        var calls = new AtomicInteger();
        PackLaunch.refresh(manager.getGameRepository(), install, id, Runnable::run, instance -> {
            var game = new PackGame();
            try {
                var check = new PackCheck(instance, manager, () -> fail(), game);
                assertTrue(check.managed());
                assertEquals(PackCheck.Result.LAUNCH, assertDoesNotThrow(() -> check.run(false).run()));
                calls.incrementAndGet();
            } finally {
                game.release();
            }
        }).run();
        assertEquals(1, calls.get());
        assertEquals(3, requests.get() - before);
        return id;
    }

    /// Resolve the latest repository member on each click and verify the persisted binding after admission.
    private void launchChannel(DefaultDependencyManager manager, GameInstanceID id, URI directory,
                               int revision, String expected) throws Exception {
        var repository = manager.getGameRepository();
        repository.refresh();
        var instance = repository.getInstance(id);
        var game = new PackGame();
        try {
            var check = new PackCheck(instance, manager, () -> trust, game);
            var task = check.run(true);
            assertTrue(task.executor().test());
            assertEquals(PackCheck.Result.LAUNCH, task.getResult(), check::message);
            assertTrue(game.launching());
            var publication = new PackSubscriptions(instance, trust).load().orElseThrow();
            assertEquals(directory, publication.directory());
            assertEquals(revision, publication.manifest().revision());
            assertEquals(expected, Files.readString(instance.getRunDirectory().resolve("config/channel.txt")));
        } finally {
            game.release();
        }
    }

    /// Two live installations share a cache but never a binding, revision, working directory or payload.
    @Test
    void parallelChannels(@TempDir Path root) throws Exception {
        var manager = target(root);
        URI preview = main.resolve("/pre-test/");
        publishRevision(main, 1, "stable-one");
        publishRevision(preview, 8, "preview-eight");
        var stableId = installChannel(manager, main);
        var previewId = installChannel(manager, preview);
        assertNotEquals(stableId, previewId);
        var repository = manager.getGameRepository();
        assertEquals(2, repository.getInstanceCount());
        Path stableRoot = repository.getInstance(stableId).getRunDirectory();
        Path previewRoot = repository.getInstance(previewId).getRunDirectory();
        Path player = Files.writeString(stableRoot.resolve("player.txt"), "keep");
        publishRevision(main, 2, "stable-two");
        publishRevision(preview, 9, "preview-nine");
        launchChannel(manager, stableId, main, 2, "stable-two");
        assertEquals("preview-eight", Files.readString(previewRoot.resolve("config/channel.txt")));
        launchChannel(manager, previewId, preview, 9, "preview-nine");
        publishRevision(main, 5, "stable-five");
        launchChannel(manager, stableId, main, 5, "stable-five");
        assertEquals("preview-nine", Files.readString(previewRoot.resolve("config/channel.txt")));
        assertEquals("keep", Files.readString(player));
        assertTrue(Files.notExists(previewRoot.resolve("player.txt")));
        assertEquals(15, requests.get());
        launchChannel(manager, stableId, main, 5, "stable-five");
        assertEquals(17, requests.get());
    }

    /// Stand-in for the game, checking its working directory independently of launcher memory.
    @NotNullByDefault
    public static final class LocalClient {
        /// Fail the child process if the old version is no longer intact.
        public static void main(String @Unmodifiable [] args) throws IOException {
            if (!"second".equals(Files.readString(Path.of("config/channel.txt")))
                    || !"client".equals(Files.readString(Path.of(args[0] + ".jar"))))
                throw new IOException("Incomplete local installation");
        }
    }

    /// Hand off the lease to a real JVM in the selected instance without starting Minecraft.
    private static void startLocalClient(PackGame game, Path directory, GameInstanceID id) throws Exception {
        Path classes = Path.of(LocalClient.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var child = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(),
                "-cp", classes.toString(), LocalClient.class.getName(), id.id()).directory(directory.toFile()).start();
        try {
            game.started(child.toHandle());
            assertTrue(child.waitFor(15, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue());
        } finally {
            if (child.isAlive())
                child.destroyForcibly();
        }
    }

    /// A failed upgrade must leave the previous revision usable until a later click succeeds.
    @Test
    void continueAfterBrokenUpgrade(@TempDir Path root) throws Exception {
        var manager = target(root);
        publishRevision(main, 1, "first");
        var id = installChannel(manager, main);
        publishRevision(main, 2, "second");
        launchChannel(manager, id, main, 2, "second");
        var instance = manager.getGameRepository().getInstance(id);
        Path config = instance.getModpackConfigurationFile();
        String previous = Files.readString(config);
        publishRevision(main, 3, "third");
        responses.put("/main/files/channel", "wrong".getBytes(StandardCharsets.UTF_8));
        var game = new PackGame();
        var check = new PackCheck(instance, manager, () -> trust, game);
        var task = check.run(true);
        assertTrue(task.executor().test());
        assertEquals(PackCheck.Result.ASK, task.getResult(), check::message);
        assertTrue(check.message().contains("SHA-256"));
        assertFalse(game.launching());
        assertFalse(check.pending());
        int failedAt = requests.get();
        responses.clear();
        var calls = new AtomicInteger();
        var decision = new PackStartup.Decision(false, retry -> {
            assertFalse(retry);
            assertEquals(PackCheck.Result.LAUNCH, assertDoesNotThrow(() -> check.run(retry).run()));
            assertTrue(game.launching());
            assertEquals(previous, assertDoesNotThrow(() -> Files.readString(config)));
            assertDoesNotThrow(() -> startLocalClient(game, instance.getRunDirectory(), id));
            calls.incrementAndGet();
        });
        try {
            decision.accept();
            decision.accept();
            assertEquals(1, calls.get());
            assertEquals(failedAt, requests.get());
        } finally {
            game.release();
        }
        publishRevision(main, 3, "third");
        launchChannel(manager, id, main, 3, "third");
    }

    /// The original Server provider still owns its own remote manifest and override downloads.
    @Test
    void originalServerCompletion(@TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        var check = new PackCheck(instance, manager, () -> fail(), new PackGame());
        assertFalse(check.managed());
        String api = main.resolve("/original").toString();
        var original = new ServerModpackManifest("Original", "", "1", "", api, List.of(), List.of());
        var config = instance.getModpackConfigurationFile();
        JsonUtils.writeToJsonFile(config, new ModpackConfiguration<>(original, "Server", "Original", "1", List.of()));
        byte[] data = "original".getBytes(StandardCharsets.UTF_8);
        responses.put("/original/overrides/note.txt", data);
        responses.put("/original/server-manifest.json", """
                {"name":"Original","version":"2","fileApi":"%s","addons":[],
                 "files":[{"path":"note.txt","hash":"%s"}]}
                """.formatted(api, DigestUtils.digestToString("SHA-256", data)).getBytes(StandardCharsets.UTF_8));
        assertFalse(check.managed());
        assertNull(ModpackHelper.getProviderByType("YanyugeServer"));
        var provider = Objects.requireNonNull(ModpackHelper.getProviderByType("Server"));
        assertSame(ServerModpackProvider.INSTANCE, provider);
        // The upstream task creates its manifest request in preExecute, which requires the executor.
        var executor = provider.createCompletionTask(manager, instance).executor();
        executor.addTaskListener(new TaskListener() {
            /// Route upstream GET and file tasks to the fixture cache without changing the global singleton.
            @Override
            public void onReady(Task<?> task) {
                if (task instanceof FetchTask<?> fetch)
                    fetch.setCacheRepository(manager.getCacheRepository());
            }
        });
        if (!executor.test())
            throw new AssertionError("Original Server completion failed", executor.getException());
        assertEquals(2, requests.get());
        assertEquals("original", Files.readString(instance.getRunDirectory().resolve("note.txt")));
        var loaded = JsonUtils.fromJsonFile(config, ModpackConfiguration.typeOf(ServerModpackManifest.class));
        assertEquals("Server", loaded.getType());
        assertEquals("2", loaded.getManifest().getVersion());
        assertFalse(check.managed());
        assertTrue(Files.notExists(instance.getInstanceRoot().resolve(".hmcl/state/yanyuge-pack")));
    }

    /// Hold the body open after one chunk. Cancellation must stop both asset and nested pack reads.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancelBlockedDownload(boolean install, @TempDir Path root) throws Exception {
        var manager = target(root);
        publishFile("mods/optional.jar");
        var release = new CountDownLatch(1);
        var received = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var transfers = new AtomicInteger();
        server.createContext("/main/files/mod", exchange -> {
            try (exchange) {
                transfers.incrementAndGet();
                exchange.sendResponseHeaders(200, 7);
                var output = exchange.getResponseBody();
                output.write("fix".getBytes(StandardCharsets.UTF_8));
                output.flush();
                try {
                    release.await(20, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                output.write("ture".getBytes(StandardCharsets.UTF_8));
            }
        });
        Path asset = root.resolve("asset.bin");
        Task<?> task;
        if (install) {
            task = installer(manager).install(main);
        } else {
            var fetch = new FileDownloadTask(main.resolve("files/mod").toString(), asset);
            fetch.setCacheRepository(manager.getCacheRepository());
            task = fetch;
        }
        var launches = new AtomicInteger();
        var executor = task.thenRunAsync(launches::incrementAndGet).executor();
        var progress = new PackProgress(executor);
        executor.addTaskListener(new TaskListener() {
            /// Only cancel once the actual transfer has delivered the first bytes.
            @Override
            public void onTaskProgress(Task<?> current, double fraction) {
                if ((install ? PackDownloads.isTransfer(current) : current == task) && fraction > 0 && fraction < 1)
                    received.countDown();
            }

            /// Wait for all cleanup, not just the cancellation flag.
            @Override
            public void onStop(boolean success, TaskExecutor finished) {
                stopped.countDown();
            }
        });
        executor.start();
        try {
            assertTrue(received.await(10, TimeUnit.SECONDS));
            // Allow the read loop to block waiting for the missing bytes.
            assertFalse(stopped.await(150, TimeUnit.MILLISECONDS));
            progress.cancel();
            assertTrue(executor.isCancelled());
            if (Schedulers.io() instanceof UnboundedExecutorService pool && pool.isVirtual())
                assertTrue(stopped.await(3, TimeUnit.SECONDS), "Download blocked until server resumed");
        } finally {
            release.countDown();
            assertTrue(stopped.await(10, TimeUnit.SECONDS));
        }
        assertInstanceOf(CancellationException.class, executor.getException());
        assertEquals(1, transfers.get());
        assertEquals(0, launches.get());
        assertTrue(Files.notExists(asset));
        assertTrue(Files.notExists(root.resolve("versions/Test")));
        try (var paths = Files.list(root)) {
            assertFalse(paths.anyMatch(path -> path.getFileName().toString().startsWith(".yanyuge-install-")));
        }
    }

    /// A cancelled check never offers the old version or proceeds to game admission.
    @Test
    void cancelledCheck(@TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        var check = new PackCheck(instance, manager, () -> {
            throw new CancellationException();
        }, new PackGame());
        assertEquals(PackCheck.Result.CANCEL, check.run(true).run());
        assertEquals(0, requests.get());
    }

    /// A trusted but unusable baseline cannot be launched after a failed update.
    @Test
    void brokenRequired(@TempDir Path root) throws Exception {
        var manager = registered(root);
        var instance = manager.getGameRepository().getInstance(new GameInstanceID("Test"));
        publishFile("mods/required.jar");
        String json = new String(responses.get("/main/manifest.json"), StandardCharsets.UTF_8);
        publish(main, json.replace("false", "true"));
        new PackSubscriptions(instance, trust).saveInstalled(client.fetch(main));
        responses.clear();
        var check = new PackCheck(instance, manager, () -> trust, new PackGame());
        assertEquals(PackCheck.Result.REPAIR, check.run(true).run());
    }
}
