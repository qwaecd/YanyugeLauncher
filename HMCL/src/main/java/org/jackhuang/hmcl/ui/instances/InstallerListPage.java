// SPDX-FileCopyrightText: Copyright (C) 2020 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ui.instances;

import javafx.beans.value.ObservableValue;
import javafx.geometry.Insets;
import javafx.scene.control.ListView;
import javafx.scene.control.Tooltip;
import javafx.stage.FileChooser;
import org.jackhuang.hmcl.game.GameComponentAnalyzer;
import org.jackhuang.hmcl.game.GameComponentType;
import org.jackhuang.hmcl.game.HMCLGameInstance;
import org.jackhuang.hmcl.game.HMCLGameRepository;
import org.jackhuang.hmcl.task.Schedulers;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.ui.*;
import org.jackhuang.hmcl.ui.download.UpdateInstallerWizardProvider;
import org.jackhuang.hmcl.util.TaskCancellationAction;
import org.jackhuang.hmcl.util.io.FileUtils;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.modpack.subscription.PackComponentAccess;

import java.nio.file.Path;
import java.util.*;

import static org.jackhuang.hmcl.util.i18n.I18n.i18n;

public class InstallerListPage extends ListPaneBase<InstallerItem> {
    private final WeakListenerHolder listenerHolder = new WeakListenerHolder();
    private @Nullable HMCLGameInstance gameInstance;
    /// Prevent a delayed permissions read from repopulating a refreshed or switched list.
    private long loadRequest;

    /// Creates an installer list that reloads when `instanceContext` changes.
    ///
    /// @param instanceContext the parent page's instance property
    public InstallerListPage(ObservableValue<? extends HMCLGameInstance.Optional> instanceContext) {
        getListView().setPadding(Insets.EMPTY);
        Objects.requireNonNull(instanceContext, "instanceContext");
        FXUtils.applyDragListener(this, it -> Set.of("jar", "exe").contains(FileUtils.getExtension(it)), mods -> {
            if (!mods.isEmpty())
                doInstallOffline(mods.get(0));
        });

        listenerHolder.add(FXUtils.onWeakChangeAndOperate(instanceContext, current -> {
            if (current != null) {
                loadInstance(current);
            }
        }));

        setToolbarButtons(Collections.singletonList(
                createToolbarButton(i18n("install.installer.install_offline"), SVG.ADD, this::installOffline)
        ));
    }

    /// Styles the cell surface and forwards single clicks to the current installer item.
    @Override
    protected ItemCell<InstallerItem> createItemCell(ListView<InstallerItem> listView) {
        var cell = ItemCell.forNode(listView);
        cell.itemProperty().addListener((var observable, @Nullable var previous, @Nullable var item) ->
                cell.setTooltip(item != null && item.isDisable() ? new Tooltip(item.getAccessibleHelp()) : null));
        var feedback = cell.getFeedbackContainer();
        feedback.getStyleClass().add("installer-item-wrapper");
        feedback.setOnMouseClicked(event -> {
            @Nullable InstallerItem item = cell.getItem();
            if (item != null)
                item.handleInstallClick(event);
        });
        return cell;
    }

    /// Rebuilds the component controls for the selected instance, or clears them if none is selected.
    /// Minecraft editing follows the stored manifest's modifiability; other installed components
    /// require a recognized patch to expose editing controls.
    public void loadInstance(HMCLGameInstance.Optional instance) {
        @Nullable HMCLGameInstance gameInstance = instance.instance();
        this.gameInstance = gameInstance;
        long request = ++loadRequest;
        getItems().clear();
        if (gameInstance == null)
            return;

        PackComponentAccess.load(gameInstance, access -> {
            if (request == loadRequest)
                showComponents(gameInstance, access);
        });
    }

    /// Locked entries have no click or remove callbacks, including clicks forwarded by the list cell.
    private void showComponents(HMCLGameInstance gameInstance, PackComponentAccess access) {
        InstallerItem.InstallerItemGroup group = new InstallerItem.InstallerItemGroup(gameInstance.getVersion(), InstallerItem.Style.LIST_ITEM);

        // Conventional libraries: game, fabric, legacyfabric, forge, cleanroom, neoforge, liteloader, optifine
        for (InstallerItem component : group.getComponents()) {

            // Skip fabric-api and quilt-api and legacyfabric-api
            if (component.getComponentType().getPatchId().endsWith("-api")) {
                continue;
            }

            @Nullable String libraryVersion = gameInstance.getComponentVersion(component.getComponentType());

            if (libraryVersion != null) {
                component.versionProperty().set(new InstallerItem.InstalledState(
                        libraryVersion,
                        component.getComponentType() == GameComponentType.GAME
                                ? !gameInstance.getManifest().isModifiable()
                                : !gameInstance.getAnalyzer().isClear(component.getComponentType()),
                        false
                ));
            } else {
                component.versionProperty().set(null);
            }

            if (bindRemoval(gameInstance, access, component)) {
                component.setOnInstall(() -> Controllers.getDecorator().startWizard(
                        new UpdateInstallerWizardProvider(gameInstance, component.getComponentType(), libraryVersion)));
            }

            getItems().add(component);
        }

        var currentItems = getItems().stream().map(InstallerItem::getComponentType).toList();
        // other third-party libraries which are unable to manage.
        for (GameComponentAnalyzer.Mark mark : gameInstance.getAnalyzer()) {
            if (currentItems.contains(mark.componentType())) continue;

            // we have done this library above.

            InstallerItem installerItem = new InstallerItem(mark.componentType(), InstallerItem.Style.LIST_ITEM);
            installerItem.versionProperty().set(new InstallerItem.InstalledState(mark.version(), false, false));
            bindRemoval(gameInstance, access, installerItem);

            getItems().add(installerItem);
        }
    }

    /// Bind both standard and third-party rows and check the published instance again before removal.
    private boolean bindRemoval(HMCLGameInstance instance, PackComponentAccess access, InstallerItem item) {
        GameComponentType type = item.getComponentType();
        if (access.protects(type)) {
            item.setDisable(true);
            item.setAccessibleHelp(access.notice());
            return false;
        }
        item.setOnRemove(() -> {
            var manager = instance.getRepository().getDependency();
            manager.updateInstanceAsync(instance.getId(), published -> {
                PackComponentAccess.read(published).check(type);
                return manager.removeComponentAsync(published, type);
            }).whenCompleteAsync(Schedulers.javafx(), (@Nullable Void ignored, @Nullable Throwable failure) -> {
                if (failure instanceof PackComponentAccess.LockedException locked)
                    Controllers.showToast(locked.notice());
                reloadCurrentInstance();
            }).start();
        });
        return true;
    }

    private void reloadCurrentInstance() {
        if (gameInstance != null) {
            loadInstance(HMCLGameInstance.Optional.of(gameInstance.getRepository(), gameInstance.getId()));
        }
    }

    public void installOffline() {
        FileChooser chooser = new FileChooser();
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(i18n("extension.modloader.installer"), "*.jar", "*.exe"));
        Path file = Controllers.showOpenDialog(chooser);
        if (file != null) doInstallOffline(file);
    }

    /// Runs a local component installer for the current modifiable instance and displays its result.
    private void doInstallOffline(Path file) {
        if (gameInstance == null || !gameInstance.getManifest().isModifiable()) {
            return;
        }

        HMCLGameRepository repository = gameInstance.getRepository();
        var manager = repository.getDependency();
        Task<?> task = manager.updateInstanceAsync(
                gameInstance.getId(),
                publishedInstance -> PackComponentAccess.installLocal(manager, publishedInstance, file));
        task.setName(i18n("install.installer.install_offline"));
        Controllers.taskDialog(task.whenCompleteAsync(Schedulers.javafx(), (ignored, exception) -> {
            if (exception == null) {
                reloadCurrentInstance();
                Controllers.dialog(i18n("install.success"));
            } else {
                UpdateInstallerWizardProvider.alertFailureMessage(exception, null);
            }
        }), i18n("install.installer.install_offline"), TaskCancellationAction.NO_CANCEL);
    }

}
