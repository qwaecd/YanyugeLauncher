// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.task.Task;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.modpack.publication.PackPublication;

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;

/// One worker attempt to recover, check and optionally apply a signed update.
@NotNullByDefault
final class PackInspection {
    /// Immutable handoff from one check. Only a reviewed plan can be presented for confirmation.
    @NotNullByDefault
    sealed interface Outcome {
    }

    /// An unchecked launch or an applied update.
    @NotNullByDefault
    record Complete(@Nullable PackPlan applied) implements Outcome {
    }

    /// The signed plan has not been applied.
    @NotNullByDefault
    record Review(PackPlan plan) implements Outcome {
    }

    /// Read-only team version in authoring mode.
    @NotNullByDefault
    record Editing(PackPublication target) implements Outcome {
    }

    /// The stage determines the fallback message when a failure has no more specific category.
    @NotNullByDefault
    enum Stage {
        /// Recover an interrupted launcher transaction.
        RECOVERY,
        /// Check the local binding and keys.
        SUBSCRIPTION,
        /// Fetch and verify the signed release.
        FETCH,
        /// Compare the current files and components.
        COMPARE,
        /// Apply a change to the loader as well as pack files.
        LOADER,
        /// Apply file changes.
        APPLY,
        /// Reserve the instance before handing it back to HMCL.
        ADMISSION
    }

    /// A failed stage and its local context, before deciding whether an old launch is possible.
    @NotNullByDefault
    record Failure(Throwable error, boolean blocked, Stage stage, @Nullable PackPublication local,
                   @Nullable PackPublication remote) implements Outcome {
    }

    /// Same repository and ID throughout, refreshed after a metadata replacement or recovery.
    DefaultGameInstance instance;
    /// Repository-specific dependencies.
    private final DefaultDependencyManager manager;
    /// Deferred so an ordinary or unchecked launch does not require production keys.
    private final Callable<PackTrust> keys;
    /// Only query launch activity. The caller owns the process lease.
    private final BooleanSupplier launching;
    /// True only between detecting pending work and completing recovery, or while checking editing mode.
    private boolean blocked;
    /// Current operation, independent of UI language.
    private Stage stage = Stage.RECOVERY;
    /// Last trusted local display version.
    private @Nullable PackPublication local;
    /// Last trusted target display version.
    private @Nullable PackPublication remote;
    /// No disk or network access at construction.
    PackInspection(DefaultGameInstance instance, DefaultDependencyManager manager,
                   Callable<PackTrust> keys, BooleanSupplier launching) {
        this.instance = instance;
        this.manager = manager;
        this.keys = keys;
        this.launching = launching;
    }

    /// Always create a fresh inspection per attempt so no failure details leak into a retry.
    Task<Outcome> inspect(boolean enabled, boolean manual, @Nullable PackPlan approved) {
        return Task.composeAsync(() -> prepare(enabled, manual, approved)).handleAsync((result, error) ->
                error == null ? Objects.requireNonNull(result) : new Failure(error, blocked, stage, local, remote));
    }

    /// Recovery precedes the preference gate. Publisher transactions are never recovered by the launcher.
    private Task<Outcome> prepare(boolean enabled, boolean manual, @Nullable PackPlan approved) throws Exception {
        var markers = PackMarkers.inspect(instance);
        if (markers.publisher()) {
            blocked = true;
            throw new PackFailure(PackFailure.Kind.SYNC, "Unfinished publisher sync");
        }
        boolean recovery = markers.update();
        blocked = recovery;
        if (!recovery && !enabled)
            return Task.completed(new Complete(null));
        if (!recovery)
            stage = Stage.SUBSCRIPTION;
        PackTrust trust = keys.call();
        if (recovery) {
            new PackUpdate(instance, trust, launching).recover();
            instance = manager.getGameRepository().getInstance(instance.getId());
        }
        blocked = false;
        if (!enabled)
            return Task.completed(new Complete(null));
        stage = Stage.SUBSCRIPTION;
        PackPlanner.checkedRoot(instance);
        var record = new PackSubscriptions(instance, trust).read()
                .orElseThrow(() -> new IOException("Missing subscription"));
        var installed = record.publication();
        local = installed;
        blocked = PackAuthoring.eligible(installed);
        boolean editing = PackAuthoring.active(instance, installed);
        if (editing && !manual)
            return Task.completed(new Complete(null));
        if (editing && approved != null)
            throw new PackFailure(PackFailure.Kind.EDITING, "Instance is being edited");
        blocked = false;
        if (!editing && PackLoader.supported(installed.manifest().game().loader()))
            instance = PackMetadata.current(instance);
        stage = Stage.FETCH;
        PackPublication target = approved == null ? new PackClient(trust).check(installed) : approved.target();
        if (editing)
            return Task.completed(new Editing(target));
        remote = target;
        stage = Stage.COMPARE;
        var update = new PackUpdate(instance, trust, launching);
        PackPlan plan = approved == null ? PackPlanner.plan(instance, trust, target, record) : approved;
        if (approved == null && (manual || plan.needsConfirmation()))
            return Task.completed(new Review(plan));
        stage = plan.changesLoader() ? Stage.LOADER : Stage.APPLY;
        var apply = approved == null ? update.apply(manager, plan) : update.applyApproved(manager, plan);
        return apply.thenApplyAsync(ignored -> new Complete(plan));
    }
}
