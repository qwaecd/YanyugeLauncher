// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.modpack.publication.PackPublication;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Path;

import static xin.yanyuge.launcher.Distribution.text;

/// Launch-only lease acquisition and fallback eligibility after an update error.
@NotNullByDefault
final class PackAdmission {
    /// The caller owns the game lease throughout startup.
    private PackAdmission() {
    }

    /// Acquire the game lease only when handing a launch back to HMCL.
    static DefaultGameInstance admit(PackGame game, DefaultGameInstance instance, boolean enabled,
                                     @Nullable PackPublication expected) throws IOException {
        try {
            game.reserve(instance);
        } catch (AccessDeniedException e) {
            // Preserve launch access on read-only installations without bypassing unfinished work.
            if (enabled || PackMarkers.inspect(instance).pending())
                throw e;
        }
        // Another launcher can finish a transaction while the failure dialog is open.
        // Reload only the instance snapshot on unchecked launches, without fetching or repairing anything.
        instance = PackMetadata.current(instance);
        if (expected != null) {
            var target = expected.manifest().game();
            if (PackLoader.supported(target.loader()) && !PackLoader.matches(target, PackLoader.installed(instance, target)))
                throw new PackFailure(PackFailure.Kind.LOADER, "Server pack loader mismatch");
        }
        return instance;
    }

    /// Do not offer an old launch if its signed loader pin or required files are missing.
    static @Nullable String unusable(DefaultGameInstance instance, @Nullable PackPublication local) {
        if (local == null)
            return null;
        try {
            Path root = PackPlanner.checkedRoot(instance);
            var baseline = local.manifest().game();
            if (PackLoader.supported(baseline.loader())) {
                instance = PackMetadata.current(instance);
                if (!PackLoader.matches(baseline, PackLoader.installed(instance, baseline)))
                    return baseline.loader().getPatchId() + " " + baseline.loaderVersion();
            }
            for (var entry : local.manifest().files()) {
                if (!entry.required())
                    continue;
                @Nullable PackPlan.Content bytes = PackStorage.content(PackStorage.resolve(root, entry.path(), false));
                if (bytes == null || !bytes.matches(entry))
                    return entry.path();
            }
            return null;
        } catch (IOException e) {
            return text("实例目录", "Instance directory");
        }
    }
}
