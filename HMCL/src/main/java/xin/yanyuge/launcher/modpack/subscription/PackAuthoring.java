// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import com.google.gson.JsonObject;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jetbrains.annotations.NotNullByDefault;
import xin.yanyuge.launcher.Distribution;
import xin.yanyuge.launcher.modpack.subscription.PackTrust.Publication;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;

/// Instance-local handoff to the publisher. An unsigned marker can never supply a subscription or a trust anchor.
@NotNullByDefault
final class PackAuthoring {
    /// Shared with the standalone publisher inside the existing instance transaction directory.
    private static final String MARKER = ".hmcl/state/yanyuge-pack/authoring.json";

    /// Mode decisions always use an instance and a fresh trust snapshot.
    private PackAuthoring() {
    }

    /// Only a workspace-approved test key can grant editing access.
    static boolean eligible(Publication installed) {
        return enabledFor(installed.directory(), installed.testKey() != null);
    }

    /// Test the packaged build identity independently of workspace state.
    static boolean enabledFor(URI directory, boolean scoped) {
        return Distribution.DEVELOPMENT && scoped && !PackSettings.MAIN.equals(directory);
    }

    /// An interrupted publisher operation also blocks admission if the subscription file is missing.
    static boolean interrupted(DefaultGameInstance instance) {
        return Distribution.DEVELOPMENT && Files.exists(instance.getInstanceRoot()
                .resolve(".hmcl/state/yanyuge-pack/publisher.pending"), NOFOLLOW_LINKS);
    }

    /// Reconstruct the marker from independently verified bytes. A stale marker must not trigger a player update.
    static boolean active(DefaultGameInstance instance, Publication installed) throws IOException {
        if (!eligible(installed))
            return false;
        Path marker = PackStorage.resolve(PackPlanner.checkedRoot(instance), MARKER, false);
        if (Files.notExists(marker, NOFOLLOW_LINKS))
            return false;
        String expected = descriptor(installed);
        if (Files.size(marker) != expected.getBytes(UTF_8).length || !expected.equals(Files.readString(marker)))
            throw new IOException("Invalid authoring marker");
        return true;
    }

    /// Pin the signed installation, including its exact directory, while the publisher tracks subsequent edits.
    private static String descriptor(Publication installed) throws IOException {
        var data = new JsonObject();
        data.addProperty("format", 1);
        data.addProperty("directory", installed.directory().toString());
        data.addProperty("id", installed.manifest().id());
        try {
            data.addProperty("publicKeySha256", new PackSettings.Subscription(installed.directory().toString(),
                    Objects.requireNonNull(installed.testKey())).fingerprint());
            data.addProperty("manifestSha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(installed.json().getBytes(UTF_8))));
        } catch (GeneralSecurityException e) {
            throw new IOException("Cannot identify test installation", e);
        }
        return data.toString();
    }

    /// Never start a game or relinquish the working copy in the middle of a publisher transaction.
    static void checkSync(PackStorage storage) throws IOException {
        if (Distribution.DEVELOPMENT && !Files.notExists(storage.metadata("publisher.pending", false), NOFOLLOW_LINKS))
            throw new IOException("Unfinished publisher sync");
    }

    /// Verify again under the same OS lock that protects updates, launch admission and publisher writes.
    static void set(DefaultGameInstance instance, PackTrust trust, boolean enabled) throws IOException {
        if (!Distribution.DEVELOPMENT)
            throw new IOException("Authoring disabled");
        try (var storage = new PackStorage(instance)) {
            PackGame.checkIdle(storage);
            checkSync(storage);
            var installed = new PackSubscriptions(instance, trust).load().orElseThrow(IOException::new);
            if (!eligible(installed) || PackCheck.pending(instance))
                throw new IOException("Cannot change authoring mode");
            Path marker = storage.metadata("authoring.json", false);
            if (!enabled) {
                Files.deleteIfExists(marker);
            } else if (!active(instance, installed)) {
                Path draft = Files.createTempFile(storage.home, "authoring-", ".tmp");
                try {
                    Files.writeString(draft, descriptor(installed));
                    Files.move(draft, marker, ATOMIC_MOVE);
                } finally {
                    Files.deleteIfExists(draft);
                }
            }
        }
    }
}
