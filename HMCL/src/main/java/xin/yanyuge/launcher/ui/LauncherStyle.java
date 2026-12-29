// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.ui;

import javafx.beans.value.ObservableBooleanValue;
import javafx.beans.value.ObservableValue;
import javafx.css.PseudoClass;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BackgroundImage;
import org.jackhuang.hmcl.setting.BackgroundType;
import org.jackhuang.hmcl.setting.LauncherSettings;
import org.jackhuang.hmcl.setting.SettingsManager;
import org.jackhuang.hmcl.theme.BuiltinBackground;
import org.jackhuang.hmcl.theme.LauncherBackground;
import org.jackhuang.hmcl.theme.Themes;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.util.javafx.BindingMapping;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.net.URL;
import java.util.List;

/// Chooses a main window palette and background without changing the home layout or HMCL settings.
@NotNullByDefault
public final class LauncherStyle {
    /// Applies the paper palette to the default light main window.
    private static final String LIGHT = "yanyuge-light";

    /// Applies the charcoal palette to the default dark main window.
    private static final String DARK = "yanyuge-dark";

    /// Resolves the home colors from HMCL when the user supplies the palette.
    private static final String THEMED = "yanyuge-themed";

    /// Show the existing HMCL background layer in place of the bundled lake.
    private static final PseudoClass WALLPAPER = PseudoClass.getPseudoClass("yyg-wallpaper");

    /// Prevents instantiation.
    private LauncherStyle() {
    }

    /// Attaches the palette to the main root, leaving HMCL's bound scene stylesheets intact.
    public static void install(Scene scene) {
        install(scene.getRoot(), SettingsManager.settings(), Themes.darkModeProperty(), Themes.backgroundProperty());
    }

    /// Observe the effective background as well as preferences because local images may load later.
    static void install(Parent root, LauncherSettings settings, ObservableBooleanValue dark,
                        ObservableValue<LauncherBackground> background) {
        root.getStylesheets().add("/yanyuge/css/launcher.css");
        var overrides = settings.getThemeAppearanceOverrides();
        root.getProperties().put(LauncherStyle.class, FXUtils.observeWeak(() -> {
            // Both legacy migration and choosing "Default" can leave a background override.
            boolean customSource = overrides.contains(LauncherSettings.THEME_APPEARANCE_BACKGROUND)
                    && settings.backgroundTypeProperty().get() != BackgroundType.DEFAULT;
            boolean wallpaper = customSource || !isDefaultWallpaper(background.getValue());
            boolean useBrand = !wallpaper
                    && LauncherSettings.DEFAULT_THEME_REFERENCE.equals(settings.getSelectedThemeOrDefault())
                    && overrides.stream().allMatch(LauncherStyle::allowsBrandPalette);

            String palette = useBrand ? (dark.get() ? DARK : LIGHT) : THEMED;
            var classes = root.getStyleClass();
            if (!classes.contains(palette)) {
                classes.removeAll(LIGHT, DARK, THEMED);
                classes.add(palette);
            }
            root.pseudoClassStateChanged(WALLPAPER, wallpaper);
        }, dark, settings.selectedThemeProperty(), overrides, settings.backgroundTypeProperty(), background));
    }

    /// Use the warm white artwork only on the charcoal canvas. A detached view keeps its original image.
    static ImageView brandView(Image original, @Nullable Image white) {
        var view = new ImageView(original);
        if (white == null) {
            view.getStyleClass().add("yyg-fallback-mark");
            return view;
        }
        view.imageProperty().bind(BindingMapping.of(view.sceneProperty()).flatMap(
                (@Nullable Scene scene) -> scene == null ? null : BindingMapping.of(scene.getRoot().getStyleClass(),
                        classes -> classes.contains(DARK) ? white : original),
                () -> original));
        return view;
    }

    /// Background and opacity are checked against the rendered wallpaper. The window transparency
    /// flag added by legacy HMCL migration does not change the appearance of an opaque background.
    private static boolean allowsBrandPalette(String key) {
        return switch (key) {
            case LauncherSettings.THEME_APPEARANCE_BRIGHTNESS_MODE,
                 LauncherSettings.THEME_APPEARANCE_WINDOW_TRANSPARENT,
                 LauncherSettings.THEME_APPEARANCE_BACKGROUND,
                 LauncherSettings.THEME_APPEARANCE_BACKGROUND_OPACITY -> true;
            default -> false;
        };
    }

    /// HMCL also checks local wallpaper files in its default mode. Only cover the opaque bundled fallback.
    private static boolean isDefaultWallpaper(LauncherBackground background) {
        @Unmodifiable List<BackgroundImage> images = background.background().getImages();
        if (background.opacity() < 1 || images.size() != 1)
            return false;
        @Nullable URL fallback = LauncherStyle.class.getResource(
                "/assets/img/wallpapers/" + BuiltinBackground.FALLBACK.id() + ".jpg");
        return fallback != null && fallback.toExternalForm().equals(images.get(0).getImage().getUrl());
    }
}
