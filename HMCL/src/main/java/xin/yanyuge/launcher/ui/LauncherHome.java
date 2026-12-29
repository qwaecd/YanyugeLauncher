// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.ui;

import com.jfoenix.controls.JFXButton;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.jackhuang.hmcl.game.HMCLGameInstance;
import org.jackhuang.hmcl.game.HMCLGameRepository;
import org.jackhuang.hmcl.game.HMCLGameRepositorySnapshot;
import org.jackhuang.hmcl.setting.GameDirectoryManager;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.SVG;
import org.jackhuang.hmcl.ui.construct.AdvancedListItem;
import org.jackhuang.hmcl.ui.instances.GameListPopupMenu;
import org.jackhuang.hmcl.ui.main.MainPage;
import org.jackhuang.hmcl.util.javafx.BindingMapping;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.Distribution;
import xin.yanyuge.launcher.modpack.subscription.HomeInstances;
import xin.yanyuge.launcher.modpack.subscription.PackLaunch;

import static org.jackhuang.hmcl.util.i18n.I18n.i18n;
import static xin.yanyuge.launcher.Distribution.text;

/// Arranges HMCL's existing controls without taking ownership of their actions.
/// The original HBox continues to receive wheel events over the whole launch area.
@NotNullByDefault
public record LauncherHome(HBox actions, JFXButton launch, JFXButton menu) {
    /// Keep release and CI menus unchanged. Only development builds offer a separate test installation.
    public static Region installActions(JFXButton owner, PackLaunch launch) {
        var standard = installAction(owner, () -> launch.start(PackLaunch.Entry.MENU));
        if (!Distribution.DEVELOPMENT)
            return standard;
        var test = installAction(owner, () -> launch.start(PackLaunch.Entry.TEST_MENU));
        test.setText(text("安装测试整合包", "Install test pack"));
        return new VBox(standard, test);
    }

    /// Keep manual installation below the instance list and dismiss the popup before starting it.
    public static JFXButton installAction(Node owner, Runnable install) {
        var action = new JFXButton(PackLaunch.title(), SVG.DOWNLOAD.createIcon(18));
        action.getStyleClass().add("menu-container");
        action.setAlignment(Pos.CENTER_LEFT);
        action.setGraphicTextGap(10);
        action.setMaxWidth(Double.MAX_VALUE);
        action.setMinHeight(44);
        action.setOnAction(event -> {
            GameListPopupMenu.hideShowing(owner);
            install.run();
        });
        return action;
    }

    /// Observes both the complete repository (including hidden instances) and the current selection.
    public void installOn(MainPage page, ObservableValue<HMCLGameRepositorySnapshot> repository,
                          @Nullable Node announcement, StackPane update) {
        var status = Bindings.createObjectBinding(() -> {
            var snapshot = repository.getValue();
            @Nullable HMCLGameInstance selected = page.getCurrentGame();
            return describe(HomeInstances.from(snapshot),
                    selected == null ? null : selected.getId().toString());
        }, repository, page.currentGameProperty());

        bind(page, status, announcement, update);
    }

    /// Reflect a completed scan even when the selection stays null across directory changes.
    public static void bindUnselected(AdvancedListItem item) {
        var snapshot = BindingMapping.of(GameDirectoryManager.selectedRepositoryProperty())
                .flatMap(HMCLGameRepository::snapshotProperty);
        bindUnselected(item, BindingMapping.of(snapshot).map(HomeInstances::from));
    }

    /// Use the sidebar's full list action when the home button would open the selection popup.
    static void bindUnselected(AdvancedListItem item, ObservableValue<HomeInstances> instances) {
        var state = BindingMapping.of(instances);
        item.titleProperty().bind(state.map(value -> value.loaded() && !value.offersInstall()
                ? text("尚未选择实例", "No instance selected") : describe(value, null).caption()));
        item.subtitleProperty().bind(state.map(value -> {
            if (!value.loaded())
                return describe(value, null).detail();
            return value.offersInstall() ? describe(value, null).action() : text("打开实例列表", "Open instance list");
        }));
    }

    /// Use the first-install hint only when no selectable row remains after loading.
    public static String launchHint(HMCLGameRepositorySnapshot snapshot) {
        Status status = describe(HomeInstances.from(snapshot), null);
        return status.offersInstall() ? PackLaunch.title() : status.action();
    }

    /// The visible labels describe the route already handled by PackLaunch.
    @NotNullByDefault
    record Status(String caption, String detail, String action, boolean offersInstall) {
    }

    /// Preserve a selected instance even when it is hidden from the popup.
    static Status describe(HomeInstances instances, @Nullable String selected) {
        if (selected != null)
            return new Status(text("当前实例", "Current instance"), selected, i18n("instance.launch"), false);
        if (!instances.loaded())
            return new Status(text("游戏目录", "Game directory"), text("正在读取实例…", "Loading instances…"),
                    i18n("instance.launch.empty"), false);
        if (!instances.offersInstall())
            return new Status(text("当前实例", "Current instance"), text("尚未选择", "None selected"),
                    text("选择实例", "Select instance"), false);
        String caption = instances.total() == 0 ? text("尚未安装实例", "No local instances")
                : text("暂无可见实例", "No visible instances");
        return new Status(caption, text("烟雨阁服务器整合包", "Yanyuge server pack"),
                text("安装并启动", "Install and play"), true);
    }

    /// Install the home once. Palette changes leave the controls, focus and popup anchor in place.
    void bind(StackPane page, ObservableValue<Status> state, @Nullable Node announcement, StackPane update) {
        var status = BindingMapping.of(state);
        page.getStylesheets().add("/yanyuge/css/home.css");
        page.getStyleClass().add("yyg-home");
        page.getChildren().removeAll(update, actions);
        if (announcement != null)
            page.getChildren().remove(announcement);

        var panorama = new StackPane(new HomeArtwork.Landscape(), update);
        panorama.minHeightProperty().bind(Bindings.when(update.visibleProperty()).then(update.minHeightProperty()).otherwise(0));
        panorama.setPrefHeight(0);
        VBox.setVgrow(panorama, Priority.ALWAYS);
        var wordmark = new StackPane(HomeArtwork.wordmark());
        wordmark.getStyleClass().add("yyg-wordmark");
        wordmark.setMaxWidth(Region.USE_PREF_SIZE);
        var body = new VBox(wordmark);
        if (announcement != null)
            body.getChildren().add(new Notice(announcement));
        VBox.setMargin(panorama, new Insets(12, 0, 18, 0));
        body.getChildren().addAll(panorama, actions);
        page.getChildren().add(body);

        actions.getStyleClass().remove("launch-pane");
        actions.getStyleClass().add("yyg-actions");
        actions.getChildren().remove(launch);
        launch.setContentDisplay(ContentDisplay.TEXT_ONLY);
        launch.textProperty().bind(status.map(Status::action));
        var primary = new BrandButton(launch);
        var fox = HomeArtwork.fox();
        fox.visibleProperty().bind(status.map(Status::offersInstall));
        fox.managedProperty().bind(fox.visibleProperty());
        // Keep the popup anchor laid out for right clicks even when the list is empty.
        menu.visibleProperty().bind(fox.visibleProperty().not());
        menu.setAccessibleText(i18n("instance.switch"));
        actions.getChildren().setAll(fox, instanceInfo(status), menu, primary);
    }

    /// Long translations can scroll without displacing the launch controls.
    @NotNullByDefault
    private static final class Notice extends ScrollPane {
        /// Compensate for the shadow insets HMCL reserves inside its announcement.
        Notice(Node announcement) {
            super(announcement);
            setMinHeight(0);
            setFitToWidth(true);
            setFocusTraversable(false);
            setHbarPolicy(ScrollBarPolicy.NEVER);
            VBox.setMargin(this, new Insets(0, -15, 0, -15));
        }

        /// Request the available width before measuring wrapped text.
        @Override
        public Orientation getContentBias() {
            return Orientation.HORIZONTAL;
        }

        /// Remeasure when the transition pane swaps the announcement for an empty node.
        @Override
        protected double computePrefHeight(double width) {
            @Nullable Node content = getContent();
            return content == null ? 0 : content.prefHeight(width);
        }
    }

    /// Only the instance name may shrink. Its full value is available on hover.
    private static VBox instanceInfo(BindingMapping<?, Status> status) {
        var caption = new Label();
        caption.getStyleClass().add("yyg-caption");
        caption.textProperty().bind(status.map(Status::caption));
        var detail = new Label();
        detail.setMinWidth(0);
        detail.getStyleClass().add("yyg-detail");
        detail.textProperty().bind(status.map(Status::detail));
        var tooltip = new Tooltip();
        tooltip.textProperty().bind(detail.textProperty());
        FXUtils.installFastTooltip(detail, tooltip);
        var info = new VBox(3, caption, detail);
        info.getStyleClass().add("yyg-instance");
        info.setMinWidth(0);
        info.setPrefWidth(0);
        HBox.setHgrow(info, Priority.ALWAYS);
        return info;
    }
}
