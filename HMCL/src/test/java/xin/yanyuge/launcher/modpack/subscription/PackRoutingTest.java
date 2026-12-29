// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import javafx.scene.Scene;
import javafx.scene.control.ButtonBase;
import org.jackhuang.hmcl.download.DefaultCacheRepository;
import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.download.DownloadProvider;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.setting.GameSettings;
import org.jackhuang.hmcl.setting.GameSettingsPresetID;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import xin.yanyuge.launcher.Distribution;
import xin.yanyuge.launcher.modpack.download.DownloadFailure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/// Launcher decisions and settings that require neither signing keys nor a listening socket.
@NotNullByDefault
class PackRoutingTest {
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

    /// The development footer offers both actions even on an empty repository, without opening a window.
    @Test
    @EnabledIf("org.jackhuang.hmcl.JavaFXLauncher#isStarted")
    void installMenu() throws Exception {
        PackFixture.fx(() -> {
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

    /// Fire the real HMCL buttons in an isolated scene. Acknowledging or cancelling never starts work.
    @Test
    @EnabledIf("org.jackhuang.hmcl.JavaFXLauncher#isStarted")
    void manualDialogs() throws Exception {
        PackFixture.fx(() -> {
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

    /// Failure labels depend only on the category, without a provider message or download URL.
    @Test
    void downloadCategories() {
        assertTrue(PackMessages.downloadReason(DownloadFailure.Kind.CHECKSUM).contains("SHA-256"));
        assertEquals(Distribution.text("下载平台不可用 ", "Download platform unavailable "),
                PackMessages.downloadReason(DownloadFailure.Kind.PLATFORM));
        assertNotEquals(PackMessages.downloadReason(DownloadFailure.Kind.UNAVAILABLE),
                PackMessages.downloadReason(DownloadFailure.Kind.PLATFORM));
    }

    /// Exercise the same direct callback gate as LauncherHelper without opening a JavaFX window.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void interruptedPublisherBlocksStartup(boolean enabled, @TempDir Path root) throws Exception {
        assumeTrue(Distribution.DEVELOPMENT);
        Path folder = Files.createDirectories(root.resolve("versions/Test"));
        Files.writeString(folder.resolve("Test.json"), """
                {"mainClass":"fixture.Main","root":true,"patches":[{"id":"game","version":"1.20.1"}]}""");
        var repo = new PackWorkspace(root.resolve("versions"));
        repo.refresh();
        var instance = repo.getInstance(new GameInstanceID("Test"));
        var manager = new DefaultDependencyManager(repo, new DownloadProvider(), new DefaultCacheRepository(root.resolve("cache")));
        assertTrue(Files.notExists(instance.getModpackConfigurationFile()));
        var launches = new AtomicInteger();
        PackStartup.route(instance, false, ignored -> launches.incrementAndGet(), () -> fail());
        assertEquals(1, launches.get());
        launches.set(0);
        var home = Files.createDirectories(folder.resolve(".hmcl/state/yanyuge-pack"));
        Path pending = Files.createFile(home.resolve("publisher.pending"));
        var checks = new AtomicInteger();
        PackStartup.route(instance, false, ignored -> launches.incrementAndGet(), () -> {
            checks.incrementAndGet();
            var check = new PackCheck(instance, manager, () -> fail(), new PackGame());
            assertTrue(check.managed());
            assertEquals(PackCheck.Result.REPAIR, assertDoesNotThrow(() -> check.run(enabled).run()));
        });
        assertEquals(0, launches.get());
        assertEquals(1, checks.get());
        var interruption = assertThrows(PackFailure.class, () -> PackUpdate.gameLease(instance));
        assertEquals(PackFailure.Kind.SYNC, interruption.kind);
        assertTrue(Files.exists(pending));
        Files.delete(pending);
        for (String name : List.of("active", "scratch")) {
            var path = Files.createDirectory(home.resolve(name));
            PackStartup.route(instance, false, ignored -> fail(), checks::incrementAndGet);
            assertTrue(PackMarkers.inspect(instance).update());
            Files.delete(path);
        }
        assertEquals(3, checks.get());
    }
}
