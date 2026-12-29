// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import com.google.gson.JsonParser;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.setting.LauncherSettings;
import org.jackhuang.hmcl.task.FileDownloadTask;
import org.jackhuang.hmcl.task.Schedulers;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.task.TaskExecutor;
import org.jackhuang.hmcl.task.TaskListener;
import org.jackhuang.hmcl.task.UnboundedExecutorService;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import xin.yanyuge.launcher.Distribution;
import xin.yanyuge.launcher.modpack.download.PackDownloads;
import xin.yanyuge.launcher.modpack.subscription.PackSettings.Subscription;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/// First installation, channel selection, cleanup and protected instance paths.
@NotNullByDefault
class PackInstallTest extends PackFixture {
    /// Initialize the isolated signing and loopback fixture.
    PackInstallTest() throws Exception {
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

    /// Reserve both visible and hidden instances as well as unregistered folders, preserving local settings.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preserveExistingInstance(boolean hidden, @TempDir Path root) throws Exception {
        Path ordinary = Files.createDirectories(root.resolve("versions/Test"));
        String manifest = "{\"mainClass\":\"ordinary.Main\",\"hidden\":" + hidden + "}";
        Files.writeString(ordinary.resolve("Test.json"), manifest);
        Files.writeString(ordinary.resolve("options.txt"), "renderDistance:8");
        Files.createDirectory(root.resolve("versions/Test-2"));
        var target = target(root);
        assertEquals(1, target.getGameRepository().getInstanceCount());
        publish(main, VECTOR);
        assertEquals("Test-3", installer(target).install(main).run().id());
        assertEquals(manifest, Files.readString(ordinary.resolve("Test.json")));
        assertEquals("renderDistance:8", Files.readString(ordinary.resolve("options.txt")));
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
}
