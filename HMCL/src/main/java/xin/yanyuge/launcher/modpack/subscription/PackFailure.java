// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

/// Stable failure categories. Only path conflicts carry a signed relative path for display.
@NotNullByDefault
final class PackFailure extends IOException {
    /// Conditions understood by the launcher independently of diagnostic text.
    @NotNullByDefault
    enum Kind {
        /// Invalid signed manifest.
        FORMAT,
        /// Invalid server pack signature.
        SIGNATURE,
        /// Pack instance running.
        BUSY,
        /// Stale pack plan.
        STALE,
        /// Instance is being edited.
        EDITING,
        /// Unfinished publisher sync.
        SYNC,
        /// Invalid authoring marker.
        MARKER,
        /// Server pack component change unsupported.
        COMPONENT,
        /// Server pack loader unavailable.
        UNAVAILABLE,
        /// Server pack loader mismatch.
        LOADER,
        /// Server pack revision rollback.
        REVISION,
        /// Server pack subscription mismatch.
        BINDING,
        /// Server pack path conflict.
        CONFLICT
    }

    /// Branch on this value even if the underlying diagnostic changes.
    final Kind kind;
    /// Empty for all failures except a conflict in the signed file set.
    final String path;

    /// The message and underlying cause are never rendered directly.
    PackFailure(Kind kind, String diagnostic, @Nullable Throwable cause) {
        super(diagnostic, cause);
        this.kind = kind;
        this.path = "";
    }

    /// A failure without an underlying exception.
    PackFailure(Kind kind, String diagnostic) {
        this(kind, diagnostic, null);
    }

    /// Only the planner supplies a validated path or its disabled alias.
    PackFailure(String path) {
        super("Server pack path conflict: " + path);
        kind = Kind.CONFLICT;
        this.path = path;
    }
}
