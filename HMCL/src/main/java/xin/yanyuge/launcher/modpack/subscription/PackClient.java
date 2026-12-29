// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jetbrains.annotations.NotNullByDefault;
import xin.yanyuge.launcher.MetadataRequest;
import xin.yanyuge.launcher.modpack.publication.PackPublication;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;

/// Blocking metadata requests for use on an HMCL worker. Never downloads pack assets.
@NotNullByDefault
public final class PackClient {
    /// Both requests share one deadline and preserve the existing pack error messages.
    private static final MetadataRequest HTTP = new MetadataRequest("Server pack");

    /// Anchors shared with local subscription verification.
    private final PackTrust trust;

    /// Total budget including both response bodies.
    private final Duration timeout;

    /// Uses the normal eight-second check budget.
    public PackClient(PackTrust trust) {
        this(trust, Duration.ofSeconds(8));
    }

    /// Allows shorter deadlines in local tests.
    PackClient(PackTrust trust, Duration timeout) {
        this.trust = trust;
        this.timeout = timeout;
    }

    /// Fetches a signed snapshot without changing the installed state.
    public PackPublication fetch(URI directory) throws IOException, InterruptedException {
        trust.checkDirectory(directory);
        long deadline = System.nanoTime() + timeout.toNanos();
        byte[] json = HTTP.read(directory.resolve("manifest.json"), PackTrust.MAX_BYTES, deadline);
        byte[] signature = HTTP.read(directory.resolve("manifest.json.sig"), 64, deadline);
        return trust.verify(directory, json, signature);
    }

    /// Always queries the original directory, ignoring current installation defaults.
    public PackPublication check(PackPublication installed) throws IOException, InterruptedException {
        PackPublication current = trust.reverify(installed);
        PackPublication next = fetch(current.directory());
        PackTrust.checkSuccessor(current, next);
        return next;
    }
}
