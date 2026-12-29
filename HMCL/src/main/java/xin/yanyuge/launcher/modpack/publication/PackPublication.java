// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.publication;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.modpack.manifest.PackManifest;

import java.net.URI;

/// Verified publication and the original data needed to reverify it on disk.
@NotNullByDefault
public record PackPublication(URI directory, String json, String signature, PackManifest manifest,
                              @Nullable String testKey) {
    /// Unscoped publications support the normal release rotation set and the isolated test fixtures.
    public PackPublication(URI directory, String json, String signature, PackManifest manifest) {
        this(directory, json, signature, manifest, null);
    }
}
