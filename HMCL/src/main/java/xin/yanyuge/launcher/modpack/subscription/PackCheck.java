// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.setting.GameSettings;
import org.jackhuang.hmcl.task.Task;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;

import static xin.yanyuge.launcher.Distribution.text;

/// One launch or manual check. Never use a default subscription or the abnormal-exit flag for update decisions.
@NotNullByDefault
final class PackCheck {
    /// Keep a manual review independent of launch preferences and game admission.
    @NotNullByDefault
    private enum Mode {
        /// Recover pending work and continue to launch without remote checks.
        UNCHECKED,
        /// Check and apply before starting the game.
        AUTOMATIC,
        /// Review first and stop after the explicit update, without starting the game.
        MANUAL
    }

    /// The only possible continuations of a completed check.
    @NotNullByDefault
    enum Result {
        /// Hand off to HMCL exactly once.
        LAUNCH,
        /// Stop without displaying a failure.
        CANCEL,
        /// Require an explicit choice to continue with the previous installation.
        ASK,
        /// A manual update or local loader edit requires consent before installation.
        CONFIRM,
        /// Recovery or admission failed. A launch would be unsafe.
        REPAIR,
        /// A manual check has a final message and no further action.
        DONE,
        /// A manual check failed. The only possible retry is a fresh check.
        FAILED
    }

    /// Same repository and ID throughout, refreshed after a metadata replacement or recovery.
    private DefaultGameInstance instance;
    /// Exact signed plan presented to the player. Confirmation consumes it once.
    private @Nullable PackPlan approval;
    /// Repository-specific dependencies.
    private final DefaultDependencyManager manager;
    /// Deferred so an ordinary or unchecked launch does not require production keys.
    private final Callable<PackTrust> keys;
    /// Process lease owned by the surrounding launcher.
    private final PackGame game;
    /// Plain text for the decision dialog. Never include raw exceptions.
    private String message = "";

    /// No disk or network access at construction.
    PackCheck(DefaultGameInstance instance, DefaultDependencyManager manager, Callable<PackTrust> keys, PackGame game) {
        this.instance = instance;
        this.manager = manager;
        this.keys = keys;
        this.game = game;
    }

    /// Read the inherited value on FX. The first installation already consumed its publication.
    static boolean enabled(GameSettings.Effective settings, boolean justInstalled) {
        return !justInstalled && !settings.getInheritable(GameSettings::notCheckGameProperty);
    }

    /// Pending work takes precedence even if the subscription is missing or unreadable.
    boolean pending() {
        return PackMarkers.inspect(instance).pending();
    }

    /// Preserve ordinary and other-provider actions, even in an unprovisioned build.
    boolean managed() {
        return pending() || PackSubscriptions.recognizes(instance.getModpackConfigurationFile());
    }

    /// Recovery is independent. Continuing after an ordinary error enters admission directly.
    Task<Result> run(boolean enabled) {
        return run(enabled ? Mode.AUTOMATIC : Mode.UNCHECKED, null);
    }

    /// Resume the reviewed plan without fetching a different publication behind the dialog.
    Task<Result> confirm() {
        return run(Mode.AUTOMATIC, Objects.requireNonNull(approval));
    }

    /// Check the original binding once, or apply only the plan just shown to the player.
    Task<Result> manual(boolean confirmed) {
        return run(Mode.MANUAL, confirmed ? Objects.requireNonNull(approval) : null);
    }

    /// The admitted snapshot is used directly, without consulting the current UI selection.
    DefaultGameInstance instance() {
        return instance;
    }

    /// Consume approval before scheduling any work. The original signed plan is never replaced on confirmation.
    private Task<Result> run(Mode mode, @Nullable PackPlan approved) {
        approval = null;
        message = "";
        boolean enabled = mode != Mode.UNCHECKED;
        boolean manual = mode == Mode.MANUAL;
        var attempt = new PackInspection(instance, manager, keys, game::launching);
        return attempt.inspect(enabled, manual, approved).thenApplyAsync(outcome -> {
            instance = attempt.instance;
            if (outcome instanceof PackInspection.Failure failure)
                return failed(failure, manual);
            if (outcome instanceof PackInspection.Editing editing) {
                message = PackReview.editing(instance, editing.target());
                return Result.DONE;
            }
            if (outcome instanceof PackInspection.Review review) {
                var plan = review.plan();
                message = manual ? PackReview.describe(instance, plan) : PackMessages.repair(instance, plan);
                if (manual && plan.installed().equals(plan.target()) && plan.changes().isEmpty() && !plan.changesLoader())
                    return Result.DONE;
                approval = plan;
                return Result.CONFIRM;
            }
            @Nullable PackPlan applied = ((PackInspection.Complete) outcome).applied();
            if (manual) {
                message = PackReview.updated(manager, instance, Objects.requireNonNull(applied));
                return Result.DONE;
            }
            try {
                instance = PackAdmission.admit(game, instance, enabled, applied == null ? null : applied.target());
                return Result.LAUNCH;
            } catch (IOException | RuntimeException error) {
                return failed(new PackInspection.Failure(error, true,
                        PackInspection.Stage.ADMISSION, null, null), false);
            }
        });
    }

    /// Only a launch with a usable previous installation can offer a continuation.
    private Result failed(PackInspection.Failure failure, boolean manual) {
        var error = failure.error();
        if (!manual)
            game.release();
        if (error instanceof CancellationException || error instanceof InterruptedException)
            return Result.CANCEL;
        message = PackMessages.failure(instance, failure);
        if (manual)
            return Result.FAILED;
        boolean unsafe = failure.blocked() || error instanceof PackUpdate.RecoveryException
                || error instanceof PackFailure pack && pack.kind == PackFailure.Kind.SYNC;
        @Nullable String missing = unsafe ? null : PackAdmission.unusable(instance, failure.local());
        if (missing != null)
            message += "\n" + text("必需组件或文件不可用 ", "Required component or file unavailable ") + missing;
        return unsafe || missing != null ? Result.REPAIR : Result.ASK;
    }

    /// Plain text for the latest result or decision.
    String message() {
        return message;
    }
}
