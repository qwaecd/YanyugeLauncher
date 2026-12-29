// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.download.VersionMismatchException;
import org.jackhuang.hmcl.download.optifine.OptiFineInstallTask;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.game.GameComponentType;
import org.jackhuang.hmcl.game.GameInstance;
import org.jackhuang.hmcl.game.GameInstanceManifest;
import org.jackhuang.hmcl.game.HMCLGameInstance;
import org.jackhuang.hmcl.task.Schedulers;
import org.jackhuang.hmcl.task.Task;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static xin.yanyuge.launcher.Distribution.text;

/// Manual component edits only. A server pack owns Minecraft and its loader even when launch checks are off.
@NotNullByDefault
public enum PackComponentAccess {
    /// Ordinary instances and other modpack providers retain HMCL's own permissions.
    PLAYER,
    /// A recognizable subscription protects the component selection.
    SERVER,
    /// An unfinished transaction or a failed check must not let another edit rewrite the same instance JSON.
    READ_ONLY;

    /// Raised before a forbidden manual installer or removal can change the instance.
    @NotNullByDefault
    public static final class LockedException extends IOException {
        /// Local permission state, with no instance identifiers or paths.
        private final PackComponentAccess access;

        /// Keep the reason until the FX thread can display it.
        private LockedException(PackComponentAccess access) {
            this.access = access;
        }

        /// Localized reason for rejecting this manual operation.
        public String notice() {
            return access.notice();
        }
    }

    /// Recognition is sufficient to restrict editing. Never trust values from an unsigned local record.
    public static PackComponentAccess read(GameInstance instance) {
        if (instance instanceof DefaultGameInstance desktop && PackMarkers.inspect(desktop).pending())
            return READ_ONLY;
        return PackSubscriptions.recognizes(instance.getModpackConfigurationFile()) ? SERVER : PLAYER;
    }

    /// Keep potentially large local configuration reads off the FX thread. Only publish editable rows after recognition.
    public static void load(HMCLGameInstance instance, Consumer<PackComponentAccess> display) {
        if (!instance.isModpack() && !PackMarkers.inspect(instance).pending()) {
            display.accept(PLAYER);
            return;
        }
        CompletableFuture.supplyAsync(() -> read(instance), Schedulers.io())
                .whenCompleteAsync((@Nullable PackComponentAccess access, @Nullable Throwable error) ->
                        display.accept(error == null && access != null ? access : READ_ONLY), Schedulers.javafx());
    }

    /// The Minecraft update wizard can also remove the current loader or select a different one.
    public boolean protects(GameComponentType type) {
        return this == READ_ONLY || this == SERVER && (type == GameComponentType.GAME || type.isModLoader());
    }

    /// Recheck every edit in the wizard, including secondary changes, against the current repository instance.
    public void check(GameComponentType type) throws LockedException {
        if (protects(type))
            throw new LockedException(this);
    }

    /// Explain the locked rows and the local installer restriction without exposing any local paths.
    public String notice() {
        if (this == READ_ONLY)
            return text("实例组件暂时只读，请在更新或恢复完成后刷新。", "Components are read only. Refresh after updating or recovering the pack.");
        return text("Minecraft 和加载器由服务器整合包管理。离线安装仅支持 OptiFine。",
                "The server pack manages Minecraft and its loader. Only OptiFine can be installed offline.");
    }

    /// HMCL's general offline installer also runs loader processors. Dispatch directly to its only non-loader
    /// installer for managed instances, so even a renamed or dropped loader JAR cannot start those processors.
    public static Task<GameInstanceManifest> installLocal(DefaultDependencyManager manager, GameInstance instance, Path file)
            throws LockedException, VersionMismatchException {
        var access = read(instance);
        if (access == PLAYER)
            return manager.installComponentLocalAsync(instance, file);

        access.check(GameComponentType.OPTIFINE);
        manager.validateGameInstance(instance);
        var manifest = instance.getManifest();
        if (!manifest.isModifiable())
            throw new LockedException(READ_ONLY);
        String version = instance.getVersion().toString();
        try {
            return OptiFineInstallTask.install(manager, manifest, version, file)
                    .thenApplyAsync(patch -> manifest.withBaseGamePatch(version).addPatch(patch).reconstructByPatches());
        } catch (IOException unsupported) {
            throw new LockedException(access);
        }
    }
}
