// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.game.GameInstanceID;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;

import static org.junit.jupiter.api.Assertions.*;

/// Read-only review, exact confirmation and manual repair.
@NotNullByDefault
class PackManualUpdateTest extends PackFixture {
    /// Initialize the isolated signing and loopback fixture.
    PackManualUpdateTest() throws Exception {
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
}
