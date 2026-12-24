// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher;

import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.task.TaskExecutor;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// Checks ownership of synthetic launcher downloads, including HMCL executor cancellation.
@NotNullByDefault
class UpdateTempTest {
    /// Expected digest of the local synthetic download.
    private static final String HASH = DigestUtils.digestToString("SHA-256", "download".getBytes(UTF_8));

    /// Failed validation and cancellation both discard the reserved file.
    @Test
    void taskFailure() throws IOException {
        for (int scenario = 0; scenario < 3; scenario++) {
            var download = new UpdateTemp(HASH);
            var executor = new AtomicReference<TaskExecutor>();
            boolean cancel = scenario == 1;
            var task = Task.composeAsync(() -> {
                Files.writeString(download.reserve(), "download");
                return Task.runAsync(() -> {
                    if (cancel)
                        executor.get().cancel();
                    else
                        throw new IOException("test validation failure");
                });
            }).whenComplete((@Nullable Void ignored, @Nullable Throwable error) -> {});
            download.track(task);
            executor.set(task.executor());
            try {
                if (scenario == 2)
                    executor.get().cancel();
                assertFalse(executor.get().test());
                assertFalse(Files.exists(download.file()));
            } finally {
                Files.deleteIfExists(download.file());
            }
        }
    }

    /// Only the matching downloaded file is removed after the handoff.
    @Test
    void restart(@TempDir Path root) throws IOException {
        var installed = Files.writeString(root.resolve("launcher.exe"), "installed");
        var download = new UpdateTemp(HASH);
        var other = new UpdateTemp(HASH);
        try {
            Files.writeString(other.reserve(), "download");
            var task = Task.runAsync(() -> Files.writeString(download.reserve(), "download"));
            download.track(task);
            assertTrue(task.executor().test());
            var child = new ProcessBuilder();
            UpdateTemp.pass(child, download);
            @Nullable UpdateTemp receipt = UpdateTemp.parse(child.environment().get("YANYUGE_UPDATE_TEMP"));
            assertNotNull(receipt);
            receipt.removeAfterRestart(installed);
            assertFalse(Files.exists(download.file()));
            assertEquals("download", Files.readString(other.file()));
            assertEquals("installed", Files.readString(installed));
            UpdateTemp.pass(child, null);
            assertFalse(child.environment().containsKey("YANYUGE_UPDATE_TEMP"));
        } finally {
            Files.deleteIfExists(download.file());
            Files.deleteIfExists(other.file());
        }
    }

    /// An unexpected replacement, a running archive and a path supplied as a token are never removed.
    @Test
    void rejectUnrelatedFiles(@TempDir Path root) throws IOException {
        var download = new UpdateTemp(HASH);
        try {
            Files.writeString(download.reserve(), "download");
            download.removeAfterRestart(download.file());
            assertTrue(Files.exists(download.file()));
            Files.writeString(download.file(), "changed");
            download.removeAfterRestart(Files.createFile(root.resolve("installed")));
            assertEquals("changed", Files.readString(download.file()));
            assertNull(UpdateTemp.parse("../another.jar:" + HASH));
            assertNull(UpdateTemp.parse(null));
        } finally {
            Files.deleteIfExists(download.file());
        }
    }
}
