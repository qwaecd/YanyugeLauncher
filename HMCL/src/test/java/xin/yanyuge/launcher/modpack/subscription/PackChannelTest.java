// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.game.ModpackHelper;
import org.jackhuang.hmcl.modpack.ModpackConfiguration;
import org.jackhuang.hmcl.modpack.server.ServerModpackManifest;
import org.jackhuang.hmcl.modpack.server.ServerModpackProvider;
import org.jackhuang.hmcl.task.FetchTask;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.task.TaskListener;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jackhuang.hmcl.util.gson.JsonUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/// Independent live subscriptions and game process handoff.
@NotNullByDefault
class PackChannelTest extends PackFixture {
    /// Initialize the isolated signing and loopback fixture.
    PackChannelTest() throws Exception {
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
}
