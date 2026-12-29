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
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import static org.jackhuang.hmcl.util.logging.Logger.LOG;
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

    /// The control that initiated the request. Only the two menu items force an additional install.
    @NotNullByDefault
    public enum Entry {
        /// Main launch button, including its keyboard shortcut.
        HOME,
        /// Instance shortcut on the left.
        SIDEBAR,
        /// Separate instance list button, even when there are no instances.
        INSTANCE_LIST,
        /// Right-click on the main button or its arrow, including an empty menu with install actions.
        SECONDARY,
        /// Explicit install from the production subscription.
        MENU,
        /// Explicit install from the development subscription.
        TEST_MENU
    }

    /// A decision taken from one repository snapshot, before any UI effects.
    @NotNullByDefault
    enum Action {
        /// Wait until the selected repository publishes its first loaded snapshot.
        WAIT,
        /// Launch the selected instance.
        LAUNCH,
        /// Open settings for the selected instance.
        MANAGE,
        /// Show the home popup containing visible instances.
        CHOOSE,
        /// Open the full instance list from the sidebar.
        LIST,
        /// Install alongside any existing instances.
        INSTALL
    }

    /// Only fixed results can be submitted to the install log, including on error paths.
    @NotNullByDefault
    private enum Outcome {
        /// Another click is already waiting or installing.
        BUSY,
        /// The user switched repositories during the initial scan.
        DIRECTORY_CHANGED,
        /// The test subscription editor is required first.
        CONFIGURE,
        /// The workspace cannot save the required test key.
        READ_ONLY,
        /// The confirmation no longer refers to the current settings.
        SETTINGS_CHANGED,
        /// The user declined the confirmation or cancelled installation.
        CANCELLED,
        /// The subscription address or key is invalid.
        INVALID_SETTINGS,
        /// The task failed before publishing an instance.
        INSTALL_FAILED,
        /// A published instance could not be loaded for launch.
        REFRESH_FAILED,
        /// Control passed to the normal launcher, which handles login and game startup.
        LAUNCH_HANDOFF;

        /// Keep UI messages, exception text and configuration values out of diagnostics.
        void log(Entry entry) {
            LOG.info("[ServerPack] entry=" + entry.name() + " result=" + name());
        }
    }

    /// Opens the existing instance menu anchored to the home controls.
    private final Runnable choose;

    /// The home and sidebar share this coordinator and its pending installation guard.
    public PackLaunch(Runnable choose) {
        this.choose = choose;
    }

    /// Explicit installs are independent of selection. Never substitute another instance for a hidden selection.
    static Action route(Entry entry, HomeInstances instances, boolean selected) {
        if (entry == Entry.INSTANCE_LIST)
            return Action.LIST;
        if (entry == Entry.SECONDARY)
            return Action.CHOOSE;
        boolean manual = entry == Entry.MENU || entry == Entry.TEST_MENU;
        if (!manual && selected)
            return entry == Entry.SIDEBAR ? Action.MANAGE : Action.LAUNCH;
        if (!instances.loaded())
            return Action.WAIT;
        if (manual || instances.offersInstall())
            return Action.INSTALL;
        return entry == Entry.SIDEBAR ? Action.LIST : Action.CHOOSE;
    }

    /// Restrict diagnostics to closed categories and counts. Never serialize a directory, instance or exception.
    static String diagnostic(Entry entry, boolean userDirectory, HomeInstances instances, boolean selected, Action action) {
        return "[ServerPack] entry=" + entry.name() + " directory=" + (userDirectory ? "USER" : "WORKSPACE")
                + " loaded=" + instances.loaded() + " total=" + instances.total() + " visible=" + instances.visible()
                + " selected=" + selected + " action=" + action.name();
    }

    /// Wait for the original directory, then make the decision using the latest snapshot and selection.
    public void start(Entry entry) {
        if (entry == Entry.TEST_MENU && !Distribution.DEVELOPMENT)
            return;
        var repository = GameDirectoryManager.getSelectedRepository();
        @Nullable HMCLGameInstance selected = repository.getSelectedInstance();
        var instances = HomeInstances.from(repository.getSnapshot());
        var action = route(entry, instances, selected != null);
        if (pending && (action == Action.INSTALL || action == Action.WAIT)) {
            Outcome.BUSY.log(entry);
            if (installing != null && installing.isCancelled())
                Controllers.showToast(text("上次安装正在清理，请稍后重试。", "Installation cleanup is still in progress. Please retry shortly."));
            return;
        }
        boolean userDirectory = GameDirectoryManager.isUserGameDirectory(repository.getGameDirectory());
        LOG.info(diagnostic(entry, userDirectory, instances, selected != null, action));
        switch (action) {
            case WAIT -> {
                pending = true;
                afterLoad(repository, () -> {
                    pending = false;
                    if (GameDirectoryManager.getSelectedRepository() == repository)
                        start(entry);
                    else
                        Outcome.DIRECTORY_CHANGED.log(entry);
                });
            }
            case LAUNCH -> Instances.launch(selected);
            case MANAGE -> Instances.modifyGameSettings(Objects.requireNonNull(selected));
            case CHOOSE -> choose.run();
            case LIST -> Controllers.navigate(Controllers.getGameListPage());
            case INSTALL -> install(repository, entry);
        }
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

    /// Resolve the first-install choice once. A shared workspace cannot silently start a test pack.
    private void install(HMCLGameRepository repository, Entry entry) {
        Runnable retry = () -> start(entry);
        try {
            var settings = entry == Entry.MENU ? PackSettings.DEFAULT : PackSettings.firstInstall();
            @Nullable PackSettings.Subscription source = settings.custom();
            if (entry == Entry.TEST_MENU && source == null) {
                Outcome.CONFIGURE.log(entry);
                configureTest(repository);
                return;
            }
            if (source == null) {
                if (!Distribution.PACK_ROOT.endsWith("/"))
                    throw new GeneralSecurityException("Missing pack root");
                var installer = new PackInstall(repository.getDependency(), PackTrust.production());
                show(entry, repository, installer, installer.install(PackSettings.MAIN));
                return;
            }
            if (!SettingsManager.settings().isSavable() && !settings.approved().contains(source)) {
                Outcome.READ_ONLY.log(entry);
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
                        if (GameDirectoryManager.getSelectedRepository() != repository || !settings.equals(PackSettings.current())) {
                            Outcome.SETTINGS_CHANGED.log(entry);
                            return;
                        }
                        SettingsManager.settings().developmentPacksProperty().set(settings.approve(source));
                        var installer = new PackInstall(repository.getDependency(), trust);
                        show(entry, repository, installer, installer.install(source.uri()));
                    }).addCancel(() -> {
                        pending = false;
                        Outcome.CANCELLED.log(entry);
                    }).build());
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            Outcome.INVALID_SETTINGS.log(entry);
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
                    start(Entry.TEST_MENU);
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
    private void show(Entry entry, HMCLGameRepository repository, PackInstall installer, Task<GameInstanceID> task) {
        pending = true;
        Task<?> progress = task.thenComposeAsync(id -> refresh(repository, installer, id, Schedulers.javafx(), instance -> {
            if (installing == null || installing.isCancelled())
                return;
            var game = (HMCLGameInstance) instance;
            game.enableIsolation();
            repository.setSelectedInstance(game);
            Outcome.LAUNCH_HANDOFF.log(entry);
            Instances.launch(game, LauncherHelper::markServerPackInstalled);
        }));
        var executor = progress.executor();
        installing = executor;
        // A queued cancellation may prevent even the root task's completion observer from running.
        new PackProgress(executor).show(title()).thenAcceptAsync(success -> {
            installing = null;
            pending = false;
            if (Controllers.isStopped() || success)
                return;
            if (executor.isCancelled() || executor.getException() instanceof CancellationException) {
                Outcome.CANCELLED.log(entry);
                return;
            }
            @Nullable GameInstanceID installed = task.getResult();
            if (installed == null) {
                Outcome.INSTALL_FAILED.log(entry);
                failed(installer.failure(), () -> start(entry));
            } else {
                Outcome.REFRESH_FAILED.log(entry);
                failed(text("整合包已安装，无法加载实例。", "The pack was installed but could not be loaded."),
                        () -> show(entry, repository, installer, Task.completed(installed)));
            }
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
