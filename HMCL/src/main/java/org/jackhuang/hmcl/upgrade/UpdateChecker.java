// SPDX-FileCopyrightText: Copyright (C) 2020 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.upgrade;

import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.beans.property.*;
import javafx.beans.value.ObservableBooleanValue;
import org.jackhuang.hmcl.Metadata;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.LauncherUpdates;

import java.io.IOException;

import static org.jackhuang.hmcl.util.Lang.*;
import static org.jackhuang.hmcl.util.logging.Logger.LOG;

public final class UpdateChecker {
    private UpdateChecker() {
    }

    private static final ObjectProperty<RemoteVersion> latestVersion = new SimpleObjectProperty<>();
    /// Only advertise newer stable team releases.
    private static final BooleanBinding outdated = Bindings.createBooleanBinding(
            () -> {
                @Nullable RemoteVersion latest = latestVersion.get();
                return latest != null && LauncherUpdates.newer(Metadata.VERSION, latest);
            },
            latestVersion);
    private static final ReadOnlyBooleanWrapper checkingUpdate = new ReadOnlyBooleanWrapper(false);
    private static final ReadOnlyObjectWrapper<@Nullable Throwable> error = new ReadOnlyObjectWrapper<>();

    /// Leave shared HMCL preview preferences untouched.
    public static void init() {
        requestCheckUpdate(UpdateChannel.getChannel(), false);
    }

    public static RemoteVersion getLatestVersion() {
        return latestVersion.get();
    }

    public static ReadOnlyObjectProperty<RemoteVersion> latestVersionProperty() {
        return latestVersion;
    }

    public static boolean isOutdated() {
        return outdated.get();
    }

    public static ObservableBooleanValue outdatedProperty() {
        return outdated;
    }

    public static boolean isCheckingUpdate() {
        return checkingUpdate.get();
    }

    public static ReadOnlyBooleanProperty checkingUpdateProperty() {
        return checkingUpdate.getReadOnlyProperty();
    }

    public static ReadOnlyObjectProperty<@Nullable Throwable> errorProperty() {
        return error.getReadOnlyProperty();
    }

    /// Check the installed signature before contacting the fixed stable endpoint.
    private static RemoteVersion checkUpdate() throws IOException, InterruptedException {
        if (!IntegrityChecker.DISABLE_SELF_INTEGRITY_CHECK && !IntegrityChecker.isSelfVerified()) {
            throw new SelfVerificationException();
        }

        return LauncherUpdates.fetch();
    }

    /// Only check the configured team stable channel for release builds.
    public static void requestCheckUpdate(UpdateChannel channel, boolean preview) {
        if (Metadata.HMCL_UPDATE_URL.isBlank() || !xin.yanyuge.launcher.Distribution.RELEASE
                || channel != UpdateChannel.STABLE || preview) {
            return;
        }
        Platform.runLater(() -> {
            if (isCheckingUpdate() || error.get() instanceof SelfVerificationException)
                return;

            if (!IntegrityChecker.DISABLE_SELF_INTEGRITY_CHECK && Boolean.FALSE.equals(IntegrityChecker.getSelfVerified())) {
                latestVersion.set(null);
                error.set(new SelfVerificationException());
                return;
            }

            checkingUpdate.set(true);

            thread(() -> {
                @Nullable RemoteVersion result = null;
                @Nullable Throwable t = null;
                try {
                    result = checkUpdate();
                    LOG.info("Latest version (" + channel + ", preview=" + preview + ") is " + result);
                } catch (Throwable e) {
                    t = e;
                    LOG.warning("Failed to check for update", e);
                }
                @Nullable Throwable throwable = t;

                @Nullable RemoteVersion finalResult = result;
                Platform.runLater(() -> {
                    if (throwable != null) {
                        latestVersion.set(null);
                        error.set(throwable);
                    } else {
                        error.set(null);
                        latestVersion.set(finalResult);
                    }
                    checkingUpdate.set(false);
                });
            }, "Update Checker", true);
        });
    }
}
