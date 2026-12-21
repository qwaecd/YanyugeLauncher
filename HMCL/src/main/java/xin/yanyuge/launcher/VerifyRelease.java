// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher;

import org.jackhuang.hmcl.upgrade.IntegrityChecker;
import org.jackhuang.hmcl.util.io.JarUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

/// Validates the packaged release without starting JavaFX.
@NotNullByDefault
public final class VerifyRelease {
    /// Command line entry point only.
    private VerifyRelease() {
    }

    /// Exits unsuccessfully for unsigned archives and non-release builds.
    public static void main(String @Unmodifiable [] args) {
        if (!IntegrityChecker.isSelfVerified() || !"release".equals(JarUtils.getAttribute("yanyuge.build", ""))) {
            throw new IllegalStateException("Yanyuge release verification failed");
        }
    }
}
