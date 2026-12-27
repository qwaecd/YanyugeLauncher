// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import xin.yanyuge.launcher.Distribution;
import xin.yanyuge.launcher.modpack.manifest.PackManifest;
import xin.yanyuge.launcher.modpack.manifest.PackManifestParser;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.SignatureException;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;

/// Pack-only trust anchors. Neither the launcher key nor subscription data supplies verification keys.
@NotNullByDefault
public final class PackTrust {
    /// Trusted Ed25519 public keys in standard Base64 X.509 SubjectPublicKeyInfo format.
    private static final @Unmodifiable List<String> RELEASE_KEYS = List.of(
            "MCowBQYDK2VwAyEACc+QZu4EUL8QWctZ0OX+3TokUs+wjkOKOOicGKiiwWc=");

    /// Maximum exact UTF-8 publication size, also enforced on local recovery.
    static final int MAX_BYTES = 4 * 1024 * 1024;

    /// Installed test subscriptions can use only a key approved for that exact URL spelling.
    @NotNullByDefault
    private record Anchor(PublicKey key, @Nullable String directory) {
        /// Unscoped production keys are HTTPS-only. Only the isolated fixture factory enables local HTTP for them.
        boolean accepts(URI target, boolean local) {
            return directory == null ? local || "https".equals(target.getScheme()) : directory.equals(target.toString());
        }
    }

    /// Production rotation set or directory-specific development keys.
    private final @Unmodifiable List<Anchor> keys;

    /// Only the isolated test factory allows unscoped keys on loopback HTTP.
    private final boolean local;

    /// Imports only the encoded Ed25519 public keys selected by the build or test fixture.
    private PackTrust(List<String> encoded, boolean local, List<Anchor> scoped) throws GeneralSecurityException {
        KeyFactory factory = KeyFactory.getInstance("Ed25519");
        List<Anchor> decoded = new ArrayList<>();
        for (String key : encoded)
            decoded.add(new Anchor(factory.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(key))), null));
        decoded.addAll(scoped);
        this.keys = List.copyOf(decoded);
        this.local = local;
    }

    /// Fails before any network request when no production trust anchor has been provisioned.
    public static PackTrust production() throws GeneralSecurityException {
        if (RELEASE_KEYS.isEmpty())
            throw new GeneralSecurityException("No server pack release key configured");
        return new PackTrust(RELEASE_KEYS, false, List.of());
    }

    /// Explicit test seam, unavailable in release builds. No settings or system properties are read.
    static PackTrust development(List<String> keys, boolean local) throws GeneralSecurityException {
        if (Distribution.RELEASE)
            throw new GeneralSecurityException("Development pack keys disabled");
        return new PackTrust(keys, local, List.of());
    }

    /// A preview or a new test installation never falls back to production or a previous test key.
    static PackTrust custom(PackSettings.Subscription source) throws GeneralSecurityException {
        if (!Distribution.DEVELOPMENT)
            throw new GeneralSecurityException("Custom pack subscriptions disabled");
        return new PackTrust(List.of(), false, List.of(new Anchor(source.key(), source.uri().toString())));
    }

    /// Preserve production trust and use only explicitly approved directory/key pairs for existing test instances.
    static PackTrust installed(PackSettings settings) throws GeneralSecurityException {
        if (!Distribution.DEVELOPMENT || settings.approved().isEmpty())
            return production();
        var scoped = new ArrayList<Anchor>();
        for (var source : settings.approved()) {
            try {
                scoped.add(new Anchor(source.key(), source.uri().toString()));
            } catch (GeneralSecurityException | IllegalArgumentException ignored) {
                // A broken test entry cannot disable unrelated installations or add a fallback key.
            }
        }
        return new PackTrust(RELEASE_KEYS, false, scoped);
    }

    /// Reject requests outside this context before contacting the server.
    void checkDirectory(URI directory) throws IOException {
        validateDirectory(directory);
        if (keys.stream().noneMatch(anchor -> anchor.accepts(directory, local)))
            throw new IOException("Untrusted server pack directory");
    }

    /// Requires an unambiguous ASCII directory, retaining its exact spelling for signature verification.
    static void validateDirectory(URI directory) throws IOException {
        boolean loopback = "http".equals(directory.getScheme()) && "127.0.0.1".equals(directory.getHost());
        if ((!loopback && !"https".equals(directory.getScheme())) || directory.getHost() == null
                || directory.getRawUserInfo() != null || directory.getRawQuery() != null
                || directory.getRawFragment() != null || directory.getPort() == 0 || directory.getPort() > 65535
                || !directory.getRawPath().matches("/(?:[a-zA-Z0-9_-][a-zA-Z0-9_.-]*/)+"))
            throw new IOException("Invalid server pack directory");
    }

    /// Checks the exact signature before decoding any manifest field, including the pack ID.
    Publication verify(URI directory, byte @Unmodifiable [] bytes, byte @Unmodifiable [] signature) throws IOException {
        checkDirectory(directory);
        if (bytes.length > MAX_BYTES || signature.length != 64)
            throw new IOException("Invalid publication size");
        try {
            for (Anchor anchor : keys) {
                if (!anchor.accepts(directory, local))
                    continue;
                Signature verifier = Signature.getInstance("Ed25519");
                verifier.initVerify(anchor.key());
                verifier.update(("YanyugeServer/v1\n" + directory + "\n").getBytes(StandardCharsets.US_ASCII));
                verifier.update(bytes);
                if (verifier.verify(signature)) {
                    String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                    return new Publication(directory, json, Base64.getEncoder().encodeToString(signature),
                            PackManifestParser.parse(json), anchor.directory() == null ? null
                                    : Base64.getEncoder().encodeToString(anchor.key().getEncoded()));
                }
            }
        } catch (SignatureException e) {
            throw new IOException("Invalid server pack signature");
        } catch (GeneralSecurityException e) {
            throw new IOException("Pack verifier unavailable", e);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid signed manifest: " + e.getMessage());
        }
        throw new IOException("Invalid server pack signature");
    }

    /// Reconstructs from signed data rather than relying on a caller's parsed model or key set.
    public Publication reverify(Publication candidate) throws IOException {
        try {
            return verify(candidate.directory(), candidate.json().getBytes(StandardCharsets.UTF_8),
                    Base64.getDecoder().decode(candidate.signature()));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid server pack signature encoding");
        }
    }

    /// Verified publication and the original data needed to reverify it on disk.
    @NotNullByDefault
    public record Publication(URI directory, String json, String signature, PackManifest manifest,
                              @Nullable String testKey) {
        /// Unscoped publications support the normal release rotation set and the isolated test fixtures.
        public Publication(URI directory, String json, String signature, PackManifest manifest) {
            this(directory, json, signature, manifest, null);
        }

        /// Only a new signed revision may change the pin of an updatable loader, in either direction.
        void checkSuccessor(Publication next) throws IOException {
            if (!directory.toString().equals(next.directory.toString())
                    || !Objects.equals(testKey, next.testKey)
                    || !manifest.id().equals(next.manifest.id()))
                throw new IOException("Server pack subscription mismatch");
            var current = manifest.game();
            var target = next.manifest.game();
            if (!current.minecraft().equals(target.minecraft()) || current.loader() != target.loader()
                    || !current.loaderVersion().equals(target.loaderVersion()) && !PackLoader.supported(current.loader()))
                throw new IOException("Server pack component change unsupported");
            if (next.manifest.revision() < manifest.revision())
                throw new IOException("Server pack revision rollback");
            if (next.manifest.revision() == manifest.revision() && !json.equals(next.json))
                throw new IOException("Conflicting publication at the installed revision");
        }
    }
}
