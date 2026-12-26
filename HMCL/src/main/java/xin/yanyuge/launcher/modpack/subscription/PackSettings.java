// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.setting.SettingsManager;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import xin.yanyuge.launcher.Distribution;

import java.io.IOException;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/// Workspace first-install choice and separately confirmed test keys for installed snapshots.
/// The default can change independently of previously approved directory/key pairs.
@NotNullByDefault
public record PackSettings(@Nullable Subscription custom, @Unmodifiable List<Subscription> approved) {
    /// No custom first install or development trust.
    static final PackSettings DEFAULT = new PackSettings(null, List.of());

    /// The built-in first-install target is reserved for the distribution keys.
    static final URI MAIN = URI.create(Distribution.PACK_ROOT).resolve("main/");

    /// Detach persisted values before passing them to workers.
    public PackSettings {
        approved = List.copyOf(approved);
    }

    /// Capture workspace settings on the FX thread. Only explicit development builds read overrides.
    public static PackSettings current() {
        if (!Distribution.DEVELOPMENT)
            return DEFAULT;
        return Objects.requireNonNullElse(SettingsManager.settings().developmentPacksProperty().get(), DEFAULT);
    }

    /// Unknown data must not redirect a test installation to the live service.
    static PackSettings firstInstall() {
        if (Distribution.DEVELOPMENT && SettingsManager.settings().developmentPacksProperty().getRawJson() != null)
            throw new IllegalArgumentException("Unreadable development pack settings");
        return current();
    }

    /// Replace only the first-install selection. Null restores the default.
    PackSettings select(@Nullable Subscription subscription) {
        return new PackSettings(subscription, approved);
    }

    /// Remember an explicitly confirmed test install even after the default changes.
    PackSettings approve(Subscription subscription) {
        if (approved.contains(subscription))
            return this;
        var updated = new ArrayList<>(approved);
        updated.add(subscription);
        return new PackSettings(custom, updated);
    }

    /// A full CLI public_url and its Ed25519 SPKI. A saved value is checked again before use.
    @NotNullByDefault
    public record Subscription(String directory, String publicKey) {
        /// Missing JSON fields are invalid input, never a request to install the default pack.
        public Subscription {
            directory = Objects.requireNonNullElse(directory, "");
            publicKey = Objects.requireNonNullElse(publicKey, "");
        }

        /// Convert pasted CLI output or a single public PEM to canonical Base64. Never persist raw input.
        static Subscription parse(String address, String input) throws GeneralSecurityException {
            String key = input.strip();
            String begin = "-----BEGIN PUBLIC KEY-----";
            String end = "-----END PUBLIC KEY-----";
            if (key.startsWith(begin) && key.endsWith(end))
                key = key.substring(begin.length(), key.length() - end.length());
            var value = new Subscription(address.strip(), key.replaceAll("\\s+", ""));
            value.uri();
            return new Subscription(value.directory, Base64.getEncoder().encodeToString(value.key().getEncoded()));
        }

        /// Match CLI spelling exactly, including trailing slash, and reserve the production endpoint.
        URI uri() {
            URI uri = URI.create(directory);
            try {
                PackTrust.validateDirectory(uri);
            } catch (IOException e) {
                throw new IllegalArgumentException("Invalid subscription directory");
            }
            if (uri.getRawAuthority().endsWith(":") || ("http".equals(uri.getScheme()) && uri.getPort() < 1)
                    || (MAIN.getHost().equalsIgnoreCase(uri.getHost()) && MAIN.getRawPath().equals(uri.getRawPath())
                    && (uri.getPort() == -1 || uri.getPort() == 443)))
                throw new IllegalArgumentException("Invalid or reserved subscription directory");
            return uri;
        }

        /// Require a single complete Ed25519 public key, without trailing data.
        PublicKey key() throws GeneralSecurityException {
            try {
                byte @Unmodifiable [] bytes = Base64.getDecoder().decode(publicKey);
                var key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(bytes));
                if (!Arrays.equals(bytes, key.getEncoded()))
                    throw new InvalidKeyException();
                return key;
            } catch (IllegalArgumentException e) {
                throw new InvalidKeyException();
            }
        }

        /// Lowercase SHA-256 of the SPKI, as printed by publisher keygen.
        String fingerprint() throws GeneralSecurityException {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key().getEncoded()));
        }
    }
}
