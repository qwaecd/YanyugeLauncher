// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.game.GameInstanceID;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/// Launch checks, fallback and process admission.
@NotNullByDefault
class PackStartupTest extends PackFixture {
    /// Initialize the isolated signing and loopback fixture.
    PackStartupTest() throws Exception {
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
