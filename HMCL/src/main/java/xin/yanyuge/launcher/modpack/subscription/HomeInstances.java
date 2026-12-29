// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.game.DefaultGameRepositorySnapshot;
import org.jetbrains.annotations.NotNullByDefault;

/// One repository snapshot as seen by the home page, without names, IDs or paths.
/// Hidden instances remain registered and reserve their names during installation.
@NotNullByDefault
public record HomeInstances(boolean loaded, int total, int visible) {
    /// Match HMCLGameRepository.getDisplayInstances without sorting or resolving game versions.
    public static HomeInstances from(DefaultGameRepositorySnapshot snapshot) {
        int visible = 0;
        for (var instance : snapshot.getInstances()) {
            if (!instance.getManifest().isHidden())
                visible++;
        }
        return new HomeInstances(snapshot.getRepository().isLoaded(), snapshot.getInstanceCount(), visible);
    }

    /// Only consult this after checking for an existing selection, including a hidden selection.
    public boolean offersInstall() {
        return loaded && visible == 0;
    }
}
