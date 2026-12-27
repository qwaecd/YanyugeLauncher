// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.manifest;

import org.jackhuang.hmcl.game.GameComponentType;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.net.URI;
import java.time.OffsetDateTime;
import java.util.List;

/// Immutable snapshot of one publication. Use [PackManifestParser] for untrusted JSON.
/// The display version is independent of the subscription's revision counter.
@NotNullByDefault
public record PackManifest(int schemaVersion, String id, String name, String version, long revision,
                           @Nullable OffsetDateTime publishedAt, @Nullable String changelog,
                           Game game, @Unmodifiable List<Entry> files) {
    /// Detaches the snapshot from the caller's list.
    public PackManifest {
        files = List.copyOf(files);
    }

    /// The Minecraft version and loader family are fixed. Each publication pins an exact loader version.
    @NotNullByDefault
    public record Game(String minecraft, GameComponentType loader, String loaderVersion) {
    }

    /// One run-directory target. Non-mod entries have no IDs and required is false.
    @NotNullByDefault
    public record Entry(String path, Kind kind, @Unmodifiable List<String> modIds, boolean required,
                        Policy policy, long size, String sha256, @Unmodifiable List<Source> sources) {
        /// Retains source order and prevents later changes to membership.
        public Entry {
            modIds = List.copyOf(modIds);
            sources = List.copyOf(sources);
        }
    }

    /// Published asset categories.
    @NotNullByDefault
    public enum Kind {
        /// One archive containing one or more mod IDs.
        MOD,
        /// Configuration file.
        CONFIG,
        /// Resource pack.
        RESOURCEPACK,
        /// Shader pack.
        SHADERPACK,
        /// Pack script.
        SCRIPT,
        /// Other distributable asset.
        OTHER
    }

    /// Rules for subsequent publications.
    @NotNullByDefault
    public enum Policy {
        /// Keep the published content.
        MANAGED,
        /// Keep local edits and restore missing files.
        PRESERVE,
        /// Initialize only once.
        ONCE
    }

    /// One candidate for the exact bytes described by an entry.
    @NotNullByDefault
    public sealed interface Source permits Modrinth, CurseForge, Http {
    }

    /// Pinned Modrinth version with an optional direct URL.
    @NotNullByDefault
    public record Modrinth(String projectId, String versionId, @Nullable URI url) implements Source {
    }

    /// Pinned CurseForge file with an optional direct URL.
    @NotNullByDefault
    public record CurseForge(int projectId, int fileId, @Nullable URI url) implements Source {
    }

    /// Absolute HTTPS URL or a path relative to the subscription directory.
    @NotNullByDefault
    public record Http(URI url) implements Source {
    }
}
