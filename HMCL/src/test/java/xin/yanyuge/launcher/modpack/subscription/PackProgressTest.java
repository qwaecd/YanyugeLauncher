// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.ButtonBase;
import javafx.scene.layout.StackPane;
import org.jackhuang.hmcl.setting.LauncherSettings;
import org.jackhuang.hmcl.setting.SettingsManager;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.ui.DialogUtils;
import org.jackhuang.hmcl.ui.construct.TaskDialogPane;
import org.jackhuang.hmcl.util.TaskManager;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Objects;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/// Exercise a real JavaFX cancel button while a non-download worker deliberately holds the queue slot.
@NotNullByDefault
@EnabledIf("org.jackhuang.hmcl.JavaFXLauncher#isStarted")
final class PackProgressTest {
    /// The pack's larger cancel target follows the active appearance without resizing ordinary dialogs.
    @Test
    void packStylesFollowAppearance() throws Exception {
        fx(() -> {
            var ordinary = new TaskDialogPane(null);
            var progress = new PackProgress(Task.runAsync(() -> fail("Unexpected submission")).executor());
            var pack = progress.dialog("Pack test", message -> fail(message));
            var container = new StackPane(ordinary, pack);
            var scene = new Scene(container, 800, 500);
            scene.getStylesheets().addAll("/assets/css/blue.css", "/assets/css/root.css", "/yanyuge/css/launcher.css");
            container.applyCss();
            var ordinaryCancel = (ButtonBase) Objects.requireNonNull(ordinary.lookup(".dialog-cancel"));
            var packCancel = (ButtonBase) Objects.requireNonNull(pack.lookup(".dialog-cancel"));
            double initial = ordinaryCancel.getMinHeight();
            assertEquals(initial, packCancel.getMinHeight());

            container.getStyleClass().add("yanyuge-light");
            container.applyCss();
            assertTrue(packCancel.getMinHeight() >= 44);
            assertEquals(initial, ordinaryCancel.getMinHeight());

            container.getStyleClass().remove("yanyuge-light");
            container.applyCss();
            assertEquals(initial, packCancel.getMinHeight());
            return true;
        });
    }

    /// A click dismisses the modal synchronously. Neither queued work nor the next operation may start early.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void dismissBeforeCleanup(boolean queued) throws Exception {
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var worker = Task.runAsync(() -> {
            started.countDown();
            assertTrue(release.await(15, TimeUnit.SECONDS));
        }).executor();
        var executor = queued ? Task.runAsync(() -> fail("Cancelled queued task ran")).executor() : worker;
        var settings = SettingsManager.class.getDeclaredField("launcherSettings");
        settings.setAccessible(true);
        @Nullable Object previous = settings.get(null);
        try {
            var temporary = new LauncherSettings();
            temporary.animationDisabledProperty().set(true);
            settings.set(null, temporary);
            var completion = fx(() -> {
                if (queued)
                    TaskManager.getInstance().submit(worker, null);
                var progress = new PackProgress(executor);
                var pane = progress.dialog("Pack test", message -> assertFalse(message.isBlank()));
                var container = new StackPane();
                new Scene(container, 800, 500);
                DialogUtils.show(container, pane);
                var result = pane.startExecutor();
                assertEquals(queued, pane.queuedProperty().get());
                assertTrue(DialogUtils.isShowing(pane));
                // The independent worker has no FX dependency. Hold its slot until after the assertions.
                assertTrue(started.await(5, TimeUnit.SECONDS));
                var cancel = (ButtonBase) pane.lookup(".dialog-cancel");
                assertNotNull(cancel);
                cancel.fire();
                assertTrue(executor.isCancelled());
                assertFalse(DialogUtils.isShowing(pane));
                assertTrue(pane.runningInBackgroundProperty().get());
                assertTrue(TaskManager.getInstance().getTasks().contains(pane));
                assertNotEquals("Pack test", pane.getTitle());
                assertFalse(result.isDone());
                return result;
            });
            release.countDown();
            assertFalse(completion.get(10, TimeUnit.SECONDS));
            assertTrue(fx(() -> TaskManager.getInstance().getTasks().isEmpty()));
        } finally {
            release.countDown();
            settings.set(null, previous);
        }
    }

    /// Observe dialog state on its owning thread without opening a desktop window.
    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(10, TimeUnit.SECONDS);
    }
}
