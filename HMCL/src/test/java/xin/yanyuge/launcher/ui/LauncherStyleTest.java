// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.ui;

import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.*;
import javafx.scene.paint.Paint;
import org.jackhuang.hmcl.JavaFXLauncher;
import org.jackhuang.hmcl.setting.LauncherSettings;
import org.jackhuang.hmcl.theme.BuiltinBackground;
import org.jackhuang.hmcl.theme.LauncherBackground;
import org.jackhuang.hmcl.theme.ThemeReference;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/// Exercises the appearance boundary without touching the user's launcher settings.
@NotNullByDefault
class LauncherStyleTest {
    /// Wraps a loaded wallpaper in the same type exposed by HMCL's theme service.
    private static LauncherBackground wallpaper(Image image) {
        return new LauncherBackground(new Background(new BackgroundImage(image,
                BackgroundRepeat.NO_REPEAT, BackgroundRepeat.NO_REPEAT,
                BackgroundPosition.DEFAULT, BackgroundSize.DEFAULT)), 1);
    }

    /// Only default light mode with the bundled fallback may use the palette.
    @Test
    void followsThemeAndWallpaperChanges() throws Exception {
        assumeTrue(JavaFXLauncher.isStarted());
        CompletableFuture.runAsync(() -> {
            LauncherSettings settings = new LauncherSettings();
            var dark = new SimpleBooleanProperty();
            var fallback = wallpaper(FXUtils.newBuiltinImage(
                    "/assets/img/wallpapers/" + BuiltinBackground.FALLBACK.id() + ".jpg"));
            var background = new SimpleObjectProperty<>(fallback);
            var active = LauncherStyle.activeBinding(settings, dark, background);
            assertTrue(active.get());

            settings.getThemeAppearanceOverrides().add(LauncherSettings.THEME_APPEARANCE_BRIGHTNESS_MODE);
            assertTrue(active.get());
            dark.set(true);
            assertFalse(active.get());
            dark.set(false);
            assertTrue(active.get());

            settings.selectedThemeProperty().set(new ThemeReference("example.theme", null));
            assertFalse(active.get());
            settings.selectedThemeProperty().set(null);
            assertTrue(active.get());

            for (String key : List.of(LauncherSettings.THEME_APPEARANCE_COLOR,
                    LauncherSettings.THEME_APPEARANCE_COLOR_STYLE, LauncherSettings.THEME_APPEARANCE_BACKGROUND,
                    LauncherSettings.THEME_APPEARANCE_BACKGROUND_OPACITY,
                    LauncherSettings.THEME_APPEARANCE_TITLE_BAR_TRANSPARENT,
                    LauncherSettings.THEME_APPEARANCE_WINDOW_TRANSPARENT)) {
                settings.getThemeAppearanceOverrides().add(key);
                assertFalse(active.get(), key);
                settings.getThemeAppearanceOverrides().remove(key);
                assertTrue(active.get(), key);
            }

            // An automatically discovered local wallpaper has no explicit appearance override.
            background.set(wallpaper(new WritableImage(1, 1)));
            assertFalse(active.get());
            background.set(fallback);
            assertTrue(active.get());
        }, Platform::runLater).get(15, TimeUnit.SECONDS);
    }

    /// Checks the actual CSS cascade and restoration without fixing any brand color in the test.
    @Test
    void restoresUpstreamStyleOnTheMainRoot() throws Exception {
        assumeTrue(JavaFXLauncher.isStarted());
        CompletableFuture.runAsync(() -> {
            var title = new Label("Title");
            title.getStyleClass().add("jfx-decorator-title");
            var bar = new StackPane(title);
            bar.getStyleClass().addAll("jfx-tool-bar", "background");
            var body = new Label("Content");
            var frame = new StackPane(bar, body);
            frame.getStyleClass().add("jfx-decorator");
            var root = new StackPane(frame);
            var scene = new Scene(root);
            scene.getStylesheets().addAll("/assets/css/blue.css", "/assets/css/root.css");
            @Unmodifiable List<String> upstreamSheets = List.copyOf(scene.getStylesheets());
            root.applyCss();
            @Nullable Background originalFrame = frame.getBackground();
            @Nullable Background originalBar = bar.getBackground();
            Paint originalTitle = title.getTextFill();
            Paint originalText = body.getTextFill();

            var active = new SimpleBooleanProperty(true);
            LauncherStyle.install(root, active);
            root.applyCss();
            assertTrue(root.getStyleClass().contains("yanyuge-light"));
            assertNotEquals(originalFrame, frame.getBackground());
            assertNotEquals(originalBar, bar.getBackground());
            assertNotEquals(originalTitle, title.getTextFill());
            assertNotEquals(originalText, body.getTextFill());
            assertEquals(frame.getBackground(), bar.getBackground());
            assertEquals(upstreamSheets, scene.getStylesheets());

            active.set(false);
            root.applyCss();
            assertFalse(root.getStyleClass().contains("yanyuge-light"));
            assertEquals(originalFrame, frame.getBackground());
            assertEquals(originalBar, bar.getBackground());
            assertEquals(originalTitle, title.getTextFill());
            assertEquals(originalText, body.getTextFill());
            assertEquals(upstreamSheets, scene.getStylesheets());
        }, Platform::runLater).get(15, TimeUnit.SECONDS);
    }
}
