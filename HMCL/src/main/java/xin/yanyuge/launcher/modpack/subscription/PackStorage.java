// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.modpack.subscription.PackPlan.Content;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/// Exclusive per-instance lease shared by update, recovery and the future game launch integration.
@NotNullByDefault
final class PackStorage implements AutoCloseable {
    /// Canonical instance directory captured when acquiring the lease.
    final Path root;

    /// Private transaction metadata, separate from player recovery copies.
    final Path home;

    /// Closing this channel releases the operating system lock, including on process exit.
    private final FileChannel channel;

    /// Lock a stable file that is never removed during transaction cleanup.
    PackStorage(DefaultGameInstance instance) throws IOException {
        root = PackPlanner.checkedRoot(instance);
        home = resolve(root, ".hmcl/state/yanyuge-pack/instance.lock", true).getParent();
        channel = FileChannel.open(home.resolve("instance.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
        try {
            if (channel.tryLock() == null)
                throw new PackFailure(PackFailure.Kind.BUSY, "Pack instance busy");
        } catch (IOException | RuntimeException failure) {
            channel.close();
            if (failure instanceof OverlappingFileLockException)
                throw new PackFailure(PackFailure.Kind.BUSY, "Pack instance busy");
            throw failure;
        }
    }

    /// Retain the lock inode so a concurrent opener cannot lock a different file.
    @Override
    public void close() throws IOException {
        channel.close();
    }

    /// Recheck all parents, even for cleanup. Caller supplies signed paths or fixed internal names.
    static Path resolve(Path base, String relative, boolean create) throws IOException {
        PackWorkspace.check(base);
        Path path = base.resolve(relative);
        if (!path.startsWith(base) || !path.normalize().equals(path) || path.equals(base))
            throw new IOException("Invalid pack path");
        Path current = base;
        for (Path part : base.relativize(path.getParent())) {
            if (part.toString().isEmpty())
                continue;
            current = current.resolve(part);
            if (Files.notExists(current, NOFOLLOW_LINKS)) {
                if (!create)
                    return path;
                Files.createDirectory(current);
            }
            PackWorkspace.check(current);
        }
        if (!Files.notExists(path, NOFOLLOW_LINKS) &&
                (!Files.isRegularFile(path, NOFOLLOW_LINKS) || !path.equals(path.toRealPath())))
            throw new IOException("Unsafe pack file");
        return path;
    }

    /// Resolve an internal path through the isolated root, never through a stored absolute path.
    Path metadata(String name, boolean create) throws IOException {
        return resolve(root, ".hmcl/state/yanyuge-pack/" + name, create);
    }

    /// Validate the transaction home and all its ancestors after asynchronous work.
    void checkHome() throws IOException {
        metadata("instance.lock", false);
        PackWorkspace.check(home);
    }

    /// Return exact local bytes or absence. Inaccessible objects are errors.
    static @Nullable Content content(Path path) throws IOException {
        if (Files.notExists(path, NOFOLLOW_LINKS))
            return null;
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || !path.equals(path.toRealPath()))
            throw new IOException("Unsafe pack payload");
        try (var input = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            return new Content(Files.size(path), DigestUtils.digestToString("SHA-256", input));
        }
    }

    /// Detect a concurrent edit before touching a file or accepting a staged result.
    static void require(Path path, @Nullable Content expected) throws IOException {
        if (!Objects.equals(content(path), expected))
            throw new IOException("Pack file changed during transaction");
    }

    /// Only discard a workspace known not to contain the sole remaining backup of a live file.
    void discardScratch() throws IOException {
        checkHome();
        Path scratch = home.resolve("scratch");
        if (!Files.notExists(scratch, NOFOLLOW_LINKS))
            PackWorkspace.discard(scratch);
    }
}
