// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.ui;

import com.jfoenix.controls.JFXButton;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.value.ChangeListener;
import javafx.css.PseudoClass;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.animation.AnimationUtils;
import org.jetbrains.annotations.NotNullByDefault;

import java.util.Objects;

/// Adds the C-style stepped edge to the existing launch button. The parent reserves
/// ten pixels outside its layout bounds for the moving artwork and keyboard focus.
@NotNullByDefault
public final class BrandButton extends StackPane {
    /// Mirrors the child's disabled state without disabling the wrapper's parent.
    private static final PseudoClass INACTIVE = PseudoClass.getPseudoClass("inactive");

    /// Keeps the original keyboard shortcuts, accessibility and action handlers.
    private final JFXButton button;
    /// The keyboard focus policy used by the upstream button skin.
    private final ReadOnlyBooleanProperty keyboardFocus;
    /// Updates the decorations when the existing control's interaction state changes.
    private final ChangeListener<Boolean> listener = (observable, oldValue, newValue) -> updateState();

    /// Unclipped focus indicator around the complete rectangular hit target.
    private final Rectangle ring = decoration("focus-ring");
    /// Horizontal strip below the button.
    private final Rectangle bottom = decoration("accent");
    /// Red square occupying the lower notch at rest.
    private final Rectangle corner = decoration("accent");
    /// Vertical strip beside the button.
    private final Rectangle right = decoration("accent");
    /// Small black square beyond the lower corner.
    private final Rectangle pixel = decoration("pixel");

    /// Current displacement in logical pixels, from zero to four.
    private int step;
    /// Destination of the current motion, either zero or four.
    private int target;
    /// Moves one pixel per tick in either direction, including mid-motion reversals.
    private final Timeline motion = new Timeline(new KeyFrame(Duration.millis(60), event -> {
        step += Integer.signum(target - step);
        requestLayout();
    }));

    /// Decorates a detached button for as long as the branded home is active.
    public BrandButton(JFXButton button) {
        this.button = button;
        keyboardFocus = Objects.requireNonNullElseGet(FXUtils.focusVisibleProperty(button), button::focusedProperty);
        getStyleClass().add("yyg-brand-button");
        getStylesheets().add("/yanyuge/css/brand-button.css");
        setPrefSize(180, 56);
        setMinSize(44, 44);
        getChildren().addAll(ring, bottom, corner, right, pixel, button);
        keyboardFocus.addListener(listener);
        button.hoverProperty().addListener(listener);
        button.armedProperty().addListener(listener);
        button.pressedProperty().addListener(listener);
        button.disabledProperty().addListener(listener);
        updateState();
    }

    /// Stops the animation and detaches the same button for the upstream layout.
    public JFXButton release() {
        motion.stop();
        keyboardFocus.removeListener(listener);
        button.hoverProperty().removeListener(listener);
        button.armedProperty().removeListener(listener);
        button.pressedProperty().removeListener(listener);
        button.disabledProperty().removeListener(listener);
        getChildren().remove(button);
        return button;
    }

    /// Decorations neither reserve space nor receive pointer events.
    private static Rectangle decoration(String style) {
        var shape = new Rectangle();
        shape.setManaged(false);
        shape.setMouseTransparent(true);
        shape.setSmooth(false);
        shape.getStyleClass().add(style);
        return shape;
    }

    /// Only the edge moves. Changing focus or pressing during hover cannot restart the animation.
    private void updateState() {
        boolean disabled = button.isDisabled();
        pseudoClassStateChanged(INACTIVE, disabled);
        ring.setVisible(!disabled && keyboardFocus.get());
        int next = !disabled && (ring.isVisible() || button.isHover() || button.isArmed() || button.isPressed()) ? 4 : 0;
        if (!disabled && next == target)
            return;
        motion.stop();
        target = next;
        if (disabled || !AnimationUtils.isAnimationEnabled()) {
            step = target;
            requestLayout();
        } else if (step != target) {
            motion.setCycleCount(Math.abs(target - step));
            motion.playFromStart();
        }
    }

    /// Positions the four independent pixels around the fixed button and label.
    @Override
    protected void layoutChildren() {
        super.layoutChildren();
        double width = getWidth();
        double height = getHeight();
        position(ring, -3, -3, width + 6, height + 6);
        position(bottom, 5 - step, height, width - 10, 4);
        position(corner, width - 5, height - 5 + step, 5, 5);
        position(right, width, 5 + step, 4, height - 10);
        position(pixel, width + 2 + step, height + 2 + step, 4, 4);
    }

    /// Snap to physical pixels at fractional scale while keeping each strip's length constant.
    private void position(Rectangle shape, double x, double y, double width, double height) {
        shape.setX(snapPositionX(x));
        shape.setY(snapPositionY(y));
        shape.setWidth(snapSizeX(Math.max(0, width)));
        shape.setHeight(snapSizeY(Math.max(0, height)));
    }
}
