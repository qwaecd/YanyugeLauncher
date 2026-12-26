// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher;

import javafx.application.Platform;
import javafx.scene.image.WritableImage;
import javafx.stage.Stage;
import org.jackhuang.hmcl.JavaFXLauncher;
import org.jackhuang.hmcl.Metadata;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.upgrade.IntegrityChecker;
import org.jackhuang.hmcl.upgrade.UpdateHandler;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/// Exercises the packaged identity and the disabled update path without starting a game.
@NotNullByDefault
class DistributionTest {
    /// Downstream builds cannot claim upstream trust or contact its update endpoint.
    @Test
    void identity() {
        assertEquals("YanyugeLauncher", Metadata.NAME);
        assertEquals("Yanyuge Launcher", Metadata.FULL_NAME);
        assertFalse(Metadata.OFFICIAL_BUILD);
        assertFalse(IntegrityChecker.isOfficial());
        assertFalse(IntegrityChecker.DISABLE_SELF_INTEGRITY_CHECK);
        assertEquals("https://content.yanyuge.qwaecd.cn/launcher/stable.json", Metadata.HMCL_UPDATE_URL);
        assertEquals("https://content.yanyuge.qwaecd.cn/packs/main/",
                URI.create(Distribution.PACK_ROOT).resolve("main/").toString());
        assertFalse(UpdateHandler.processArguments(new String[0]));
        assertTrue(UpdateHandler.processArguments(new String[]{"--apply-to", "unused"}));
        if (!Distribution.RELEASE) {
            assertFalse(Distribution.trusted());
            assertTrue(Metadata.VERSION.matches("[0-9.]+-(dev|ci)\\.([a-f0-9]{8}|unknown)"));
        }
    }

    /// Checks that the stage replaces its icons and shares them with the title bar and About page.
    @Test
    void launcherIcons() throws Exception {
        assumeTrue(JavaFXLauncher.isStarted());
        CompletableFuture.runAsync(() -> {
            Stage stage = new Stage();
            stage.getIcons().add(new WritableImage(1, 1));
            FXUtils.setIcon(stage);
            assertEquals(LauncherIcon.windowIcons(), stage.getIcons());

            var title = LauncherIcon.titleView();
            assertTrue(stage.getIcons().contains(title.getImage()));
            assertEquals(24, title.getFitWidth());
            assertEquals(24, title.getFitHeight());

            var about = LauncherIcon.load();
            assertTrue(stage.getIcons().contains(about));
            assertEquals(128, about.getWidth());
            assertEquals(128, about.getHeight());
        }, Platform::runLater).get(15, TimeUnit.SECONDS);
    }
}
