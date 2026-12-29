// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.task.Task;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.modpack.download.PackDownloads;
import xin.yanyuge.launcher.modpack.subscription.PackJournal.Item;
import xin.yanyuge.launcher.modpack.publication.PackPublication;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static xin.yanyuge.launcher.modpack.subscription.PackStorage.*;

/// Worker-thread operations for one isolated instance. Call recover before planning or launching.
/// The caller supplies a live game-running guard and coordinates launch admission with the same lease.
@NotNullByDefault
public final class PackUpdate {
    /// An incomplete recovery must block launch even if the original update was cancelled.
    @NotNullByDefault
    public static final class RecoveryException extends IOException {
        /// Preserve the recovery failure and, when present, the original task failure.
        private RecoveryException(IOException failure, @Nullable Throwable original) {
            super("Server pack recovery required", failure);
            if (original != null)
                addSuppressed(original);
        }
    }

    /// Bound instance. Never follow a later user selection.
    private final DefaultGameInstance instance;

    /// Independent pack trust anchors.
    private final PackTrust trust;

    /// Must also cover an in-progress launch of the same instance.
    private final BooleanSupplier running;

    /// Controlled failure boundary for transaction tests.
    private final Checkpoint checkpoint;

    /// Steps are emitted after the corresponding filesystem change.
    @FunctionalInterface
    @NotNullByDefault
    interface Checkpoint {
        /// A negative index denotes a batch boundary.
        void reached(String step, int index) throws IOException;
    }

    /// Bind a transaction service without reading settings or accessing the network.
    public PackUpdate(DefaultGameInstance instance, PackTrust trust, BooleanSupplier running) {
        this(instance, trust, running, (step, index) -> {});
    }

    /// Allow interruptions at otherwise unobservable filesystem boundaries.
    PackUpdate(DefaultGameInstance instance, PackTrust trust, BooleanSupplier running, Checkpoint checkpoint) {
        this.instance = instance;
        this.trust = trust;
        this.running = running;
        this.checkpoint = checkpoint;
    }

    /// Keep this lease until the launched game exits. A pending transaction requires separate recovery first.
    public AutoCloseable acquireGameLease() throws IOException {
        return gameLease(instance);
    }

    /// Launch admission also works without a configured key when checks are disabled.
    static PackStorage gameLease(DefaultGameInstance instance) throws IOException {
        var lease = new PackStorage(instance);
        try {
            PackAuthoring.checkSync(lease);
            if (!Files.notExists(lease.home.resolve("active"), NOFOLLOW_LINKS))
                throw new IOException("Unfinished pack update");
            return lease;
        } catch (IOException | RuntimeException failure) {
            lease.close();
            throw failure;
        }
    }

    /// Reject an update or restore while the caller reports an active game.
    private void checkIdle() throws IOException {
        if (running.getAsBoolean())
            throw new PackFailure(PackFailure.Kind.BUSY, "Pack instance running");
    }

    /// Complete a previous attempt without any remote calls, planning or general integrity checks.
    public void recover() throws IOException {
        Path root = PackPlanner.checkedRoot(instance);
        Path home = resolve(root, ".hmcl/state/yanyuge-pack/instance.lock", false).getParent();
        if (Files.notExists(home.resolve("active"), NOFOLLOW_LINKS)
                && Files.notExists(home.resolve("scratch"), NOFOLLOW_LINKS))
            return;
        checkIdle();
        try (var storage = new PackStorage(instance)) {
            checkIdle();
            PackGame.checkIdle(storage);
            PackAuthoring.checkSync(storage);
            PackJournal.recover(storage, instance, trust, checkpoint);
        }
    }

    /// Use persisted history, defaulting to P4 semantics for a legacy subscription.
    public PackPlan plan(PackPublication target) throws IOException {
        PackPlanner.checkedRoot(instance);
        var installed = new PackSubscriptions(instance, trust).read().orElseThrow(
                () -> new IOException("No installed server pack"));
        return PackPlanner.plan(instance, trust, target, installed);
    }

    /// A single-use HMCL task. The lock covers re-planning, all downloads, commit and rollback.
    public Task<@Nullable Void> apply(DefaultDependencyManager manager, PackPlan plan) {
        if (plan.needsConfirmation())
            throw new IllegalStateException("Local loader change requires confirmation");
        return applyApproved(manager, plan);
    }

    /// Apply the exact plan approved by the player or accepted by the normal automatic policy.
    Task<@Nullable Void> applyApproved(DefaultDependencyManager manager, PackPlan plan) {
        manager.validateGameInstance(instance);
        var attempt = new Attempt(plan);
        return Task.composeAsync(() -> attempt.start(manager)).handle((ignored, error) -> {
            try {
                attempt.finish(error);
            } catch (IOException failure) {
                throw new RecoveryException(failure, error);
            }
            if (error instanceof Error fatal)
                throw fatal;
            if (error instanceof Exception failure)
                throw failure;
            return null;
        });
    }

    /// Per-execution resources retained across HMCL worker changes.
    @NotNullByDefault
    private final class Attempt {
        /// Requested plan, re-derived locally before use.
        private final PackPlan requested;

        /// Acquired inside the task, so a never-started task cannot leak a lease.
        private volatile @Nullable PackStorage lease;

        /// Do not touch another attempt's journal when a running game prevented admission.
        private volatile boolean admitted;

        /// Bind the expected operations.
        Attempt(PackPlan requested) {
            this.requested = requested;
        }

        /// Re-plan under the lease and stage all writes using the existing HMCL download graph.
        Task<@Nullable Void> start(DefaultDependencyManager manager) throws IOException {
            checkIdle();
            var storage = new PackStorage(instance);
            lease = storage;
            checkIdle();
            PackGame.checkIdle(storage);
            PackAuthoring.checkSync(storage);
            if (PackAuthoring.active(instance, requested.installed()))
                throw new PackFailure(PackFailure.Kind.EDITING, "Instance is being edited");
            admitted = true;
            try {
                PackJournal.recover(storage, instance, trust, checkpoint);
            } catch (IOException failure) {
                throw new RecoveryException(failure, null);
            }
            if (!requested.equals(plan(requested.target())))
                throw new PackFailure(PackFailure.Kind.STALE, "Stale pack plan");
            if (!requested.changesLoader() && requested.changes().isEmpty() && requested.installed().equals(requested.target())
                    && requested.previous().equals(requested.next()))
                return Task.completed(null);
            var original = Objects.requireNonNull(content(storage.root.resolve("modpack.cfg")));
            var journal = PackJournal.create(requested, original);
            Path scratch = Files.createDirectory(storage.home.resolve("scratch"));
            checkpoint.reached("prepared", -1);
            var downloads = new PackDownloads(manager.getDownloadProvider(), manager.getCacheRepository(), trust, requested.target());
            var tasks = new ArrayList<Task<Path>>();
            for (int i = 0; i < requested.changes().size(); i++) {
                var change = requested.changes().get(i);
                if (change.target() == null)
                    continue;
                int index = i;
                @Nullable Path reuse = change.reuseFrom() == null ? null : resolve(storage.root, change.reuseFrom(), false);
                tasks.add(downloads.stage(change.target(), scratch, reuse).thenApplyAsync(source -> {
                    Path staged = storage.metadata("scratch/new-" + index, false);
                    Files.move(source, staged);
                    require(staged, journal.items().get(index).after());
                    checkpoint.reached("staged", index);
                    return staged;
                }));
            }
            return Task.allOf(tasks).thenComposeAsync(() -> {
                if (!requested.changesLoader())
                    return new ApplyFiles(storage, journal, requested);
                var before = Objects.requireNonNull(requested.loader()).before();
                var target = requested.target().manifest().game();
                return PackLoader.prepare(manager, instance, target)
                        .thenComposeAsync(prepared -> {
                            var metadata = PackMetadata.stage(storage, instance, before, prepared);
                            checkpoint.reached("loader-staged", -1);
                            return new ApplyFiles(storage, journal.withMetadata(metadata), requested);
                        });
            });
        }

        /// An ordinary failure rolls back immediately. A fatal error leaves the journal for restart.
        void finish(@Nullable Throwable error) throws IOException {
            @Nullable PackStorage storage = lease;
            if (storage == null)
                return;
            try (storage) {
                if (admitted && !(error instanceof Error) && !(error instanceof RecoveryException)) {
                    checkIdle();
                    PackJournal.recover(storage, instance, trust, checkpoint);
                }
            }
        }
    }

    /// Serialized live writes with cancellation checks between individual moves.
    @NotNullByDefault
    private final class ApplyFiles extends Task<@Nullable Void> {
        /// Locked transaction area.
        private final PackStorage storage;

        /// Durable undo information.
        private final PackJournal journal;

        /// Exact verified publication and local state to commit.
        private final PackPlan requested;

        /// Construct only after all staged inputs have been verified.
        ApplyFiles(PackStorage storage, PackJournal journal, PackPlan requested) {
            this.storage = storage;
            this.journal = journal;
            this.requested = requested;
        }

        /// Stop before any subsequent live mutation.
        private void check() throws IOException {
            if (isCancelled())
                throw new CancellationException();
            checkIdle();
            storage.checkHome();
        }

        /// Prepare recovery metadata, apply changes, validate all results and publish once.
        @Override
        public void execute() throws IOException {
            check();
            if (!requested.equals(plan(requested.target())))
                throw new PackFailure(PackFailure.Kind.STALE, "Pack changed during download");
            Path config = storage.root.resolve("modpack.cfg");
            require(config, journal.original());
            new PackSubscriptions(storage.metadata("scratch/next.cfg", false), trust)
                    .saveInstalled(requested.target(), journal.id(), requested.next());
            journal.activate(storage);
            checkpoint.reached("active", -1);
            for (int i = 0; i < journal.items().size(); i++) {
                applyOne(i, journal.items().get(i));
                updateProgress(i + 1, journal.items().size());
            }
            for (Item item : journal.items()) {
                check();
                require(resolve(storage.root, item.path(), false), item.after());
            }
            if (journal.metadata() != null) {
                check();
                journal.metadata().apply(storage, instance);
                checkpoint.reached("loader-placed", -1);
            }
            checkpoint.reached("verified", -1);
            check();
            require(config, journal.original());
            if (journal.metadata() != null)
                journal.metadata().verify(storage, instance, requested.target().manifest().game());
            else if (requested.loader() != null && !requested.loader().equals(
                    PackMetadata.inspect(instance, requested.target().manifest().game())))
                throw new PackFailure(PackFailure.Kind.LOADER, "Stale instance manifest");
            new PackSubscriptions(instance, trust).saveInstalled(requested.target(), journal.id(), requested.next());
            checkpoint.reached("committed", -1);
        }

        /// Never replace in place. A moved original remains recoverable until the commit decision.
        private void applyOne(int index, Item item) throws IOException {
            check();
            Path live = resolve(storage.root, item.path(), true);
            require(live, item.before());
            if (item.before() != null) {
                Path backup = storage.metadata("active/" + item.backup(index), true);
                Files.move(live, backup);
                require(backup, item.before());
                checkpoint.reached("backed-up", index);
            }
            if (item.after() != null) {
                check();
                Path staged = storage.metadata("active/new-" + index, false);
                require(staged, item.after());
                Files.move(staged, resolve(storage.root, item.path(), false));
                checkpoint.reached("placed", index);
            }
        }
    }
}
