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
import javafx.scene.paint.Color;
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
import xin.yanyuge.launcher.LauncherIcon;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/// Exercises the appearance boundary without touching the user's launcher settings.
@NotNullByDefault
class LauncherStyleTest {
    /// Wraps a loaded wallpaper in the same type exposed by HMCL's theme service.
    static LauncherBackground wallpaper(Image image) {
        return new LauncherBackground(new Background(new BackgroundImage(image,
                BackgroundRepeat.NO_REPEAT, BackgroundRepeat.NO_REPEAT,
                BackgroundPosition.DEFAULT, BackgroundSize.DEFAULT)), 1);
    }

    /// The real fallback resource distinguishes an untouched background from an image loaded locally.
    static LauncherBackground defaultWallpaper() {
        return wallpaper(FXUtils.newBuiltinImage("/assets/img/wallpapers/" + BuiltinBackground.FALLBACK.id() + ".jpg"));
    }

    /// Both default palettes yield to user choices and return when the last override is removed.
    @Test
    void followsThemeAndWallpaperChanges() throws Exception {
        assumeTrue(JavaFXLauncher.isStarted());
        CompletableFuture.runAsync(() -> {
            LauncherSettings settings = new LauncherSettings();
            var dark = new SimpleBooleanProperty();
            var fallback = defaultWallpaper();
            var background = new SimpleObjectProperty<>(fallback);
            var label = new Label("Content");
            var root = new StackPane(label);
            var scene = new Scene(root);
            scene.getStylesheets().addAll("/assets/css/blue.css", "/assets/css/root.css");
            Supplier<Paint> text = () -> {
                root.applyCss();
                return label.getTextFill();
            };
            Paint upstream = text.get();
            LauncherStyle.install(root, settings, dark, background);
            Paint paper = text.get();
            assertNotEquals(upstream, paper);

            settings.getThemeAppearanceOverrides().add(LauncherSettings.THEME_APPEARANCE_BRIGHTNESS_MODE);
            assertEquals(paper, text.get());
            dark.set(true);
            Paint charcoal = text.get();
            assertNotEquals(upstream, charcoal);
            assertNotEquals(paper, charcoal);

            for (boolean night : List.of(true, false)) {
                dark.set(night);
                Paint expected = night ? charcoal : paper;
                assertEquals(expected, text.get());
                settings.selectedThemeProperty().set(new ThemeReference("example.theme", null));
                assertEquals(upstream, text.get());
                settings.selectedThemeProperty().set(null);
                assertEquals(expected, text.get());

                for (String key : List.of(LauncherSettings.THEME_APPEARANCE_COLOR,
                        LauncherSettings.THEME_APPEARANCE_COLOR_STYLE,
                        LauncherSettings.THEME_APPEARANCE_TITLE_BAR_TRANSPARENT)) {
                    settings.getThemeAppearanceOverrides().add(key);
                    assertEquals(upstream, text.get(), key);
                    settings.getThemeAppearanceOverrides().remove(key);
                    assertEquals(expected, text.get(), key);
                }

                // Auto-detected local artwork may load after the first scene pulse.
                background.set(wallpaper(new WritableImage(1, 1)));
                assertEquals(upstream, text.get());
                background.set(fallback);
                assertEquals(expected, text.get());
            }
        }, Platform::runLater).get(15, TimeUnit.SECONDS);
    }

    /// Migrated transparency flags keep both palettes available without changing the saved preferences.
    @Test
    void honorsMigratedOpacityWithoutResettingPreferences() throws Exception {
        assumeTrue(JavaFXLauncher.isStarted());
        CompletableFuture.runAsync(() -> {
            var settings = new LauncherSettings();
            settings.windowTransparentProperty().set(true);
            settings.getThemeAppearanceOverrides().add(LauncherSettings.THEME_APPEARANCE_WINDOW_TRANSPARENT);
            settings.getThemeAppearanceOverrides().add(LauncherSettings.THEME_APPEARANCE_BACKGROUND);
            settings.getThemeAppearanceOverrides().add(LauncherSettings.THEME_APPEARANCE_BACKGROUND_OPACITY);
            String original = settings.toJson();
            var fallback = defaultWallpaper();
            var background = new SimpleObjectProperty<>(fallback);
            var root = new StackPane();
            var dark = new SimpleBooleanProperty();
            LauncherStyle.install(root, settings, dark, background);
            assertTrue(root.getStyleClass().contains("yanyuge-light"));
            dark.set(true);
            assertTrue(root.getStyleClass().contains("yanyuge-dark"));
            background.set(new LauncherBackground(fallback.background(), 0.45));
            assertTrue(root.getStyleClass().contains("yanyuge-themed"));
            assertFalse(root.getStyleClass().contains("yanyuge-dark"));
            dark.set(false);
            assertTrue(root.getStyleClass().contains("yanyuge-themed"));
            dark.set(true);
            background.set(fallback);
            assertTrue(root.getStyleClass().contains("yanyuge-dark"));
            dark.set(false);
            assertTrue(root.getStyleClass().contains("yanyuge-light"));
            assertEquals(original, settings.toJson());
        }, Platform::runLater).get(15, TimeUnit.SECONDS);
    }

    /// Checks the actual CSS cascade and restoration without fixing any brand color in the test.
    @Test
    void restoresUpstreamStyleOnTheMainRoot() throws Exception {
        assumeTrue(JavaFXLauncher.isStarted());
        CompletableFuture.runAsync(() -> {
            var title = new Label("Title");
            title.getStyleClass().add("jfx-decorator-title");
            var icon = LauncherIcon.titleView();
            var originalIcon = icon.getImage();
            var bar = new StackPane(icon, title);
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

            var dark = new SimpleBooleanProperty();
            var fallback = defaultWallpaper();
            var settings = new LauncherSettings();
            LauncherStyle.install(root, settings, dark, new SimpleObjectProperty<>(fallback));
            root.applyCss();
            assertTrue(root.getStyleClass().contains("yanyuge-light"));
            assertNotEquals(originalFrame, frame.getBackground());
            assertNotEquals(originalBar, bar.getBackground());
            assertNotEquals(originalTitle, title.getTextFill());
            assertNotEquals(originalText, body.getTextFill());
            assertEquals(frame.getBackground(), bar.getBackground());
            assertEquals(upstreamSheets, scene.getStylesheets());

            assertSame(originalIcon, icon.getImage());
            @Nullable Background lightFrame = frame.getBackground();
            Paint lightText = body.getTextFill();
            dark.set(true);
            root.applyCss();
            assertFalse(root.getStyleClass().contains("yanyuge-light"));
            assertEquals(frame.getBackground(), bar.getBackground());
            var whiteIcon = icon.getImage();
            assertNotSame(originalIcon, whiteIcon);
            assertEquals(whiteIcon.getWidth(), whiteIcon.getHeight());
            var pixels = whiteIcon.getPixelReader();
            int size = (int) whiteIcon.getWidth();
            assertTrue(pixels.getColor(size / 8, size / 2).getBrightness() > 0.9);
            assertEquals(0, pixels.getColor(size / 4, size / 2).getOpacity());
            assertEquals(Color.web("#E43B21"), pixels.getColor(7 * size / 8, size / 2));
            @Nullable Background darkFrame = frame.getBackground();
            assertNotNull(darkFrame);
            var surface = assertInstanceOf(Color.class, darkFrame.getFills().get(0).getFill());
            var ink = assertInstanceOf(Color.class, body.getTextFill());
            assertTrue(surface.getBrightness() < 0.25 && surface.getRed() > surface.getBlue());
            assertTrue(ink.getBrightness() > 0.85 && ink.getRed() > ink.getBlue());
            assertEquals(ink, title.getTextFill());

            settings.getThemeAppearanceOverrides().add(LauncherSettings.THEME_APPEARANCE_COLOR);
            root.applyCss();
            assertSame(originalIcon, icon.getImage());
            assertEquals(originalFrame, frame.getBackground());
            assertEquals(originalBar, bar.getBackground());
            assertEquals(originalTitle, title.getTextFill());
            assertEquals(originalText, body.getTextFill());
            assertEquals(upstreamSheets, scene.getStylesheets());
            settings.getThemeAppearanceOverrides().clear();
            dark.set(false);
            root.applyCss();
            assertSame(originalIcon, icon.getImage());
            assertEquals(lightFrame, frame.getBackground());
            assertEquals(lightText, body.getTextFill());
        }, Platform::runLater).get(15, TimeUnit.SECONDS);
    }
}
