// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.game.HMCLGameInstance;
import org.jackhuang.hmcl.task.Schedulers;
import org.jackhuang.hmcl.ui.Controllers;
import org.jackhuang.hmcl.ui.construct.MessageDialogPane;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static xin.yanyuge.launcher.Distribution.text;

/// FX entry point shared by the instance list and instance details in every distribution.
@NotNullByDefault
public final class PackManualUpdate {
    /// FX-thread guard against a double click or a second check while cancellation is draining.
    private static final Set<Path> ACTIVE = new HashSet<>();

    /// Each action captures the clicked instance independently of the current selection.
    private PackManualUpdate() {
    }

    /// Inspect the local envelope off the FX thread. Only unrelated packs use the original wizard.
    public static void start(HMCLGameInstance instance, Runnable importPack) {
        Path root = instance.getInstanceRoot().toAbsolutePath().normalize();
        if (!ACTIVE.add(root)) {
            Controllers.showToast(text("此实例正在检查或更新，请稍候。", "A pack check or update is already in progress."));
            return;
        }
        var settings = PackSettings.current();
        var check = new PackCheck(instance, instance.getRepository().getDependency(),
                () -> PackTrust.installed(settings), new PackGame());
        CompletableFuture.supplyAsync(check::managed, Schedulers.io()).whenCompleteAsync((managed, error) -> {
            ACTIVE.remove(root);
            if (Controllers.isStopped())
                return;
            if (error != null) {
                Controllers.dialog(new MessageDialogPane.Builder(text("无法读取实例信息。", "Could not inspect the instance."),
                        instance.getId().toString(), MessageDialogPane.MessageType.ERROR).plainText().ok(null).build());
            } else if (managed) {
                run(root, check, false);
            } else {
                importPack.run();
            }
        }, Schedulers.javafx());
    }

    /// Hold the slot through rollback and cleanup, even if the progress pane runs in the background.
    private static void run(Path root, PackCheck check, boolean confirmed) {
        if (!ACTIVE.add(root))
            return;
        var task = check.manual(confirmed);
        var executor = task.executor();
        String title = confirmed ? text("正在更新整合包", "Updating server pack")
                : text("正在检查整合包更新", "Checking for pack updates");
        new PackProgress(executor).show(title).thenAcceptAsync(success -> {
            ACTIVE.remove(root);
            @Nullable PackCheck.Result result = task.getResult();
            if (Controllers.isStopped() || !success || executor.isCancelled()
                    || result == null || result == PackCheck.Result.CANCEL)
                return;
            Controllers.dialog(dialog(result, check.message(), () -> run(root, check, result == PackCheck.Result.CONFIRM)));
        }, Schedulers.javafx());
    }

    /// All displayed instance and publication data is plain text. Escape never applies an update.
    static MessageDialogPane dialog(PackCheck.Result result, String message, Runnable next) {
        return switch (result) {
            case CONFIRM -> new MessageDialogPane.Builder(message, text("确认更新整合包", "Confirm pack update"),
                    MessageDialogPane.MessageType.QUESTION).plainText()
                    .addAction(text("确认更新", "Update"), next).addCancel(null).build();
            case FAILED -> new MessageDialogPane.Builder(message, text("整合包检查或更新失败", "Pack check or update failed"),
                    MessageDialogPane.MessageType.ERROR).plainText()
                    .addAction(text("重新检查", "Check again"), next).addCancel(null).build();
            case DONE -> new MessageDialogPane.Builder(message, text("服务器整合包", "Server pack"),
                    MessageDialogPane.MessageType.SUCCESS).plainText().ok(null).build();
            default -> throw new IllegalArgumentException("Unexpected manual check result");
        };
    }
}
