// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import com.jfoenix.controls.JFXButton;
import com.jfoenix.controls.JFXDialogLayout;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.ObservableValue;
import org.jackhuang.hmcl.game.*;
import org.jackhuang.hmcl.setting.GameDirectoryManager;
import org.jackhuang.hmcl.setting.SettingsManager;
import org.jackhuang.hmcl.task.Schedulers;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.task.TaskExecutor;
import org.jackhuang.hmcl.ui.Controllers;
import org.jackhuang.hmcl.ui.construct.DialogCloseEvent;
import org.jackhuang.hmcl.ui.construct.MessageDialogPane;
import org.jackhuang.hmcl.ui.instances.Instances;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.Distribution;

import java.security.GeneralSecurityException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import static xin.yanyuge.launcher.Distribution.text;

/// Home-page first installation. All decisions and UI callbacks run on the FX thread.
@NotNullByDefault
public final class PackLaunch {
    /// One pending click per home page, including the initial repository load.
    private boolean pending;

    /// Retain the active executor through cleanup, even after cancellation hides the dialog.
    private @Nullable TaskExecutor installing;

    /// Caption shared by the explicit action and progress dialog.
    public static String title() {
        return text("安装服务器整合包", "Install server pack");
    }

    /// A manual installation may coexist with any selection. Automatic installation requires an empty snapshot.
    public void start(boolean manual, Runnable choose) {
        start(manual, false, choose);
    }

    /// A separate manual route never substitutes the production directory for missing test settings.
    public void startTest() {
        if (Distribution.DEVELOPMENT)
            start(true, true, () -> {});
    }

    /// Share the repository load and double-click guard across both menu actions.
    private void start(boolean manual, boolean test, Runnable choose) {
        if (pending) {
            if (installing != null && installing.isCancelled())
                Controllers.showToast(text("上次安装正在清理，请稍后重试。", "Installation cleanup is still in progress. Please retry shortly."));
            return;
        }
        pending = true;
        var repository = GameDirectoryManager.getSelectedRepository();
        afterLoad(repository, () -> {
            pending = false;
            if (GameDirectoryManager.getSelectedRepository() != repository)
                return;
            @Nullable HMCLGameInstance selected = repository.getSelectedInstance();
            route(manual, repository.getSnapshot().getInstanceCount(), selected,
                    Instances::launch, choose, () -> install(repository, manual, test, () -> start(manual, test, choose)));
        });
    }

    /// Observe only the first loaded snapshot. No extra refresh races the directory manager.
    static void afterLoad(DefaultGameRepository repository, Runnable ready) {
        if (repository.isLoaded()) {
            ready.run();
            return;
        }
        repository.snapshotProperty().addListener(new ChangeListener<DefaultGameRepositorySnapshot>() {
            /// Remove before invoking the continuation because installation publishes another snapshot.
            @Override
            public void changed(ObservableValue<? extends DefaultGameRepositorySnapshot> observable,
                                DefaultGameRepositorySnapshot previous, DefaultGameRepositorySnapshot current) {
                if (repository.isLoaded()) {
                    observable.removeListener(this);
                    ready.run();
                }
            }
        });
    }

    /// Existing instances go straight to normal selection or launch, regardless of integrity settings.
    static <T> void route(boolean manual, int count, @Nullable T selected, Consumer<T> launch,
                          Runnable choose, Runnable install) {
        if (!manual && selected != null)
            launch.accept(selected);
        else if (!manual && count > 0)
            choose.run();
        else
            install.run();
    }

    /// Resolve the first-install choice once. A shared workspace cannot silently start a test pack.
    private void install(HMCLGameRepository repository, boolean manual, boolean test, Runnable retry) {
        try {
            var settings = manual && !test ? PackSettings.DEFAULT : PackSettings.firstInstall();
            @Nullable PackSettings.Subscription source = settings.custom();
            if (test && source == null) {
                configureTest(repository);
                return;
            }
            if (source == null) {
                if (!Distribution.PACK_ROOT.endsWith("/"))
                    throw new GeneralSecurityException("Missing pack root");
                var installer = new PackInstall(repository.getDependency(), PackTrust.production());
                show(repository, installer, installer.install(PackSettings.MAIN), retry);
                return;
            }
            if (!SettingsManager.settings().isSavable() && !settings.approved().contains(source)) {
                failed(text("工作区只读，无法保存新的测试订阅公钥。", "This workspace cannot save a new test key."), retry);
                return;
            }
            var trust = PackTrust.custom(source);
            String message = text("即将从测试订阅安装并启动游戏，请核对地址和公钥指纹。",
                    "Check the test address and key fingerprint before installing and launching the game.")
                    + "\n\n" + source.directory() + "\nSHA-256  " + source.fingerprint();
            pending = true;
            Controllers.dialog(new MessageDialogPane.Builder(message, text("安装测试整合包", "Install test pack"), MessageDialogPane.MessageType.WARNING)
                    .plainText().addAction(text("安装测试包", "Install test pack"), () -> {
                        pending = false;
                        if (GameDirectoryManager.getSelectedRepository() != repository || !settings.equals(PackSettings.current()))
                            return;
                        SettingsManager.settings().developmentPacksProperty().set(settings.approve(source));
                        var installer = new PackInstall(repository.getDependency(), trust);
                        show(repository, installer, installer.install(source.uri()), retry);
                    }).addCancel(() -> pending = false).build());
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            failed(Distribution.DEVELOPMENT
                    ? text("整合包地址或公钥无效，请检查启动器设置。", "Check the pack address and key in launcher settings.")
                    : text("发行版尚未正确配置整合包地址或公钥。", "Invalid or missing pack address or release key."), retry);
        }
    }

    /// Reuse the settings editor on first use. Saving still requires the separate fingerprint confirmation.
    private void configureTest(HMCLGameRepository repository) {
        var dialog = new JFXDialogLayout();
        var editor = new PackSettingsPane(SettingsManager.settings(), () -> {
            dialog.fireEvent(new DialogCloseEvent());
            Platform.runLater(() -> {
                if (GameDirectoryManager.getSelectedRepository() == repository)
                    startTest();
            });
        });
        editor.setPrefWidth(500);
        dialog.setBody(editor);
        var cancel = new JFXButton(text("取消", "Cancel"));
        cancel.getStyleClass().add("dialog-cancel");
        cancel.setOnAction(event -> dialog.fireEvent(new DialogCloseEvent()));
        dialog.setActions(cancel);
        Controllers.dialog(dialog);
    }

    /// Refresh failures retry only the already published ID, never install a second copy.
    private void show(HMCLGameRepository repository, PackInstall installer, Task<GameInstanceID> task, Runnable retry) {
        pending = true;
        Task<?> progress = task.thenComposeAsync(id -> refresh(repository, installer, id, Schedulers.javafx(), instance -> {
            if (installing == null || installing.isCancelled())
                return;
            var game = (HMCLGameInstance) instance;
            game.enableIsolation();
            repository.setSelectedInstance(game);
            Instances.launch(game, LauncherHelper::markServerPackInstalled);
        }));
        var executor = progress.executor();
        installing = executor;
        // A queued cancellation may prevent even the root task's completion observer from running.
        new PackProgress(executor).show(title()).thenAcceptAsync(success -> {
            installing = null;
            pending = false;
            if (Controllers.isStopped() || success || executor.isCancelled() || executor.getException() instanceof CancellationException)
                return;
            @Nullable GameInstanceID installed = task.getResult();
            if (installed == null)
                failed(installer.failure(), retry);
            else
                failed(text("整合包已安装，无法加载实例。", "The pack was installed but could not be loaded."),
                        () -> show(repository, installer, Task.completed(installed), retry));
        }, Schedulers.javafx());
    }

    /// There is no previous installation to continue with.
    private static void failed(String reason, Runnable retry) {
        Controllers.dialogLater(new MessageDialogPane.Builder(reason, title(), MessageDialogPane.MessageType.WARNING)
                .plainText().addAction(text("重试", "Retry"), retry).addCancel(null).build());
    }

    /// Resolve the newly registered member once, then hand it directly to the ordinary launch flow.
    static Task<@Nullable Void> refresh(DefaultGameRepository repository, PackInstall installer, GameInstanceID id,
                                       Executor executor, Consumer<DefaultGameInstance> launch) {
        return repository.refreshAsync().thenSupplyAsync(() -> installer.verifyInstalled(repository.getInstance(id)))
                .thenAcceptAsync(executor, launch::accept);
    }
}
