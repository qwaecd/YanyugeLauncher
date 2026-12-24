// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher;

import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;

import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Tracks one downloaded launcher across the old launcher, updater and restarted launcher.
@NotNullByDefault
public final class UpdateTemp {
    /// Child processes receive a random identifier and digest, never a deletion path.
    private static final String RECEIPT = "YANYUGE_UPDATE_TEMP";

    /// Only the original download task creates a new identifier.
    private final UUID id;

    /// The updater must match the digest checked by the original download.
    private final String digest;

    /// Private to this attempt even when several launchers share the OS temporary directory.
    private final Path file;

    /// Set only after exclusive creation; no cleanup on a name collision.
    private volatile boolean reserved;

    /// Only a task that actually starts reserves a file. Queued cancellation creates nothing.
    public UpdateTemp(String digest) {
        this(UUID.randomUUID(), digest);
    }

    /// Resolves only a generated basename directly under the process temporary directory.
    private UpdateTemp(UUID id, String digest) {
        this.id = id;
        this.digest = digest;
        file = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize()
                .resolve("yanyuge-update-" + id + ".jar");
    }

    /// Reserve the path immediately before the download task starts.
    public Path reserve() throws IOException {
        Files.createFile(file);
        reserved = true;
        return file;
    }

    /// The executor reports failure after nested downloads have stopped, including cancellation.
    public void track(Task<?> task) {
        task.onDone().register(event -> {
            if (event.isFailed() && reserved)
                discard();
        });
    }

    /// Destination for the launcher download.
    public Path file() {
        return file;
    }

    /// Limit inheritance to the two explicit update handoffs, excluding ordinary restarts.
    public static void pass(ProcessBuilder child, @Nullable UpdateTemp temp) {
        if (temp == null)
            child.environment().remove(RECEIPT);
        else
            child.environment().put(RECEIPT, temp.id + ":" + temp.digest);
    }

    /// Parse the process-local handoff without accepting filenames or directory components.
    static @Nullable UpdateTemp parse(@Nullable String receipt) {
        if (receipt == null || !receipt.matches("[0-9a-f-]{36}:[0-9a-f]{64}"))
            return null;
        try {
            return new UpdateTemp(UUID.fromString(receipt.substring(0, 36)), receipt.substring(37));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /// Only a matching temporary updater may pass ownership or schedule exit cleanup on failure.
    public static @Nullable UpdateTemp applying(Path self) {
        @Nullable UpdateTemp temp = parse(System.getenv(RECEIPT));
        if (temp == null || !temp.file.equals(self.toAbsolutePath().normalize()))
            return null;
        // Some systems keep the updater archive locked until the JVM has exited.
        temp.file.toFile().deleteOnExit();
        return temp;
    }

    /// Wait off the startup thread for the updater JVM to release its JAR on Windows.
    public static void afterRestart(Path installed) {
        @Nullable UpdateTemp temp = parse(System.getenv(RECEIPT));
        if (temp != null) {
            Thread cleaner = new Thread(() -> temp.removeAfterRestart(installed), "Launcher update cleanup");
            cleaner.setDaemon(true);
            cleaner.start();
        }
    }

    /// Never remove a different file, a link, or the currently running launcher.
    void removeAfterRestart(Path installed) {
        for (int attempt = 0; attempt < 40; attempt++) {
            try {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.isSameFile(file, installed)
                        || !digest.equals(DigestUtils.digestToString("SHA-256", file)))
                    return;
                Files.deleteIfExists(file);
                return;
            } catch (IOException e) {
                if (attempt == 39) {
                    LOG.warning("Failed to clean up the launcher update", e);
                    return;
                }
                try {
                    Thread.sleep(250);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /// Discard an untransferred download without masking the original task failure.
    private void discard() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            LOG.warning("Failed to discard the launcher update", e);
        }
    }
}
