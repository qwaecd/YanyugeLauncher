// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;
import org.jackhuang.hmcl.util.io.JarUtils;
import org.jackhuang.hmcl.util.platform.NativeUtils;
import org.jackhuang.hmcl.util.platform.OperatingSystem;
import org.jackhuang.hmcl.util.platform.SystemInfo;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import xin.yanyuge.launcher.LauncherIcon;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Maintains the caption and icons of one Windows game without changing its files or JVM.
@NotNullByDefault
final class PackWindow {
    /// Visible top-level rendering windows used by GLFW 3 and LWJGL 2.
    private static final @Unmodifiable List<WString> CLASSES = List.of(new WString("GLFW30"), new WString("LWJGL"));
    /// Replace the caption using a UTF-16 string.
    private static final int WM_SETTEXT = 0x000C;
    /// Read an icon handle without taking ownership.
    private static final int WM_GETICON = 0x007F;
    /// Associate an icon with the window.
    private static final int WM_SETICON = 0x0080;
    /// Avoid blocking on an unresponsive render thread.
    private static final int SMTO_ABORTIFHUNG = 2;
    /// Skip owned popups.
    private static final int GW_OWNER = 4;
    /// Width of a caption icon.
    private static final int SM_CXSMICON = 49;
    /// Width of a large icon.
    private static final int SM_CXICON = 11;
    /// A single native binding for this game.
    private final User32 windows;
    /// Keep the original handle so that PID reuse cannot redirect the watcher.
    private final ProcessHandle game;
    /// Same name as the launcher's instance selector.
    private final String title;

    /// The watcher owns no game resources.
    PackWindow(User32 windows, ProcessHandle game, String title) {
        this.windows = windows;
        this.game = game;
        this.title = title;
    }

    /// The default hide mode shuts down HMCL's schedulers. Use an independent daemon there.
    /// Only immediate launcher exit needs a separate, windowless JVM.
    static void start(ProcessHandle game, String title, boolean closing) {
        try {
            if (SystemInfo.CURRENT_OS != OperatingSystem.WINDOWS || !NativeUtils.USE_JNA)
                return;
            if (closing) {
                @Nullable Instant started = game.info().startInstant().orElse(null);
                if (started == null)
                    return;
                @Nullable Path archive = JarUtils.thisJarPath();
                String classpath = archive == null ? System.getProperty("java.class.path") : archive.toString();
                var helper = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "javaw.exe").toString(),
                        "-Xms8m", "-Xmx32m", "-XX:+UseSerialGC", "-cp", classpath, PackWindow.class.getName(),
                        Long.toString(game.pid()), started.toString());
                helper.environment().put("YANYUGE_WINDOW_TITLE", title);
                helper.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            } else {
                Thread watcher = new Thread(() -> watch(game, title), "Server pack window");
                watcher.setDaemon(true);
                watcher.start();
            }
        } catch (IOException | RuntimeException | LinkageError e) {
            LOG.warning("Could not start server pack window branding", e);
        }
    }

    /// Recheck the exact process identity after the launcher exits. No user configuration is loaded.
    public static void main(String @Unmodifiable [] args) {
        @Nullable String title = System.getenv("YANYUGE_WINDOW_TITLE");
        if (args.length != 2 || title == null)
            return;
        Instant started = Instant.parse(args[1]);
        ProcessHandle.of(Long.parseLong(args[0]))
                .filter(game -> game.info().startInstant().filter(started::equals).isPresent())
                .ifPresent(game -> watch(game, title));
    }

    /// Recheck after loading screens, world changes and native window recreation.
    private static void watch(ProcessHandle game, String title) {
        try {
            @Nullable User32 windows = NativeUtils.load("user32", User32.class);
            if (windows == null)
                return;
            var window = new PackWindow(windows, game, title);
            try (var small = window.icon(SM_CXSMICON, 16); var large = window.icon(SM_CXICON, 32)) {
                while (game.isAlive()) {
                    window.refresh(small.handle(), large.handle());
                    Thread.sleep(1000);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | LinkageError e) {
            LOG.warning("Could not update server pack window", e);
        }
    }

    /// Decode the launcher PNG for the system icon size at the current scale.
    private Icon icon(int metric, int fallback) {
        int size = windows.GetSystemMetrics(metric);
        if (size <= 0)
            size = fallback;
        try (@Nullable InputStream stream = PackWindow.class.getResourceAsStream(LauncherIcon.Resources.path(size))) {
            if (stream != null) {
                byte[] png = stream.readAllBytes();
                return new Icon(windows, windows.CreateIconFromResourceEx(png, png.length, true, 0x00030000, size, size, 0));
            }
        } catch (IOException e) {
            LOG.warning("Could not read server pack window icon", e);
        }
        return new Icon(windows, null);
    }

    /// Find the game again on each pass. Never use a caption match or touch another process's window.
    void refresh(@Nullable Pointer small, @Nullable Pointer large) {
        for (WString name : CLASSES) {
            @Nullable Pointer window = null;
            while ((window = windows.FindWindowExW(null, window, name, null)) != null) {
                if (!owns(window) || !windows.IsWindowVisible(window) || windows.GetWindow(window, GW_OWNER) != null)
                    continue;
                char[] text = new char[title.length() + 2];
                int length = windows.GetWindowTextW(window, text, text.length);
                if (!title.equals(new String(text, 0, length))) {
                    try (var caption = new Memory((title.length() + 1L) * Native.WCHAR_SIZE)) {
                        caption.setWideString(0, title);
                        send(window, WM_SETTEXT, null, caption, null);
                    }
                }
                updateIcon(window, null, small);
                updateIcon(window, Pointer.createConstant(1), large);
                return;
            }
        }
    }

    /// Check the handle immediately before each message, including after a timeout or window switch.
    private boolean owns(Pointer window) {
        int[] pid = new int[1];
        return windows.GetWindowThreadProcessId(window, pid) != 0
                && Integer.toUnsignedLong(pid[0]) == game.pid() && game.isAlive();
    }

    /// Leave matching icons alone and never destroy a handle supplied by the game.
    private void updateIcon(Pointer window, @Nullable Pointer kind, @Nullable Pointer icon) {
        if (icon == null)
            return;
        var result = new PointerByReference();
        if (send(window, WM_GETICON, kind, null, result) && !icon.equals(result.getValue()))
            send(window, WM_SETICON, kind, icon, null);
    }

    /// A missed message can be retried on the next pass.
    private boolean send(Pointer window, int message, @Nullable Pointer kind, @Nullable Pointer value,
                         @Nullable PointerByReference result) {
        return owns(window) && windows.SendMessageTimeoutW(window, message, kind, value,
                SMTO_ABORTIFHUNG, 200, result) != null;
    }

    /// Only handles created from launcher resources are owned by this watcher.
    @NotNullByDefault
    private record Icon(User32 windows, @Nullable Pointer handle) implements AutoCloseable {
        /// Release the native icon once the child has exited.
        @Override
        public void close() {
            if (handle != null)
                windows.DestroyIcon(handle);
        }
    }

    /// Pointer-sized message arguments work on both 32-bit and 64-bit runtimes.
    @NotNullByDefault
    interface User32 extends StdCallLibrary {
        /// Find the next top-level window with this class.
        @Nullable Pointer FindWindowExW(@Nullable Pointer parent, @Nullable Pointer after, WString name, @Nullable WString title);

        /// Write the owning process ID and return the thread ID.
        int GetWindowThreadProcessId(Pointer window, int[] pid);

        /// Exclude hidden helper windows.
        boolean IsWindowVisible(Pointer window);

        /// Query the owner with GW_OWNER to exclude dialogs.
        @Nullable Pointer GetWindow(Pointer window, int command);

        /// Read a bounded caption from another process.
        int GetWindowTextW(Pointer window, char[] text, int capacity);

        /// Send a system message with a bounded wait.
        @Nullable Pointer SendMessageTimeoutW(Pointer window, int message, @Nullable Pointer kind, @Nullable Pointer value,
                                             int flags, int timeout, @Nullable PointerByReference result);

        /// Query SM_CXSMICON or SM_CXICON in pixels.
        int GetSystemMetrics(int metric);

        /// Decode one PNG resource as a private HICON.
        @Nullable Pointer CreateIconFromResourceEx(byte @Unmodifiable [] png, int length, boolean icon, int version,
                                                  int width, int height, int flags);

        /// Release a private HICON.
        boolean DestroyIcon(Pointer icon);
    }
}
