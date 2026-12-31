// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher;

import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import xin.yanyuge.launcher.ui.HomeArtwork;

import java.util.List;
import java.util.Objects;

/// Keeps JavaFX image classes out of the bootstrap and signing paths.
@NotNullByDefault
public final class LauncherIcon {
    /// Exact PNGs embedded in the EXE icon group, shared by all JavaFX stages.
    private static final @Unmodifiable List<Image> ICONS = Resources.SIZES
            .stream().map(LauncherIcon::read).toList();

    /// No instances are needed.
    private LauncherIcon() {
    }

    /// Loads a generated icon once and rejects missing or damaged resources.
    private static Image read(int size) {
        String path = Resources.path(size);
        Image image = new Image(Objects.requireNonNull(LauncherIcon.class.getResource(path), path).toExternalForm());
        if (image.isError() || image.getWidth() != size || image.getHeight() != size) {
            throw new IllegalStateException("Invalid launcher icon " + path, image.getException());
        }
        return image;
    }

    /// Returns the available window sizes for native taskbar and switcher icons.
    public static @Unmodifiable List<Image> windowIcons() {
        return ICONS;
    }

    /// Creates a separate view for the custom title bar at its original logical size.
    public static ImageView titleView() {
        ImageView view = HomeArtwork.titleMark(icon(48));
        view.setFitWidth(24);
        view.setFitHeight(24);
        view.setPreserveRatio(true);
        return view;
    }

    /// Returns the 128-pixel mark for the About page.
    public static Image load() {
        return icon(128);
    }

    /// Selects a generated image by its physical width.
    private static Image icon(int size) {
        return ICONS.stream().filter(image -> image.getWidth() == size).findFirst().orElseThrow();
    }

    /// Resource selection shared with the game window helper, which runs without JavaFX.
    @NotNullByDefault
    public static final class Resources {
        /// Generated PNG widths in ascending order.
        private static final @Unmodifiable List<Integer> SIZES = List.of(16, 20, 24, 32, 40, 48, 64, 96, 128, 256);

        /// No instances are needed.
        private Resources() {
        }

        /// Prefer an exact match, otherwise scale down the next larger image where possible.
        public static String path(int width) {
            int size = SIZES.stream().filter(value -> value >= width).findFirst().orElse(SIZES.get(SIZES.size() - 1));
            return "/yanyuge/icons/" + size + ".png";
        }
    }
}
