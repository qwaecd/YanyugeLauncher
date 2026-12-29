// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.Entry;
import xin.yanyuge.launcher.modpack.publication.PackPublication;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/// Read-only comparison result. Stage all inputs before changing any path, including reuse sources.
/// Previous state and transaction identify the reviewed generation, including same-revision repairs.
/// The target publication and next state belong to the same future successful commit.
@NotNullByDefault
public record PackPlan(PackPublication installed, PackPublication target, @Unmodifiable List<Change> changes, State next,
                       @Nullable Loader loader, State previous, @Nullable UUID transaction) {
    /// Freeze the operation order independently of the planner.
    public PackPlan {
        changes = List.copyOf(changes);
    }

    /// The exact metadata observed before planning. A missing loader has no actual version.
    @NotNullByDefault
    public record Loader(Content before, @Nullable String actual) {
    }

    /// Rebuild a changed pin even if the pack contains no changed files.
    boolean changesLoader() {
        return loader != null && (!installed.manifest().game().equals(target.manifest().game())
                || !PackLoader.matches(target.manifest().game(), loader.actual()));
    }

    /// Only unexpected local changes require an explicit decision before replacing metadata.
    boolean needsConfirmation() {
        return loader != null && !PackLoader.matches(installed.manifest().game(), loader.actual());
    }

    /// Per-instance history. Disabled IDs are a fallback when the old optional file is missing.
    @NotNullByDefault
    public record State(@Unmodifiable Set<String> initialized, @Unmodifiable Set<String> disabledIds) {
        /// Take immutable copies of both sets.
        public State {
            initialized = Set.copyOf(initialized);
            disabledIds = Set.copyOf(disabledIds);
        }

        /// P4 installations seed initialization from their installed manifest.
        public static final State EMPTY = new State(Set.of(), Set.of());
    }

    /// Observed bytes, independent of the expected contents in either manifest.
    @NotNullByDefault
    public record Content(long size, String sha256) {
        /// Match both signed content constraints.
        boolean matches(Entry entry) {
            return size == entry.size() && sha256.equals(entry.sha256());
        }
    }

    /// One physical relative path. Absent before means create, absent target means remove.
    /// For writes, reuseFrom identifies a verified local staging input or is null for normal download.
    /// protect requires a permanent recovery copy independently of transaction rollback.
    @NotNullByDefault
    public record Change(String path, @Nullable Content before, @Nullable Entry target,
                         @Nullable String reuseFrom, boolean protect) {
    }
}
