// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.game.*;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// A private GameBuilder snapshot. Only instance roots move into scratch space.
/// Shared dependencies and assets still use the selected game directory.
@NotNullByDefault
final class PackWorkspace extends DefaultGameRepository {
    /// Receives a direct child of the real game directory.
    PackWorkspace(Path workspace) {
        super(workspace);
    }

    /// Keep the builder's commit invisible to ordinary repository scans.
    @Override
    protected DefaultGameRepositoryLayout createLayout(Path workspace) {
        return new Layout(workspace);
    }

    /// Maps an instance ID to the private directory until publication.
    @NotNullByDefault
    private static final class Layout extends DefaultGameRepositoryLayout {
        /// Private container outside versions.
        private final Path workspace;

        /// Use the ordinary base for all non-instance paths.
        Layout(Path workspace) {
            super(workspace.getParent());
            this.workspace = workspace;
        }

        /// Keep the final ID throughout installation, including the manifest and JAR.
        @Override
        public Path getInstanceRoot(GameInstanceID id) {
            return workspace.resolve(id.id());
        }
    }

    /// Creates a member of the private snapshot without touching launcher settings.
    @Override
    protected DefaultGameInstance createInstance(DefaultGameRepositorySnapshot snapshot, GameInstanceID id,
                                                 GameInstanceManifest manifest, @Nullable Path file) {
        return new Member(snapshot, id, manifest, file);
    }

    /// Uses the desktop modpack layout even though no live settings are attached.
    @NotNullByDefault
    private static final class Member extends DefaultGameInstance {
        /// Binds a draft or refreshed member to its snapshot.
        Member(DefaultGameRepositorySnapshot snapshot, GameInstanceID id, GameInstanceManifest manifest, @Nullable Path file) {
            super(snapshot, id, manifest, file);
        }

        /// Preserve the manifest location in a successor snapshot.
        @Override
        protected Member withNewSnapshot(DefaultGameRepositorySnapshot next) {
            return new Member(next, id, manifest, manifestFile);
        }

        /// Replace the unpublished manifest.
        @Override
        protected Member withManifest(DefaultGameRepositorySnapshot next, GameInstanceManifest replacement) {
            return new Member(next, id, replacement, manifestFile);
        }

        /// Always isolate the staged instance.
        @Override
        public Path getRunDirectory() {
            return getInstanceRoot();
        }

        /// Match HMCLGameInstance instead of the generic modpack.json default.
        @Override
        public Path getModpackConfigurationFile() {
            return layout.getModpackConfigurationFile(id);
        }
    }

    /// Require a real directory at the expected canonical location, including on Windows junctions.
    static void check(Path path) throws IOException {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || attributes.isOther() || !path.equals(path.toRealPath()))
            throw new IOException("Unsafe pack directory");
    }

    /// Create one component without accepting redirected parents.
    static Path directory(Path parent, String name) throws IOException {
        check(parent);
        Path child = parent.resolve(name);
        if (Files.notExists(child, NOFOLLOW_LINKS))
            Files.createDirectory(child);
        check(child);
        return child;
    }

    /// Remove only this attempt's scratch tree, never traversing a redirected directory.
    static void discard(Path path) throws IOException {
        check(path);
        try (var children = Files.newDirectoryStream(path)) {
            for (Path child : children) {
                var attributes = Files.readAttributes(child, BasicFileAttributes.class, NOFOLLOW_LINKS);
                if (attributes.isDirectory() && !attributes.isOther())
                    discard(child);
                else
                    Files.delete(child);
            }
        }
        Files.delete(path);
    }
}
