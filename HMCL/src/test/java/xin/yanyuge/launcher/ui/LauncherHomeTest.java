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
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Background;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import org.jackhuang.hmcl.JavaFXLauncher;
import org.jackhuang.hmcl.setting.BackgroundType;
import org.jackhuang.hmcl.setting.LauncherSettings;
import org.jackhuang.hmcl.theme.LauncherBackground;
import org.jackhuang.hmcl.ui.construct.AdvancedListItem;
import org.jackhuang.hmcl.ui.instances.GameListPopupMenu;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import xin.yanyuge.launcher.modpack.subscription.HomeInstances;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/// Exercises the real JavaFX layout with simulated repository state and no user data.
@NotNullByDefault
class LauncherHomeTest {
    /// No selection can mean a pending scan, a choice of visible rows or an install.
    @Test
    void emptyRequiresACompletedScan() {
        var loading = LauncherHome.describe(new HomeInstances(false, 0, 0), null);
        var empty = LauncherHome.describe(new HomeInstances(true, 0, 0), null);
        var choose = LauncherHome.describe(new HomeInstances(true, 1, 1), null);
        var hidden = new HomeInstances(true, 1, 0);
        var unselected = LauncherHome.describe(hidden, null);
        assertEquals(empty.action(), unselected.action());
        assertNotEquals(empty.caption(), unselected.caption());
        assertTrue(unselected.offersInstall());
        assertFalse(LauncherHome.describe(hidden, "Selected").offersInstall());
        assertFalse(loading.offersInstall());
        assertTrue(empty.offersInstall());
        assertFalse(choose.offersInstall());
        assertNotEquals(loading.action(), empty.action());
        assertNotEquals(choose.action(), empty.action());
    }

    /// The sidebar can stay unselected while a scan finishes or the user switches directories.
    @Test
    void unselectedShortcutFollowsTheRepository() throws Exception {
        assumeTrue(JavaFXLauncher.isStarted());
        CompletableFuture.runAsync(() -> {
            var item = new AdvancedListItem();
            var state = new SimpleObjectProperty<>(new HomeInstances(false, 0, 0));
            LauncherHome.bindUnselected(item, state);
            assertEquals(LauncherHome.describe(state.get(), null).detail(), item.getSubtitle());
            state.set(new HomeInstances(true, 0, 0));
            String install = LauncherHome.describe(state.get(), null).action();
            String empty = item.getTitle();
            assertEquals(install, item.getSubtitle());
            state.set(new HomeInstances(true, 2, 1));
            assertNotEquals(install, item.getSubtitle());
            state.set(new HomeInstances(true, 1, 0));
            assertNotEquals(empty, item.getTitle());
            assertEquals(install, item.getSubtitle());
        }, Platform::runLater).get(15, TimeUnit.SECONDS);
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

    /// A locally discovered wallpaper must show through the home, with legible controls in the same place.
    @Test
    void showsPlayerBackgroundBehindTheSameControls() throws Exception {
        assumeTrue(JavaFXLauncher.isStarted());
        CompletableFuture.runAsync(() -> {
            var launch = new JFXButton();
            var menu = new JFXButton();
            var actions = new HBox(launch, menu);
            var update = new StackPane();
            var page = new StackPane(actions, update);
            var root = new StackPane(page);
            var scene = new Scene(root, 560, 410);
            scene.getStylesheets().addAll("/assets/css/blue.css", "/assets/css/root.css");
            // An opaque test color stands in for the wallpaper rendered behind MainPage by HMCL.
            root.setStyle("-fx-background-color: magenta;");
            var local = LauncherStyleTest.wallpaper(new WritableImage(1, 1));
            var background = new SimpleObjectProperty<>(local);
            var dark = new SimpleBooleanProperty(true);
            var settings = new LauncherSettings();
            LauncherStyle.install(root, settings, dark, background);
            var status = new SimpleObjectProperty<>(LauncherHome.describe(new HomeInstances(true, 1, 1), "Minecraft"));
            new LauncherHome(actions, launch, menu).bind(page, status, null, update);
            root.applyCss();
            root.layout();
            var bounds = launch.localToScene(launch.getBoundsInLocal());
            assertEquals(Color.MAGENTA, scene.snapshot(null).getPixelReader().getColor(280, 205));
            assertNotNull(actions.getBackground());
            assertTrue(bounds.getWidth() > 0);
            assertTrue(menu.isVisible());

            var fallback = LauncherStyleTest.defaultWallpaper();
            background.set(fallback);
            assertNotEquals(Color.MAGENTA, scene.snapshot(null).getPixelReader().getColor(280, 205));
            assertEquals(bounds, launch.localToScene(launch.getBoundsInLocal()));

            // Choosing "Default" in the background picker keeps the override flag set.
            settings.backgroundTypeProperty().set(BackgroundType.BUILTIN);
            settings.getThemeAppearanceOverrides().add(LauncherSettings.THEME_APPEARANCE_BACKGROUND);
            assertEquals(Color.MAGENTA, scene.snapshot(null).getPixelReader().getColor(280, 205));
            settings.backgroundTypeProperty().set(BackgroundType.DEFAULT);
            assertNotEquals(Color.MAGENTA, scene.snapshot(null).getPixelReader().getColor(280, 205));

            background.set(new LauncherBackground(fallback.background(), 0.6));
            assertEquals(Color.MAGENTA, scene.snapshot(null).getPixelReader().getColor(280, 205));
            assertEquals(bounds, launch.localToScene(launch.getBoundsInLocal()));
            dark.set(false);
            settings.getThemeAppearanceOverrides().add(LauncherSettings.THEME_APPEARANCE_COLOR);
            assertEquals(Color.MAGENTA, scene.snapshot(null).getPixelReader().getColor(280, 205));
            assertEquals(bounds, launch.localToScene(launch.getBoundsInLocal()));
            assertEquals("Minecraft", ((Label) page.lookup(".yyg-detail")).getText());
        }, Platform::runLater).get(15, TimeUnit.SECONDS);
    }

    /// At minimum width the instance name yields space to the same launch target across palettes.
    @Test
    void keepsLaunchControlsAcrossThemeChanges() throws Exception {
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
            var dark = new SimpleBooleanProperty();
            LauncherStyle.install(root, new LauncherSettings(), dark,
                    new SimpleObjectProperty<>(LauncherStyleTest.defaultWallpaper()));
            var status = new SimpleObjectProperty<>(LauncherHome.describe(new HomeInstances(true, 0, 0), null));
            new LauncherHome(actions, launch, menu).bind(page, status, announcement, update);
            var primary = assertInstanceOf(BrandButton.class, launch.getParent());
            var wordmark = (StackPane) page.lookup(".yyg-wordmark");
            var artwork = assertInstanceOf(ImageView.class, wordmark.getChildren().get(0));

            for (int cycle = 0; cycle < 2; cycle++) {
                announcement.setPrefHeight(cycle == 0 ? 180 : 500);
                status.set(LauncherHome.describe(new HomeInstances(true, 0, 0), null));
                dark.set(false);
                root.applyCss();
                root.layout();
                assertSame(mark, artwork.getImage());
                assertFalse(menu.isVisible());
                assertEquals(status.get().action(), launch.getText());
                assertTrue(menu.getWidth() > 0, "Right-click popup needs a laid out anchor");
                assertTrue(launch.getWidth() > 0);
                double width = launch.getWidth();
                String name = "烟雨阁 Minecraft 1.21.1 · ".repeat(10);
                status.set(LauncherHome.describe(new HomeInstances(true, 1, 1), name));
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

                dark.set(true);
                root.applyCss();
                root.layout();
                assertSame(primary, page.lookup(".yyg-brand-button"));
                assertSame(primary, launch.getParent());
                @Nullable Background face = primary.getBackground();
                assertNotNull(face);
                assertFalse(face.getFills().isEmpty());
                var ivory = assertInstanceOf(Color.class, face.getFills().get(0).getFill());
                var charcoal = assertInstanceOf(Color.class, launch.getTextFill());
                assertTrue(ivory.getBrightness() > 0.85 && charcoal.getBrightness() < 0.25);
                @Nullable Background plate = wordmark.getBackground();
                assertTrue(plate == null || plate.isEmpty());
                var white = artwork.getImage();
                assertNotSame(mark, white);
                assertEquals(mark.getWidth(), white.getWidth());
                assertEquals(mark.getHeight(), white.getHeight());
                int height = (int) white.getHeight();
                assertTrue(white.getPixelReader().getColor(height / 8, height / 2).getBrightness() > 0.9);
                assertEquals(name, ((Label) page.lookup(".yyg-detail")).getText());
                assertEquals(status.get().action(), launch.getText());
                assertTrue(menu.isVisible());
                assertEquals(width, launch.getWidth());
                assertSame(graphic, launch.getGraphic());
                assertTrue(launch.isDefaultButton());
                launch.fire();
            }
            assertEquals(4, clicks.get());
        }, Platform::runLater).get(15, TimeUnit.SECONDS);
    }
}
