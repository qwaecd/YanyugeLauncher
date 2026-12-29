// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Transfers launch admission to a process marker before HMCL can exit in CLOSE mode.
/// Markers contain no command line, user identity or authentication data.
@NotNullByDefault
final class PackGame {
    /// Exclusive until the process has started or the HMCL launch pipeline has failed.
    private @Nullable PackStorage lease;

    /// Covers the local handoff. Other launchers are excluded by the lease and persistent markers.
    synchronized boolean launching() {
        return lease != null;
    }

    /// Reserve an isolated instance before handing control to HMCL.
    synchronized void reserve(DefaultGameInstance instance) throws IOException {
        lease = PackUpdate.gameLease(instance);
    }

    /// Record the native child before a cancelled executor can skip its next continuation.
    synchronized void started(ProcessHandle process) {
        @Nullable PackStorage storage = lease;
        if (storage == null)
            return;
        try {
            storage.checkHome();
            String name = "game-" + process.pid() + "-" + startedAt(process);
            Path marker = storage.home.resolve(name);
            Files.createFile(marker);
            process.onExit().thenRun(() -> {
                try {
                    storage.checkHome();
                    Files.deleteIfExists(marker);
                } catch (IOException e) {
                    LOG.warning("Stale server pack game marker");
                }
            });
            release();
        } catch (IOException | RuntimeException failure) {
            // Even when a marker cannot be persisted, retain exclusion while this launcher is alive.
            lease = null;
            LOG.warning("Could not persist server pack process marker");
            process.onExit().thenRun(() -> close(storage));
        }
    }

    /// A start instant prevents stale PIDs from matching an unrelated later process.
    private static long startedAt(ProcessHandle process) {
        return process.info().startInstant().map(Instant::toEpochMilli).orElse(0L);
    }

    /// Called under the update lock. Never inspect unrelated process arguments.
    static void checkIdle(PackStorage storage) throws IOException {
        storage.checkHome();
        try (var markers = Files.newDirectoryStream(storage.home, "game-*-*")) {
            for (Path marker : markers) {
                String name = marker.getFileName().toString();
                if (!name.matches("game-[1-9][0-9]{0,17}-[0-9]{1,18}"))
                    continue;
                int split = name.lastIndexOf('-');
                long pid = Long.parseLong(name.substring(5, split));
                long expected = Long.parseLong(name.substring(split + 1));
                @Nullable ProcessHandle process = ProcessHandle.of(pid).orElse(null);
                if (process != null && process.isAlive()) {
                    long actual = startedAt(process);
                    if (expected == 0 || actual == 0 || expected == actual)
                        throw new PackFailure(PackFailure.Kind.BUSY, "Pack instance running");
                }
                if (Files.isRegularFile(marker, NOFOLLOW_LINKS))
                    Files.deleteIfExists(marker);
            }
        }
    }

    /// No-op once the process owns the lifetime marker.
    synchronized void release() {
        if (lease != null) {
            close(lease);
            lease = null;
        }
    }

    /// A failed close must not re-enter the game launch flow.
    private static void close(PackStorage storage) {
        try {
            storage.close();
        } catch (IOException e) {
            LOG.warning("Failed to release server pack lease");
        }
    }
}
