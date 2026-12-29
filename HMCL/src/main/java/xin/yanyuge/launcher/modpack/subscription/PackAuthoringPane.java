// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.value.ObservableValue;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;
import org.jackhuang.hmcl.game.HMCLGameInstance;
import org.jackhuang.hmcl.task.Schedulers;
import org.jackhuang.hmcl.ui.Controllers;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.construct.ComponentList;
import org.jackhuang.hmcl.ui.construct.MessageDialogPane;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.Distribution;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static xin.yanyuge.launcher.Distribution.text;

/// Development-only instance settings. Never perform signature checks or file operations on the FX thread.
@NotNullByDefault
public final class PackAuthoringPane extends VBox {
    /// A stale marker can be removed explicitly, but it never authorizes edits.
    @NotNullByDefault
    private enum Mode {
        /// Apply the normal update and Mod rules.
        PLAYER,
        /// The signed installation matches the local editing record.
        EDITING,
        /// An unreadable editing record requires the editor to back up their work.
        STALE
    }

    /// Notify existing Mod pages after a successful switch without retaining the previous instance.
    private static final ReadOnlyObjectWrapper<@Nullable HMCLGameInstance> CHANGED = new ReadOnlyObjectWrapper<>();

    /// The instance currently displayed in this settings page.
    private final ObservableValue<@Nullable HMCLGameInstance> selection;

    /// Reject stale asynchronous reads, including switching away and back.
    private long request;

    /// A weak listener can refresh the affected Mod list immediately.
    public static ReadOnlyObjectProperty<@Nullable HMCLGameInstance> changedProperty() {
        return CHANGED.getReadOnlyProperty();
    }

    /// Omit the section for presets, regular games and unverified installations.
    public PackAuthoringPane(ObservableValue<@Nullable HMCLGameInstance> selection) {
        super(8);
        this.selection = selection;
        getStyleClass().add("yanyuge-pack-settings");
        getStylesheets().add("/yanyuge/css/pack.css");
        managedProperty().bind(visibleProperty());
        selection.addListener(observable -> refresh());
        refresh();
    }

    /// Limit disk reads to the selected server pack and capture the workspace trust on FX.
    private void refresh() {
        long id = ++request;
        setVisible(false);
        @Nullable var instance = selection.getValue();
        if (!Distribution.DEVELOPMENT || instance == null)
            return;
        var settings = PackSettings.current();
        CompletableFuture.supplyAsync(() -> {
            try {
                if (!instance.isModpack())
                    return null;
                PackPlanner.checkedRoot(instance);
                var installed = new PackSubscriptions(instance, PackTrust.installed(settings)).load().orElseThrow(IOException::new);
                if (!PackAuthoring.eligible(installed))
                    return null;
                try {
                    return PackAuthoring.active(instance, installed) ? Mode.EDITING : Mode.PLAYER;
                } catch (IOException stale) {
                    return Mode.STALE;
                }
            } catch (GeneralSecurityException | IOException e) {
                return null;
            }
        }, Schedulers.io()).thenAcceptAsync(mode -> {
            if (id == request && mode != null)
                display(instance, mode);
        }, Schedulers.javafx());
    }

    /// Reuse the launcher setting list, theme, text styles and native buttons.
    private void display(HMCLGameInstance instance, Mode mode) {
        boolean enabled = mode != Mode.PLAYER;
        String caption = switch (mode) {
            case PLAYER -> text("测试游玩", "Playtesting");
            case EDITING -> text("组包模式 · 已开启", "Pack editing · On");
            case STALE -> text("组包记录与实例不符", "Editing record mismatch");
        };
        var status = new Label(caption);
        status.getStyleClass().add("pack-target");
        var help = new Label(enabled
                ? text("启动游戏会保留修改。退出游戏后，在发布工具中选择此实例并同步团队版本。请勿加入个人模组。",
                        "Launch preserves edits. Close the game and sync this instance in the publisher. Keep personal mods out.")
                : text("仅负责组包的成员需要开启。日常测试可保留个人模组。",
                        "Only editors need this mode. Playtesters can keep personal mods."));
        if (mode == Mode.STALE)
            help.setText(text("请先备份正在编辑的文件，再退出组包模式并重新核对测试订阅。",
                    "Back up your edits before exiting editing mode and checking the test subscription."));
        help.setWrapText(true);
        help.getStyleClass().add("subtitle");
        String action = enabled ? text("退出组包模式", "Stop editing") : text("开启组包模式", "Start editing");
        var toggle = FXUtils.newBorderButton(action);
        toggle.setOnAction(event -> {
            String message = enabled
                    ? text("请先备份或发布修改。下次检查更新时，启动器可能覆盖尚未发布的文件。",
                            "Back up or publish your edits first. The next update check may overwrite unpublished files.")
                    : text("启动器将暂停此实例的整合包更新，并允许修改受管模组。请用发布工具同步，其他实例不受影响。",
                            "Managed updates will pause and managed mods will become editable for this instance. Sync with the publisher.");
            Controllers.dialog(new MessageDialogPane.Builder(instance.getId() + "\n" + message, action,
                    MessageDialogPane.MessageType.WARNING).plainText()
                    .addAction(action, () -> change(instance, !enabled)).addCancel(null).build());
        });
        var actions = new FlowPane(10, 8, toggle);
        if (mode == Mode.EDITING) {
            var copy = FXUtils.newBorderButton(text("复制实例路径", "Copy instance path"));
            copy.setOnAction(event -> {
                FXUtils.copyText(instance.getInstanceRoot().toAbsolutePath().toString());
                Controllers.showToast(text("已复制实例路径", "Instance path copied"));
            });
            actions.getChildren().add(copy);
        }
        var list = new ComponentList();
        list.getContent().add(new VBox(10, status, help, actions));
        getChildren().setAll(ComponentList.createComponentListTitle(text("测试整合包", "Test pack")), list);
        setVisible(true);
    }

    /// Revalidate when applying and invalidate cached Mod permissions even if the visible selection changed.
    private void change(HMCLGameInstance instance, boolean enabled) {
        if (selection.getValue() != instance)
            return;
        var settings = PackSettings.current();
        getChildren().forEach(child -> child.setDisable(true));
        CompletableFuture.runAsync(() -> {
            try {
                PackAuthoring.set(instance, PackTrust.installed(settings), enabled);
            } catch (IOException | GeneralSecurityException e) {
                throw new CompletionException(e);
            }
        }, Schedulers.io()).whenCompleteAsync((ignored, error) -> {
            if (error == null) {
                CHANGED.set(instance);
                CHANGED.set(null);
            } else {
                Controllers.showToast(text("无法切换。请关闭游戏，完成更新或恢复上次同步后重试。",
                        "Close the game and finish or recover any pending update or sync, then retry."));
            }
            refresh();
        }, Schedulers.javafx());
    }
}
