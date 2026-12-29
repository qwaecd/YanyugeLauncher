// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.ui;

import com.jfoenix.controls.JFXButton;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ObservableBooleanValue;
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
import org.jackhuang.hmcl.game.HMCLGameRepositorySnapshot;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.SVG;
import org.jackhuang.hmcl.ui.instances.GameListPopupMenu;
import org.jackhuang.hmcl.ui.main.MainPage;
import org.jackhuang.hmcl.util.javafx.BindingMapping;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.Distribution;
import xin.yanyuge.launcher.modpack.subscription.PackLaunch;

import java.util.function.Consumer;

import static org.jackhuang.hmcl.util.i18n.I18n.i18n;
import static xin.yanyuge.launcher.Distribution.text;

/// Arranges HMCL's existing controls without taking ownership of their actions.
/// The original HBox continues to receive wheel events over the whole launch area.
@NotNullByDefault
public record LauncherHome(HBox actions, JFXButton launch, JFXButton menu) {
    /// Keep release and CI menus unchanged. Only development builds offer a separate test installation.
    public static Region installActions(JFXButton owner, PackLaunch launch) {
        var standard = installAction(owner, () -> launch.start(true, owner::fire));
        if (!Distribution.DEVELOPMENT)
            return standard;
        var test = installAction(owner, launch::startTest);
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
            return describe(snapshot.getRepository().isLoaded(), snapshot.getInstanceCount(),
                    selected == null ? null : selected.getId().toString());
        }, repository, page.currentGameProperty());

        bind(page, status, announcement, update, LauncherStyle.activeProperty());
    }

    /// Preserve the installation hint only when the unselected repository is empty.
    public static String launchHint(HMCLGameRepositorySnapshot snapshot) {
        Status status = describe(snapshot.getRepository().isLoaded(), snapshot.getInstanceCount(), null);
        return status.empty() ? PackLaunch.title() : status.action();
    }

    /// Keep the reversible layout tied to its page, not to the global lifetime of the theme.
    void bind(StackPane page, ObservableValue<Status> status, @Nullable Node announcement, StackPane update,
              ObservableBooleanValue active) {
        page.getStylesheets().add("/yanyuge/css/home.css");
        page.getProperties().put(LauncherHome.class, FXUtils.onWeakChangeAndOperate(active, new Consumer<>() {
            /// Retain only the current layout's original control state.
            private @Nullable Runnable restore;

            /// A page initially using a custom theme already has the correct original layout.
            @Override
            public void accept(Boolean enabled) {
                if (enabled) {
                    restore = show(page, BindingMapping.of(status), announcement, update);
                } else if (restore != null) {
                    restore.run();
                    restore = null;
                }
            }
        }));
    }

    /// The visible labels describe the route already handled by PackLaunch.
    @NotNullByDefault
    record Status(String caption, String detail, String action, boolean empty) {
    }

    /// Separate an unfinished scan from a genuinely empty repository.
    static Status describe(boolean loaded, int count, @Nullable String selected) {
        if (selected != null)
            return new Status(text("当前实例", "Current instance"), selected, i18n("instance.launch"), false);
        if (!loaded)
            return new Status(text("游戏目录", "Game directory"), text("正在读取实例…", "Loading instances…"),
                    i18n("instance.launch.empty"), false);
        if (count > 0)
            return new Status(text("当前实例", "Current instance"), text("尚未选择", "None selected"),
                    text("选择实例", "Select instance"), false);
        return new Status(text("尚未安装实例", "No local instances"), text("烟雨阁服务器整合包", "Yanyuge server pack"),
                text("安装并启动", "Install and play"), true);
    }

    /// Places the notice in normal layout so it never covers either launch action.
    private Runnable show(StackPane page, BindingMapping<?, Status> status, @Nullable Node announcement, StackPane update) {
        page.getStyleClass().add("yyg-home");
        page.getChildren().removeAll(update, actions);
        if (announcement != null)
            page.getChildren().remove(announcement);

        var panorama = new StackPane(new HomeArtwork.Landscape(), update);
        panorama.minHeightProperty().bind(Bindings.when(update.visibleProperty()).then(update.minHeightProperty()).otherwise(0));
        panorama.setPrefHeight(0);
        VBox.setVgrow(panorama, Priority.ALWAYS);
        var body = new VBox(HomeArtwork.wordmark());
        @Nullable Notice notice = announcement == null ? null : new Notice(announcement);
        if (notice != null)
            body.getChildren().add(notice);
        VBox.setMargin(panorama, new Insets(12, 0, 18, 0));
        body.getChildren().addAll(panorama, actions);
        page.getChildren().add(body);

        actions.getStyleClass().remove("launch-pane");
        actions.getStyleClass().add("yyg-actions");
        actions.getChildren().remove(launch);
        var originalDisplay = launch.getContentDisplay();
        @Nullable String originalText = launch.getText();
        @Nullable String originalMenuName = menu.getAccessibleText();
        launch.setContentDisplay(ContentDisplay.TEXT_ONLY);
        launch.textProperty().bind(status.map(Status::action));
        var primary = new BrandButton(launch);
        var fox = HomeArtwork.fox();
        fox.visibleProperty().bind(status.map(Status::empty));
        fox.managedProperty().bind(fox.visibleProperty());
        // Keep the popup anchor laid out for right clicks even when the list is empty.
        menu.visibleProperty().bind(fox.visibleProperty().not());
        menu.setAccessibleText(i18n("instance.switch"));
        actions.getChildren().setAll(fox, instanceInfo(status), menu, primary);

        // The original graphic keeps tracking the selected instance while hidden.
        return () -> {
            page.getStyleClass().remove("yyg-home");
            page.getChildren().remove(body);
            panorama.getChildren().remove(update);
            body.getChildren().remove(actions);
            primary.release();
            launch.textProperty().unbind();
            launch.setText(originalText);
            launch.setContentDisplay(originalDisplay);
            menu.visibleProperty().unbind();
            menu.setVisible(true);
            menu.setAccessibleText(originalMenuName);
            actions.getChildren().setAll(launch, menu);
            actions.getStyleClass().remove("yyg-actions");
            actions.getStyleClass().add("launch-pane");
            if (notice != null && announcement != null) {
                notice.setContent(null);
                page.getChildren().add(announcement);
            }
            page.getChildren().addAll(update, actions);
        };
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
