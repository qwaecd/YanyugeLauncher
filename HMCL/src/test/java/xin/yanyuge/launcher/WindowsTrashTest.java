// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher;

import com.sun.jna.Native;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/// Checks the request sent to the Windows shell without changing the desktop's recycle bin.
@NotNullByDefault
class WindowsTrashTest {
    /// The shell must receive one absolute Unicode path and suppress progress without losing undo.
    @Test
    void recyclesSilently() {
        Path directory = Path.of("versions", "烟雨阁 test_removed");
        assertTrue(WindowsTrash.recycle(directory, operation -> {
            assertEquals(3, operation.wFunc); // FO_DELETE
            assertEquals(0x40, operation.fFlags & 0x40); // FOF_ALLOWUNDO
            assertEquals(0x04, operation.fFlags & 0x04); // FOF_SILENT
            assertEquals(directory.toAbsolutePath() + "\0", operation.pFrom.toString());
            assertEquals(Native.POINTER_SIZE == 8 ? 56 : 30, operation.size());
            return 0;
        }));
    }

    /// Keep HMCL's existing cleanup on errors without triggering permanent deletion on cancellation.
    @Test
    void preservesDesktopResultOnErrorAndCancellation() {
        Path directory = Path.of("versions", "test_removed");
        assertFalse(WindowsTrash.recycle(directory, operation -> 5));
        assertTrue(WindowsTrash.recycle(directory, operation -> {
            operation.fAnyOperationsAborted = 1;
            return 0;
        }));
    }
}
