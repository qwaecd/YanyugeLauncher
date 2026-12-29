// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.addon.LocalAddonManager;
import org.jackhuang.hmcl.addon.mod.LocalModFile;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import xin.yanyuge.launcher.modpack.manifest.PackManifest;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

import static xin.yanyuge.launcher.Distribution.text;

/// Permissions for one completed HMCL mod scan. Never consult launch settings or a remote service.
@NotNullByDefault
public final class PackModAccess {
    /// Row and toolbar operations share these checks.
    @NotNullByDefault
    public enum Action {
        /// Restore a disabled file.
        ENABLE,
        /// Rename an active file to its disabled alias.
        DISABLE,
        /// Delete, update independently or switch versions.
        REMOVE_OR_REPLACE
    }

    /// An unverified server subscription cannot identify which files may be modified.
    public static final PackModAccess READ_ONLY = new PackModAccess(Map.of(), Set.of());

    /// LocalModFile equality uses the filename stem. Only the exact scanned object owns its permission.
    private final @Unmodifiable Map<LocalModFile, PackModPolicy> policies;
    /// Both aliases of each identified managed file are protected against overwriting via other rows.
    private final @Unmodifiable Set<Path> protectedPaths;

    /// Adopt the private scan results without losing identity-based lookup.
    private PackModAccess(Map<LocalModFile, PackModPolicy> policies, Set<Path> protectedPaths) {
        this.policies = Collections.unmodifiableMap(policies);
        this.protectedPaths = Set.copyOf(protectedPaths);
    }

    /// Callers without a workspace use only the built-in keys.
    public static PackModAccess load(DefaultGameInstance instance, Collection<LocalModFile> files) {
        return load(instance, files, PackSettings.DEFAULT);
    }

    /// Reuse the immutable workspace snapshot from the FX thread without reading UI properties on the worker.
    public static PackModAccess load(DefaultGameInstance instance, Collection<LocalModFile> files, PackSettings settings) {
        return load(instance, files, settings, null);
    }

    /// Supply isolated trust directly in fixtures.
    static PackModAccess load(DefaultGameInstance instance, Collection<LocalModFile> files, PackTrust trust) {
        return load(instance, files, PackSettings.DEFAULT, trust);
    }

    /// On the scan worker, verify the installed publication once and only for this provider.
    private static PackModAccess load(DefaultGameInstance instance, Collection<LocalModFile> files,
                                      PackSettings settings, @Nullable PackTrust trust) {
        @Nullable PackManifest manifest = null;
        if (PackMarkers.inspect(instance).publisher())
            return READ_ONLY;
        if (PackSubscriptions.recognizes(instance.getModpackConfigurationFile())) {
            try {
                PackPlanner.checkedRoot(instance);
                var installed = new PackSubscriptions(instance, trust == null ? PackTrust.installed(settings) : trust)
                        .load().orElseThrow(IOException::new);
                if (!PackAuthoring.active(instance, installed))
                    manifest = installed.manifest();
            } catch (IOException | java.security.GeneralSecurityException e) {
                return READ_ONLY;
            }
        }

        var policies = new IdentityHashMap<LocalModFile, PackModPolicy>();
        var paths = new HashSet<Path>();
        for (LocalModFile file : files) {
            var policy = manifest == null ? PackModPolicy.PLAYER
                    : PackModPolicy.resolve(manifest, instance.getInstanceRoot(), file);
            policies.put(file, policy);
            if (policy != PackModPolicy.PLAYER) {
                Path path = file.getFile().toAbsolutePath().normalize();
                String name = LocalAddonManager.getLocalAddonName(path);
                paths.add(path.resolveSibling(name));
                paths.add(path.resolveSibling(name + LocalAddonManager.DISABLED_EXTENSION));
            }
        }
        return new PackModAccess(policies, paths);
    }

    /// Null means the ordinary player row needs no extra tag.
    public @Nullable String label(LocalModFile file) {
        @Nullable PackModPolicy policy = policies.get(file);
        if (policy == null)
            return text("订阅未验证 · 只读", "Unverified pack · Read only");
        return switch (policy) {
            case REQUIRED -> text("服务器必需", "Server required");
            case OPTIONAL -> text("服务器可选", "Server optional");
            case PLAYER -> null;
        };
    }

    /// An unknown row belongs to a previous scan or an unverified subscription.
    public boolean allows(LocalModFile file, Action action) {
        @Nullable PackModPolicy policy = policies.get(file);
        if (policy == null)
            return false;
        return switch (action) {
            case ENABLE -> true;
            case DISABLE -> policy.canDisable();
            case REMOVE_OR_REPLACE -> policy.canRemoveOrReplace();
        };
    }

    /// Explain the current switch restriction without treating a read-only scan as a required mod.
    public @Nullable String toggleLockReason(LocalModFile file) {
        if (allows(file, file.isActive() ? Action.DISABLE : Action.ENABLE))
            return null;
        if (this == READ_ONLY)
            return notice();
        if (!policies.containsKey(file))
            return text("模组列表已变更，请刷新后重试。", "The mod list has changed. Refresh it and try again.");
        return text("此模组已被服务器锁定，无法关闭。", "This mod is locked by the server and cannot be disabled.");
    }

    /// Preserve selection order and never mutate a live JavaFX selection during traversal.
    public @Unmodifiable List<LocalModFile> eligible(Collection<LocalModFile> files, Action action) {
        return files.stream().filter(file -> allows(file, action)).toList();
    }

    /// File imports can replace an existing archive even without selecting it in the list.
    public boolean canWrite(Path target) {
        return this != READ_ONLY && !protectedPaths.contains(target.toAbsolutePath().normalize());
    }

    /// HMCL restores an old version to its enabled path before applying the previous active state.
    public boolean canRollback(LocalModFile current, LocalModFile backup) {
        return allows(current, Action.REMOVE_OR_REPLACE)
                && canWrite(backup.getFile().resolveSibling(LocalAddonManager.getLocalAddonName(backup.getFile())));
    }

    /// Explain partial selection and unavailable permissions without exposing subscription data.
    public String notice() {
        return this == READ_ONLY
                ? text("无法验证服务器订阅，Mod 列表暂时只读。", "Cannot verify the server pack. Mods are read only.")
                : text("已跳过不允许此操作的服务器 Mod。", "Skipped server mods protected from this action.");
    }
}
