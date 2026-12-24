// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.addon.mod.LocalModFile;
import org.jackhuang.hmcl.addon.mod.ModLoaderType;
import org.jetbrains.annotations.NotNullByDefault;
import xin.yanyuge.launcher.modpack.manifest.PackManifest;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.Kind;

import java.nio.file.Path;

import static org.jackhuang.hmcl.addon.LocalAddonManager.DISABLED_EXTENSION;

/// Additional restrictions for a single HMCL mod. An allowed action still follows ordinary HMCL rules.
@NotNullByDefault
public enum PackModPolicy {
    /// No additional restriction for a player file.
    PLAYER,
    /// May be enabled or disabled but cannot be independently replaced.
    OPTIONAL,
    /// Must remain enabled and managed by the pack.
    REQUIRED;

    /// Classify the concrete file using HMCL metadata. Never claim an extra file by ID alone.
    public static PackModPolicy resolve(PackManifest pack, Path root, LocalModFile file) {
        // HMCL substitutes the filename stem when no metadata reader recognized the archive.
        if (file.getModLoaderType() == ModLoaderType.UNKNOWN)
            return PLAYER;
        Path path = file.getFile().toAbsolutePath().normalize();
        Path base = root.toAbsolutePath().normalize();
        if (!path.startsWith(base))
            return PLAYER;
        return resolve(pack, base.relativize(path).toString().replace('\\', '/'), file.getId());
    }

    /// Each ID in the signed entry shares the policy of its archive.
    static PackModPolicy resolve(PackManifest pack, String path, String id) {
        for (var entry : pack.files()) {
            if (entry.kind() == Kind.MOD && entry.modIds().contains(id)
                    && (path.equals(entry.path()) || path.equals(entry.path() + DISABLED_EXTENSION)))
                return entry.required() ? REQUIRED : OPTIONAL;
        }
        return PLAYER;
    }

    /// Enabling, viewing details and opening the file location are unrestricted for all three groups.
    /// Only optional and player files may be disabled.
    public boolean canDisable() {
        return this != REQUIRED;
    }

    /// Removal, individual updates and version switches are reserved for player files.
    public boolean canRemoveOrReplace() {
        return this == PLAYER;
    }
}
