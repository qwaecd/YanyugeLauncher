// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.download;

import org.jetbrains.annotations.NotNullByDefault;

import java.io.IOException;

/// Aggregates source failures for one verified entry without retaining URLs or provider exceptions.
@NotNullByDefault
public final class DownloadFailure extends IOException {
    /// The most specific cause across all mirrors, independent of their order.
    @NotNullByDefault
    public enum Kind {
        /// No usable declared source.
        UNAVAILABLE,
        /// At least one exact platform lookup failed.
        PLATFORM,
        /// Downloaded bytes failed integrity verification.
        CHECKSUM
    }

    /// Only the signed relative path may be shown.
    public final String path;
    /// Integrity failures take precedence over later platform errors.
    private Kind kind = Kind.UNAVAILABLE;

    /// Constructed only by the verified batch worker.
    DownloadFailure(String path) {
        super("Exhausted declared pack sources");
        this.path = path;
    }

    /// Preserve a checksum failure even if a later lookup also fails.
    void platform() {
        if (kind == Kind.UNAVAILABLE)
            kind = Kind.PLATFORM;
    }

    /// Record an integrity failure without retaining the transfer exception.
    void checksum() {
        kind = Kind.CHECKSUM;
    }

    /// Stable classification for callers.
    public Kind kind() {
        return kind;
    }
}
