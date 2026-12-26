// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.task.*;
import org.jackhuang.hmcl.ui.Controllers;
import org.jackhuang.hmcl.ui.construct.TaskDialogPane;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.modpack.download.PackDownloads;

import java.lang.reflect.Method;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import static xin.yanyuge.launcher.Distribution.text;

/// One pack dialog. Keep the queue slot until downloads, cleanup and any rollback have stopped.
@NotNullByDefault
final class PackProgress extends TaskListener {
    /// Java 17 has no virtual threads. Never interrupt a reusable pool worker.
    private static final @Nullable Method IS_VIRTUAL = virtualThreadMethod();

    /// Only workers belonging to downloads in this particular execution.
    private final ConcurrentHashMap<Task<?>, Thread> downloads = new ConcurrentHashMap<>();

    /// Also owns the ordinary cooperative cancellation signal used by the rest of the task graph.
    private final TaskExecutor executor;

    /// Attach before submission, including when the dialog starts out queued.
    PackProgress(TaskExecutor executor) {
        this.executor = executor;
        executor.addTaskListener(this);
    }

    /// Resolve the public Java 21 API without requiring it at class loading time.
    private static @Nullable Method virtualThreadMethod() {
        try {
            return Thread.class.getMethod("isVirtual");
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /// Capture the worker at task entry. Nested pack transfers run synchronously on their staging worker.
    @Override
    public void onRunning(Task<?> task) {
        if (IS_VIRTUAL == null || !(task instanceof FetchTask<?> || PackDownloads.isTransfer(task)))
            return;
        Thread worker = Thread.currentThread();
        try {
            if (!Boolean.TRUE.equals(IS_VIRTUAL.invoke(worker)))
                return;
        } catch (ReflectiveOperationException e) {
            return;
        }
        downloads.put(task, worker);
        // Cancellation can race the executor's last check before onRunning.
        if (executor.isCancelled())
            worker.interrupt();
    }

    /// TaskListener also routes failed and cancelled tasks through this callback.
    @Override
    public void onFinished(Task<?> task) {
        downloads.remove(task);
    }

    /// Interrupt blocking socket reads and permit waits off the FX thread. Never interrupt file application.
    void cancel() {
        if (!executor.isCancelled())
            executor.cancel();
        Schedulers.io().execute(() -> downloads.values().forEach(Thread::interrupt));
    }

    /// Give immediate feedback even on runtimes where a read must wait for its timeout.
    CompletableFuture<Boolean> show(String title) {
        var pane = dialog(title, Controllers::showToast);
        Controllers.dialog(pane);
        return pane.startExecutor();
    }

    /// Build the pane separately so it can also run in an isolated JavaFX scene.
    TaskDialogPane dialog(String title, Consumer<String> notify) {
        var pane = new TaskDialogPane(dialog -> {
            cancel();
            dialog.setTitle(text("正在取消并清理…", "Cancelling and cleaning up…"));
            dialog.runInBackground();
            notify.accept(text("已请求取消，正在后台清理…", "Cancellation requested. Cleaning up in the background…"));
        });
        pane.getStyleClass().add("yanyuge-pack-task");
        pane.getStylesheets().add("/yanyuge/css/pack.css");
        pane.setTitle(title);
        pane.setExecutor(executor);
        return pane;
    }
}
