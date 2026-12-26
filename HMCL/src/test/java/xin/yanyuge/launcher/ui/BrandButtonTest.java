// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.ui;

import com.jfoenix.controls.JFXButton;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Rectangle;
import org.jackhuang.hmcl.JavaFXLauncher;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/// Exercises the branded launcher action and the return to HMCL's usual button.
@NotNullByDefault
class BrandButtonTest {
    /// The shared JavaFX test toolkit disables motion, so each state must settle immediately.
    @Test
    void decorationPreservesTheOriginalButton() throws Exception {
        assumeTrue(JavaFXLauncher.isStarted());
        CompletableFuture.runAsync(() -> {
            var clicks = new AtomicInteger();
            var button = new JFXButton("启动游戏");
            button.setDefaultButton(true);
            button.setOnAction(event -> clicks.incrementAndGet());
            var frame = new BrandButton(button);
            var root = new StackPane(frame);
            root.getStyleClass().add("yanyuge-light");
            var scene = new Scene(root, 180, 56);
            scene.getStylesheets().addAll("/assets/css/blue.css", "/assets/css/root.css", "/yanyuge/css/launcher.css");
            root.applyCss();
            root.layout();

            // The missing visual corners are part of the rectangular launch target.
            assertTrue(button.contains(1, 1));
            assertTrue(button.contains(frame.getWidth() - 1, frame.getHeight() - 1));
            var pixel = (Rectangle) Objects.requireNonNull(frame.lookup(".pixel"));
            assertTrue(pixel.isMouseTransparent());
            double x = pixel.getX();
            double y = pixel.getY();
            var bounds = button.getLayoutBounds();
            button.arm();
            root.layout();
            assertEquals(x + 4, pixel.getX());
            assertEquals(y + 4, pixel.getY());
            assertEquals(bounds, button.getLayoutBounds());
            button.fire();
            button.disarm();
            button.setDisable(true);
            root.layout();
            assertEquals(x, pixel.getX());
            assertEquals(y, pixel.getY());
            button.fire();
            assertEquals(1, clicks.get());

            assertSame(button, frame.release());
            root.getChildren().setAll(button);
            button.setDisable(false);
            root.applyCss();
            root.layout();
            assertTrue(button.isDefaultButton());
            button.fire();
            assertEquals(2, clicks.get());
        }, Platform::runLater).get(15, TimeUnit.SECONDS);
    }
}
