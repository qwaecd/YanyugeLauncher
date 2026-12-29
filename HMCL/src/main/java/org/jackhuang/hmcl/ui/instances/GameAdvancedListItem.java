// SPDX-FileCopyrightText: Copyright (C) 2020 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ui.instances;

import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.WeakChangeListener;
import javafx.scene.image.Image;
import org.jackhuang.hmcl.game.HMCLGameInstance;
import org.jackhuang.hmcl.setting.GameDirectoryManager;
import org.jackhuang.hmcl.setting.GameInstanceIconType;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.WeakListenerHolder;
import org.jackhuang.hmcl.ui.construct.AdvancedListItem;
import org.jackhuang.hmcl.ui.construct.ImageContainer;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.ui.LauncherHome;

import static org.jackhuang.hmcl.util.i18n.I18n.i18n;

/// Displays the current instance or the available action for the selected game directory.
public class GameAdvancedListItem extends AdvancedListItem {
    private final ImageContainer imageContainer;
    private final WeakListenerHolder holder = new WeakListenerHolder();

    /// Strongly held so [WeakChangeListener] keeps delivering icon updates.
    private final ChangeListener<Image> iconListener;

    private @Nullable WeakChangeListener<Image> weakIconListener;
    private @Nullable ReadOnlyObjectProperty<Image> observedIcon;

    /// Creates an item that follows the selected game instance and its icon.
    public GameAdvancedListItem() {
        this.imageContainer = new ImageContainer(LEFT_GRAPHIC_SIZE);
        this.iconListener = (observable, oldImage, newImage) -> imageContainer.setImage(newImage);
        imageContainer.setMouseTransparent(true);
        setLeftGraphic(imageContainer);

        holder.add(FXUtils.onWeakChangeAndOperate(GameDirectoryManager.selectedInstanceProperty(), this::loadInstance));
    }

    /// Follow repository changes only while the shortcut has no selected instance.
    private void loadInstance(@Nullable HMCLGameInstance instance) {
        unbindIcon();
        titleProperty().unbind();
        subtitleProperty().unbind();
        if (instance != null) {
            setTitle(i18n("instance.manage.manage"));
            setSubtitle(instance.getId().toString());
            observedIcon = instance.iconImageProperty();
            weakIconListener = new WeakChangeListener<>(iconListener);
            observedIcon.addListener(weakIconListener);
            imageContainer.setImage(instance.getIconImage());
            return;
        }

        LauncherHome.bindUnselected(this);
        imageContainer.setImage(GameInstanceIconType.DEFAULT.getIcon());
    }

    private void unbindIcon() {
        if (observedIcon != null && weakIconListener != null) {
            observedIcon.removeListener(weakIconListener);
        }
        observedIcon = null;
        weakIconListener = null;
    }
}
