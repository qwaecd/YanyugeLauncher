// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;
import org.jackhuang.hmcl.util.platform.NativeUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.function.Predicate;

import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Recycles a staged instance directory without an Explorer progress window.
@NotNullByDefault
public final class WindowsTrash {
    /// Ask the shell to use the recycle bin where available.
    private static final int FOF_ALLOWUNDO = 0x0040;
    /// Suppress Explorer's separate progress window during cleanup.
    private static final int FOF_SILENT = 0x0004;
    /// Keep confirmation in the launcher's UI, as in Desktop.moveToTrash.
    private static final int FOF_NOCONFIRMATION = 0x0010;
    /// Receive errors through the return code instead of shell dialogs.
    private static final int FOF_NOERRORUI = 0x0400;

    /// Only the game repository decides which directory to remove.
    private WindowsTrash() {
    }

    /// Use the original trash handler only when the native binding is unavailable.
    public static boolean moveToTrash(Path directory, Predicate<Path> fallback) {
        try {
            @Nullable Shell shell = NativeUtils.load("shell32", Shell.class);
            if (shell != null)
                return recycle(directory, shell);
        } catch (LinkageError | RuntimeException e) {
            LOG.warning("Could not invoke the Windows recycle bin", e);
        }
        return fallback.test(directory);
    }

    /// Preserve the desktop handler's return code contract. A false result authorizes
    /// permanent cleanup in HMCL, so do not turn a zero-status cancellation into a failure.
    static boolean recycle(Path directory, Shell shell) {
        var operation = new Operation(directory);
        int status = shell.SHFileOperationW(operation);
        if (status == 0 && operation.fAnyOperationsAborted != 0)
            LOG.warning("Windows cancelled recycling a staged instance directory");
        return status == 0;
    }

    /// Unicode shell entry point used by the Windows desktop trash handler.
    @NotNullByDefault
    interface Shell extends StdCallLibrary {
        /// Returns zero on success and writes cancellation status back into the request.
        int SHFileOperationW(Operation operation);
    }

    /// Layout of SHFILEOPSTRUCTW, including unused pointer slots.
    @NotNullByDefault
    @Structure.FieldOrder({"hwnd", "wFunc", "pFrom", "pTo", "fFlags", "fAnyOperationsAborted",
            "hNameMappings", "lpszProgressTitle"})
    public static final class Operation extends Structure {
        /// No parent window.
        public @Nullable Pointer hwnd;
        /// FO_DELETE removes the specified directory.
        public int wFunc = 0x0003;
        /// A double-NUL-terminated list containing just the staged directory.
        public WString pFrom;
        /// Delete operations have no destination.
        public @Nullable Pointer pTo;
        /// Keep Desktop.moveToTrash semantics and additionally suppress progress.
        public short fFlags = FOF_ALLOWUNDO | FOF_NOCONFIRMATION | FOF_NOERRORUI | FOF_SILENT;
        /// Windows BOOL reporting any incomplete operation.
        public int fAnyOperationsAborted;
        /// No name mapping requested.
        public @Nullable Pointer hNameMappings;
        /// No custom progress title.
        public @Nullable Pointer lpszProgressTitle;

        /// Only 32-bit shell structures use byte packing. JNA supplies the final NUL.
        Operation(Path directory) {
            super(Native.POINTER_SIZE == 4 ? ALIGN_NONE : ALIGN_DEFAULT);
            pFrom = new WString(directory.toFile().getAbsolutePath() + "\0");
        }
    }
}
