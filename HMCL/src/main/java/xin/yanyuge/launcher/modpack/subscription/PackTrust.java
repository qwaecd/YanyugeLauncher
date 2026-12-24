// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jetbrains.annotations.NotNullByDefault;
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

/// Pack-only trust anchors. Neither the launcher key nor subscription data supplies verification keys.
@NotNullByDefault
public final class PackTrust {
    /// Trusted Ed25519 public keys in standard Base64 X.509 SubjectPublicKeyInfo format.
    private static final @Unmodifiable List<String> RELEASE_KEYS = List.of(
            "MCowBQYDK2VwAyEACc+QZu4EUL8QWctZ0OX+3TokUs+wjkOKOOicGKiiwWc=");

    /// Maximum exact UTF-8 publication size, also enforced on local recovery.
    static final int MAX_BYTES = 4 * 1024 * 1024;

    /// Trusted overlap set during key rotation.
    private final @Unmodifiable List<PublicKey> keys;

    /// Only explicitly constructed development contexts can request loopback HTTP.
    private final boolean local;

    /// Imports only the encoded Ed25519 public keys selected by the build or test fixture.
    private PackTrust(List<String> encoded, boolean local) throws GeneralSecurityException {
        KeyFactory factory = KeyFactory.getInstance("Ed25519");
        List<PublicKey> decoded = new ArrayList<>();
        for (String key : encoded)
            decoded.add(factory.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(key))));
        this.keys = List.copyOf(decoded);
        this.local = local;
    }

    /// Fails before any network request when no production trust anchor has been provisioned.
    public static PackTrust production() throws GeneralSecurityException {
        if (RELEASE_KEYS.isEmpty())
            throw new GeneralSecurityException("No server pack release key configured");
        return new PackTrust(RELEASE_KEYS, false);
    }

    /// Explicit test seam, unavailable in release builds. No settings or system properties are read.
    static PackTrust development(List<String> keys, boolean local) throws GeneralSecurityException {
        if (Distribution.RELEASE)
            throw new GeneralSecurityException("Development pack keys disabled");
        return new PackTrust(keys, local);
    }

    /// Requires an unambiguous ASCII directory, retaining its exact spelling for signature verification.
    void checkDirectory(URI directory) throws IOException {
        boolean loopback = local && "http".equals(directory.getScheme()) && "127.0.0.1".equals(directory.getHost());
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
            for (PublicKey key : keys) {
                Signature verifier = Signature.getInstance("Ed25519");
                verifier.initVerify(key);
                verifier.update(("YanyugeServer/v1\n" + directory + "\n").getBytes(StandardCharsets.US_ASCII));
                verifier.update(bytes);
                if (verifier.verify(signature)) {
                    String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                    return new Publication(directory, json, Base64.getEncoder().encodeToString(signature),
                            PackManifestParser.parse(json));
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
    public record Publication(URI directory, String json, String signature, PackManifest manifest) {
        /// A new publication must preserve the subscription, pack identity and fixed game components.
        void checkSuccessor(Publication next) throws IOException {
            if (!directory.toString().equals(next.directory.toString())
                    || !manifest.id().equals(next.manifest.id()))
                throw new IOException("Server pack subscription mismatch");
            if (!manifest.game().equals(next.manifest.game()))
                throw new IOException("Server pack component change unsupported");
            if (next.manifest.revision() < manifest.revision())
                throw new IOException("Server pack revision rollback");
            if (next.manifest.revision() == manifest.revision() && !json.equals(next.json))
                throw new IOException("Conflicting publication at the installed revision");
        }
    }
}
