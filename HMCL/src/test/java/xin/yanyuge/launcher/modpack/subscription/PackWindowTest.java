// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.PointerByReference;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;
import xin.yanyuge.launcher.LauncherIcon;

import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/// Exercise window selection and updates without querying the desktop.
@NotNullByDefault
class PackWindowTest {
    /// The name may contain spaces, non-ASCII characters and a prefix of the old caption.
    private static final String TITLE = "烟雨阁 测试";

    /// Skip another game, a hidden helper and an owned popup. Only repair changed values.
    @Test
    void maintainsGameWindow() {
        var windows = new Desktop();
        var watcher = new PackWindow(windows, ProcessHandle.current(), TITLE);
        Pointer small = Pointer.createConstant(16);
        Pointer large = Pointer.createConstant(32);
        watcher.refresh(small, large);
        assertEquals(TITLE, windows.title);
        assertEquals(small, windows.small);
        assertEquals(large, windows.large);
        assertEquals(3, windows.writes);

        watcher.refresh(small, large);
        assertEquals(3, windows.writes);
        windows.title = "Minecraft - Multiplayer";
        windows.large = null;
        watcher.refresh(small, large);
        assertEquals(TITLE, windows.title);
        assertEquals(large, windows.large);
        assertEquals(5, windows.writes);
    }

    /// Recheck ownership between reading the caption and sending any message.
    @Test
    void recycledHandle() {
        var windows = new Desktop();
        windows.reuse = true;
        new PackWindow(windows, ProcessHandle.current(), TITLE).refresh(Pointer.createConstant(1), null);
        assertEquals(0, windows.writes);
    }

    /// The native helper needs the same packaged PNG sizes, even without JavaFX.
    @Test
    void iconScaling() {
        assertEquals("/yanyuge/icons/20.png", LauncherIcon.Resources.path(20));
        assertEquals("/yanyuge/icons/48.png", LauncherIcon.Resources.path(44));
        assertEquals("/yanyuge/icons/256.png", LauncherIcon.Resources.path(320));
        assertNotNull(getClass().getResource(LauncherIcon.Resources.path(16)));
        assertNotNull(getClass().getResource(LauncherIcon.Resources.path(32)));
    }

    /// Simulate multiple GLFW windows on a single desktop.
    @NotNullByDefault
    private static final class Desktop implements PackWindow.User32 {
        /// Initial title longer than the expected prefix.
        private String title = TITLE + " - loading";
        /// Current small icon.
        private @Nullable Pointer small;
        /// Current large icon.
        private @Nullable Pointer large;
        /// Number of changes sent to the game.
        private int writes;
        /// Simulate reassignment of the handle during a refresh.
        private boolean reuse;
        /// Process owning the fourth window.
        private int owner = (int) ProcessHandle.current().pid();

        /// Enumerate four windows in Z order.
        @Override
        public @Nullable Pointer FindWindowExW(@Nullable Pointer parent, @Nullable Pointer after, WString name, @Nullable WString caption) {
            long index = after == null ? 1 : Pointer.nativeValue(after) + 1;
            return index <= 4 && name.toString().equals("GLFW30") ? Pointer.createConstant(index) : null;
        }

        /// The first window belongs to another instance.
        @Override
        public int GetWindowThreadProcessId(Pointer window, int[] pid) {
            pid[0] = Pointer.nativeValue(window) == 1 ? 0 : owner;
            return 1;
        }

        /// The second window is a hidden helper.
        @Override
        public boolean IsWindowVisible(Pointer window) {
            return Pointer.nativeValue(window) != 2;
        }

        /// The third window has an owner.
        @Override
        public @Nullable Pointer GetWindow(Pointer window, int command) {
            assertEquals(4, command);
            return Pointer.nativeValue(window) == 3 ? Pointer.createConstant(4) : null;
        }

        /// Only the game window may have its title read.
        @Override
        public int GetWindowTextW(Pointer window, char[] text, int capacity) {
            assertEquals(4, Pointer.nativeValue(window));
            if (reuse)
                owner = 0;
            int length = Math.min(title.length(), capacity - 1);
            title.getChars(0, length, text, 0);
            return length;
        }

        /// Emulate the three bounded messages and reject changes to unrelated windows.
        @Override
        public Pointer SendMessageTimeoutW(Pointer window, int message, @Nullable Pointer kind, @Nullable Pointer value,
                                           int flags, int timeout, @Nullable PointerByReference result) {
            assertEquals(4, Pointer.nativeValue(window));
            assertNotEquals(0, owner);
            assertTrue(timeout > 0 && timeout < 1000);
            if (message == 127) {
                Objects.requireNonNull(result).setValue(kind == null ? small : large);
            } else {
                writes++;
                if (message == 12)
                    title = Objects.requireNonNull(value).getWideString(0);
                else if (message != 128)
                    fail("Unexpected window message");
                else if (kind == null)
                    small = value;
                else
                    large = value;
            }
            return Pointer.createConstant(1);
        }

        /// Refresh consumes prebuilt icons.
        @Override
        public int GetSystemMetrics(int metric) {
            return fail();
        }

        /// Refresh must never allocate new icons.
        @Override
        public Pointer CreateIconFromResourceEx(byte @Unmodifiable [] png, int length, boolean icon, int version,
                                                int width, int height, int flags) {
            return fail();
        }

        /// Refresh must never destroy an icon owned by another process.
        @Override
        public boolean DestroyIcon(Pointer icon) {
            return fail();
        }
    }
}
