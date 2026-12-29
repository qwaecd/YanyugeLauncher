// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jetbrains.annotations.NotNullByDefault;
import xin.yanyuge.launcher.Distribution;

import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// Read-only routing hints. The owner of each transaction must check again under the instance lock.
@NotNullByDefault
record PackMarkers(boolean update, boolean publisher) {
    /// Probe only transaction markers. Do not read or create a subscription on the FX thread.
    static PackMarkers inspect(DefaultGameInstance instance) {
        return inspect(instance.getInstanceRoot().resolve(".hmcl/state/yanyuge-pack"));
    }

    /// Only development builds understand publisher-owned state in the instance metadata directory.
    static PackMarkers inspect(Path home) {
        // A read-only launch is safe only when pending work can be ruled out.
        return new PackMarkers(!Files.notExists(home.resolve("active"), NOFOLLOW_LINKS)
                || !Files.notExists(home.resolve("scratch"), NOFOLLOW_LINKS),
                Distribution.DEVELOPMENT && !Files.notExists(home.resolve("publisher.pending"), NOFOLLOW_LINKS));
    }

    /// Either owner can prevent immediate launch even if modpack.cfg is missing.
    boolean pending() {
        return update || publisher;
    }
}
