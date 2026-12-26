// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.game.HMCLGameInstance;
import org.jackhuang.hmcl.setting.GameSettings;
import org.jackhuang.hmcl.task.Schedulers;
import org.jackhuang.hmcl.ui.Controllers;
import org.jackhuang.hmcl.ui.construct.MessageDialogPane;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static xin.yanyuge.launcher.Distribution.text;

/// FX adapter for one LauncherHelper. Account selection and all normal launch options remain with HMCL.
@NotNullByDefault
public final class PackStartup {
    /// Owned until process creation or launch failure.
    private final PackGame game = new PackGame();

    /// Set by the P4 handoff only.
    private boolean justInstalled;

    /// The installer already checked the signed publication and all payloads.
    public void installed() {
        justInstalled = true;
    }

    /// Only a real launch enters this flow. Do not check when exporting a script.
    public void begin(HMCLGameInstance instance, GameSettings.Effective settings, Runnable launch) {
        boolean enabled = PackCheck.enabled(settings, justInstalled);
        justInstalled = false;
        if (!instance.isModpack() && !PackCheck.pending(instance)) {
            launch.run();
            return;
        }
        var packs = PackSettings.current();
        var check = new PackCheck(instance, instance.getRepository().getDependency(), () -> PackTrust.installed(packs), game);
        CompletableFuture.supplyAsync(check::managed, Schedulers.io()).whenCompleteAsync((managed, error) -> {
            if (Controllers.isStopped())
                return;
            if (error != null) {
                Controllers.dialog(new MessageDialogPane.Builder(text("无法读取实例信息。", "Could not inspect the instance."),
                        instance.getId().toString(), MessageDialogPane.MessageType.ERROR).plainText().ok(null).build());
            } else if (!managed) {
                launch.run();
            } else {
                run(check, enabled, launch);
            }
        }, Schedulers.javafx());
    }

    /// Use the task queue only when checking or recovering. Wait for stop notification before any launch.
    private void run(PackCheck check, boolean enabled, Runnable launch) {
        var task = check.run(enabled);
        if (!enabled && !check.pending()) {
            task.whenCompleteAsync(Schedulers.javafx(), (result, error) ->
                    finish(check, error == null ? result : PackCheck.Result.CANCEL, enabled, launch)).start();
            return;
        }
        var executor = task.executor();
        var progress = new PackProgress(executor);
        progress.show(text("检查服务器整合包", "Checking server pack")).thenAcceptAsync(success -> {
            @Nullable PackCheck.Result result = task.getResult();
            if (result == null || !success || executor.isCancelled())
                result = PackCheck.Result.CANCEL;
            finish(check, result, enabled, launch);
        }, Schedulers.javafx());
    }

    /// Continuing goes straight to admission, while repair explicitly restarts the failed operation.
    private void finish(PackCheck check, PackCheck.Result result, boolean enabled, Runnable launch) {
        if (Controllers.isStopped() || result == PackCheck.Result.CANCEL) {
            game.release();
            return;
        }
        if (result == PackCheck.Result.LAUNCH) {
            try {
                launch.run();
            } catch (RuntimeException | Error failure) {
                game.release();
                throw failure;
            }
            return;
        }
        boolean repair = result == PackCheck.Result.REPAIR;
        String hint = repair
                ? text("请先排除占用或恢复文件，再重试修复。", "Resolve file conflicts or locks before retrying repair.")
                : text("继续使用本地版本可能无法进入服务器。", "The local version may not be able to join the server.");
        var decision = new Decision(repair && enabled, retry -> run(check, retry, launch));
        Controllers.dialog(new MessageDialogPane.Builder(check.message() + "\n" + hint,
                text("服务器整合包", "Server pack"), MessageDialogPane.MessageType.WARNING)
                .plainText().addAction(repair ? text("修复", "Repair") : text("继续启动", "Launch anyway"), decision::accept)
                .addCancel(decision::cancel).build());
    }

    /// A single FX dialog may either resume once or cancel permanently.
    @NotNullByDefault
    static final class Decision {
        /// Only explicit repair of a checked launch may repeat a remote check.
        private final boolean retry;
        /// Consumed before invoking the continuation.
        private @Nullable Consumer<Boolean> resume;

        /// Capture the action for this particular failure.
        Decision(boolean retry, Consumer<Boolean> resume) {
            this.retry = retry;
            this.resume = resume;
        }

        /// Continue without re-entering the failed check unless explicitly repairing.
        void accept() {
            @Nullable Consumer<Boolean> action = resume;
            resume = null;
            if (action != null)
                action.accept(retry);
        }

        /// Escape and Cancel use the same terminal action.
        void cancel() {
            resume = null;
        }
    }

    /// Run immediately after spawn, before the launcher can close or the next task can be cancelled.
    public void started(Process process) {
        game.started(process.toHandle());
    }

    /// Release admission when no process was started.
    public void stopped() {
        game.release();
    }
}
