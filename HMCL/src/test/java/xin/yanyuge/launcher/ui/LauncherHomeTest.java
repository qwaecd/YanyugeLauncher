// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.ui;

import com.jfoenix.controls.JFXButton;
import com.jfoenix.controls.JFXPopup;
import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import org.jackhuang.hmcl.JavaFXLauncher;
import org.jackhuang.hmcl.ui.instances.GameListPopupMenu;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/// Exercises the real JavaFX layout with simulated repository state and no user data.
@NotNullByDefault
class LauncherHomeTest {
    /// A scan or a repository with no selected game must not look like an automatic first install.
    @Test
    void emptyRequiresACompletedScan() {
        var loading = LauncherHome.describe(false, 0, null);
        var empty = LauncherHome.describe(true, 0, null);
        var choose = LauncherHome.describe(true, 1, null);
        assertFalse(loading.empty());
        assertTrue(empty.empty());
        assertFalse(choose.empty());
        assertNotEquals(loading.action(), empty.action());
        assertNotEquals(choose.action(), empty.action());
    }

    /// The home popup offers manual installation even with no visible rows. Other callers get only the list.
    @Test
    void manualInstallDismissesTheInstanceMenu() throws Exception {
        assumeTrue(JavaFXLauncher.isStarted());
        CompletableFuture.runAsync(() -> {
            var owner = new JFXButton("Switch");
            var stage = new Stage();
            try {
                var scene = new Scene(new StackPane(owner), 400, 200);
                scene.getStylesheets().addAll("/assets/css/blue.css", "/assets/css/root.css");
                stage.setScene(scene);
                stage.setOpacity(0);
                stage.show();
                var installs = new AtomicInteger();
                var action = LauncherHome.installAction(owner, installs::incrementAndGet);
                var popup = GameListPopupMenu.showAndGetPopup(owner, JFXPopup.PopupVPosition.BOTTOM,
                        JFXPopup.PopupHPosition.RIGHT, 0, -owner.getHeight(), List.of(), action);
                assertSame(popup.getScene(), action.getScene());
                assertTrue(action.getHeight() > 0);
                assertEquals(0, installs.get());
                action.fire();
                assertFalse(popup.isShowing());
                assertEquals(1, installs.get());

                var plain = GameListPopupMenu.showAndGetPopup(owner, JFXPopup.PopupVPosition.BOTTOM,
                        JFXPopup.PopupHPosition.RIGHT, 0, -owner.getHeight(), List.of());
                assertInstanceOf(GameListPopupMenu.class, plain.getPopupContent());
                assertTrue(GameListPopupMenu.hideShowing(owner));
            } finally {
                stage.close();
            }
        }, Platform::runLater).get(15, TimeUnit.SECONDS);
    }

    /// At minimum width the instance name yields space to the launch target. Returning to
    /// HMCL's layout must restore exactly the same controls and their original handlers.
    @Test
    void restoresControlsAfterThemeChanges() throws Exception {
        assumeTrue(JavaFXLauncher.isStarted());
        CompletableFuture.runAsync(() -> {
            // Ignoring SVG group translations used to stack every glyph on top of the mark.
            var mark = assertInstanceOf(ImageView.class, HomeArtwork.wordmark()).getImage();
            assertTrue(mark.getWidth() > 3 * mark.getHeight());
            var clicks = new AtomicInteger();
            var graphic = new Label("Original");
            var launch = new JFXButton();
            launch.setGraphic(graphic);
            launch.setDefaultButton(true);
            launch.setOnAction(event -> clicks.incrementAndGet());
            var menu = new JFXButton();
            menu.getStyleClass().add("menu-button");
            var actions = new HBox(launch, menu);
            actions.getStyleClass().add("launch-pane");
            var announcement = new StackPane();
            announcement.setPrefHeight(180);
            var update = new StackPane();
            update.setMinHeight(55);
            var page = new StackPane(announcement, update, actions);
            var root = new StackPane(page);
            var scene = new Scene(root, 560, 410);
            scene.getStylesheets().addAll("/assets/css/blue.css", "/assets/css/root.css");
            var active = new SimpleBooleanProperty(false);
            LauncherStyle.install(root, active);
            var status = new SimpleObjectProperty<>(LauncherHome.describe(true, 0, null));
            new LauncherHome(actions, launch, menu).bind(page, status, announcement, update, active);

            for (int cycle = 0; cycle < 2; cycle++) {
                announcement.setPrefHeight(cycle == 0 ? 180 : 500);
                status.set(LauncherHome.describe(true, 0, null));
                active.set(true);
                root.applyCss();
                root.layout();
                assertFalse(menu.isVisible());
                assertEquals(status.get().action(), launch.getText());
                assertTrue(menu.getWidth() > 0, "Right-click popup needs a laid out anchor");
                assertTrue(launch.getWidth() > 0);
                double width = launch.getWidth();
                String name = "烟雨阁 Minecraft 1.21.1 · ".repeat(10);
                status.set(LauncherHome.describe(true, 1, name));
                root.applyCss();
                root.layout();
                assertTrue(menu.isVisible());
                assertEquals(width, launch.getWidth());
                assertEquals(name, ((Label) page.lookup(".yyg-detail")).getText());
                assertEquals(status.get().action(), launch.getText());
                assertTrue(launch.localToScene(launch.getBoundsInLocal()).getMaxY() <= scene.getHeight());
                assertTrue(update.localToScene(update.getBoundsInLocal()).getMaxY()
                        <= launch.localToScene(launch.getBoundsInLocal()).getMinY());
                announcement.setPrefHeight(0);
                root.layout();
                assertEquals(0, page.lookup(".scroll-pane").getLayoutBounds().getHeight(), 0.001);
                launch.fire();

                active.set(false);
                root.applyCss();
                root.layout();
                assertEquals(List.of(announcement, update, actions), page.getChildren());
                assertEquals(List.of(launch, menu), actions.getChildren());
                assertSame(graphic, launch.getGraphic());
                assertTrue(launch.isDefaultButton());
                assertFalse(launch.textProperty().isBound());
                assertFalse(menu.visibleProperty().isBound());
                launch.fire();
            }
            assertEquals(4, clicks.get());
        }, Platform::runLater).get(15, TimeUnit.SECONDS);
    }
}
