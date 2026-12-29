// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import javafx.css.PseudoClass;
import javafx.scene.Scene;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import org.jackhuang.hmcl.setting.LauncherSettings;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;
import xin.yanyuge.launcher.Distribution;
import xin.yanyuge.launcher.modpack.subscription.PackSettings.Subscription;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/// Workspace approval, test subscriptions and editing-mode boundaries.
@NotNullByDefault
class PackAuthoringTest extends PackFixture {
    /// Initialize the isolated signing and loopback fixture.
    PackAuthoringTest() throws Exception {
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
}
