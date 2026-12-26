// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.ui;

import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.beans.value.ObservableBooleanValue;
import javafx.beans.value.ObservableValue;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.layout.BackgroundImage;
import org.jackhuang.hmcl.setting.LauncherSettings;
import org.jackhuang.hmcl.setting.SettingsManager;
import org.jackhuang.hmcl.theme.BuiltinBackground;
import org.jackhuang.hmcl.theme.LauncherBackground;
import org.jackhuang.hmcl.theme.Themes;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.net.URL;
import java.util.List;

/// Coordinates the main window's light palette without changing the user's HMCL settings.
@NotNullByDefault
public final class LauncherStyle {
    /// Scopes the shared palette and downstream page styles to the active main window.
    private static final String STYLE_CLASS = "yanyuge-light";

    /// Prevents instantiation.
    private LauncherStyle() {
    }

    /// Initializes the live binding only when the running launcher needs it.
    @NotNullByDefault
    private static final class Current {
        /// Shared by the main window and controls that also change their artwork.
        private static final BooleanBinding ACTIVE = activeBinding(
                SettingsManager.settings(), Themes.darkModeProperty(), Themes.backgroundProperty());
    }

    /// Returns whether the current appearance permits the launcher palette.
    public static ObservableBooleanValue activeProperty() {
        return Current.ACTIVE;
    }

    /// Attaches the palette to the main root, leaving HMCL's bound scene stylesheets intact.
    public static void install(Scene scene) {
        install(scene.getRoot(), activeProperty());
    }

    /// Keeps the listener alive for the lifetime of this root, including stage reattachment.
    static void install(Parent root, ObservableBooleanValue active) {
        root.getStylesheets().add("/yanyuge/css/launcher.css");
        root.getProperties().put(LauncherStyle.class, FXUtils.onWeakChangeAndOperate(active, enabled -> {
            if (enabled) {
                root.getStyleClass().add(STYLE_CLASS);
            } else {
                root.getStyleClass().remove(STYLE_CLASS);
            }
        }));
    }

    /// Respects HMCL's effective brightness, explicit appearance overrides and implicit local wallpapers.
    static BooleanBinding activeBinding(LauncherSettings settings, ObservableBooleanValue dark,
                                        ObservableValue<LauncherBackground> background) {
        return Bindings.createBooleanBinding(() -> !dark.get()
                        && LauncherSettings.DEFAULT_THEME_REFERENCE.equals(settings.getSelectedThemeOrDefault())
                        && settings.getThemeAppearanceOverrides().stream()
                                .allMatch(LauncherSettings.THEME_APPEARANCE_BRIGHTNESS_MODE::equals)
                        && isDefaultWallpaper(background.getValue()),
                dark, settings.selectedThemeProperty(), settings.getThemeAppearanceOverrides(), background);
    }

    /// HMCL also checks local wallpaper files in its default mode. Only cover the bundled fallback.
    private static boolean isDefaultWallpaper(LauncherBackground background) {
        @Unmodifiable List<BackgroundImage> images = background.background().getImages();
        if (images.size() != 1)
            return false;
        @Nullable URL fallback = LauncherStyle.class.getResource(
                "/assets/img/wallpapers/" + BuiltinBackground.FALLBACK.id() + ".jpg");
        return fallback != null && fallback.toExternalForm().equals(images.get(0).getImage().getUrl());
    }
}
