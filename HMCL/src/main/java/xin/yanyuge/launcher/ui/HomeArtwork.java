// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.ui;

import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Region;
import javafx.scene.paint.ImagePattern;
import javafx.scene.shape.Polygon;
import org.jackhuang.hmcl.image.ImageLoaders;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.Distribution;

import java.io.InputStream;
import java.util.Objects;

import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Bundled artwork, decoded once on first use of the home page.
@NotNullByDefault
public final class HomeArtwork {
    /// Horizontal G2 artwork at three times its logical size.
    private static final @Nullable Image WORDMARK = load("yanyuge-horizontal.svg", 471, 108);
    /// Official transparent G2 artwork for the charcoal home and title bar.
    private static final @Nullable Image WHITE_WORDMARK = load("yanyuge-horizontal-white.svg", 471, 108);
    /// Square title mark at three times the 24-pixel title slot.
    private static final @Nullable Image WHITE_MARK = load("yanyuge-mark-white.svg", 72, 72);
    /// Empty-state illustration with integral pixels at normal display density.
    private static final @Nullable Image FOX = load("curious-fox.svg", 116, 88);
    /// The full original scene allows a centered crop for any window size.
    private static final @Nullable Image LANDSCAPE = load("lake.webp", 0, 0);

    /// Only the views are specific to a home page.
    private HomeArtwork() {
    }

    /// Keep the launch actions available even if an optional decoder fails.
    private static @Nullable Image load(String file, int width, int height) {
        try (InputStream input = Objects.requireNonNull(HomeArtwork.class.getResourceAsStream("/yanyuge/" + file))) {
            return ImageLoaders.DEFAULT.load(input, file, width, height, true, true);
        } catch (Exception e) {
            LOG.warning("Failed to load launcher artwork " + file, e);
            return null;
        }
    }

    /// Changes only the in-window mark, keeping the native icon on light and custom themes.
    public static ImageView titleMark(Image original) {
        return LauncherStyle.brandView(original, WHITE_MARK);
    }

    /// Use the localized name as the accessible label and visual fallback.
    static Node wordmark() {
        if (WORDMARK == null)
            return new Label(Distribution.name());
        var view = LauncherStyle.brandView(WORDMARK, WHITE_WORDMARK);
        view.setPreserveRatio(true);
        view.setFitHeight(36);
        view.setAccessibleText(Distribution.name());
        return view;
    }

    /// Display only alongside a confirmed empty repository.
    static ImageView fox() {
        var view = new ImageView(FOX);
        view.setPreserveRatio(true);
        view.setFitHeight(44);
        view.setSmooth(false);
        return view;
    }

    /// A shallow view still shows the horizon while a development announcement is open.
    @NotNullByDefault
    static final class Landscape extends Region {
        /// The stepped edge belongs to the scene, never to the update bubble above it.
        private final Polygon picture = new Polygon();

        /// The picture takes only the space left by the controls.
        Landscape() {
            getStyleClass().add("yyg-landscape");
            setMouseTransparent(true);
            picture.setManaged(false);
            getChildren().add(picture);
        }

        /// Center the source image without stretching or tiling it.
        @Override
        protected void layoutChildren() {
            double w = getWidth();
            double h = getHeight();
            if (LANDSCAPE == null || w <= 0 || h < 48) {
                picture.setVisible(false);
                return;
            }
            double scale = Math.max(w / LANDSCAPE.getWidth(), h / LANDSCAPE.getHeight());
            double width = scale * LANDSCAPE.getWidth();
            double height = scale * LANDSCAPE.getHeight();
            picture.setFill(new ImagePattern(LANDSCAPE, (w - width) / 2, (h - height) / 2, width, height, false));
            double cut = Math.min(10, Math.floor(Math.min(w, h) / 4));
            picture.getPoints().setAll(cut, 0d, w, 0d, w, h - cut, w - cut, h - cut, w - cut, h,
                    0d, h, 0d, cut, cut, cut);
            picture.setVisible(true);
        }
    }
}
