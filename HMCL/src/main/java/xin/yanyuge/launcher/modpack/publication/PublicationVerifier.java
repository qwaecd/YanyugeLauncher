// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.publication;

import org.jetbrains.annotations.NotNullByDefault;

import java.io.IOException;

/// Rebuild a publication from its signed bytes using the caller's trusted keys.
@NotNullByDefault
@FunctionalInterface
public interface PublicationVerifier {
    /// Never trust the candidate's parsed manifest or its claimed signing key.
    PackPublication reverify(PackPublication candidate) throws IOException;
}
