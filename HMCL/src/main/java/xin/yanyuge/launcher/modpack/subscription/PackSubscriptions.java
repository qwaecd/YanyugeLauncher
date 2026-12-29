// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.modpack.ModpackConfiguration;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.modpack.subscription.PackPlan.State;
import xin.yanyuge.launcher.modpack.publication.PackPublication;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/// Instance-scoped HMCL configuration adapter. Fetching a candidate never updates this file.
@NotNullByDefault
public final class PackSubscriptions {
    /// HMCL configuration discriminator, distinct from the upstream Server provider.
    public static final String TYPE = "YanyugeServer";

    /// Strict JSON for the HMCL envelope. The publication itself is always reverified.
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).disableHtmlEscaping().create();

    /// Includes space for escaped JSON within the HMCL configuration.
    private static final int MAX_CONFIG = 3 * PackTrust.MAX_BYTES;

    /// Serializes local read/check/replace operations across adapters in this JVM.
    private static final Object WRITE_LOCK = new Object();

    /// Existing instance metadata location.
    private final Path file;

    /// Local snapshots use the same anchors as remote ones.
    private final PackTrust trust;

    /// Binds this adapter to HMCL's current location, independent of the display name.
    public PackSubscriptions(DefaultGameInstance instance, PackTrust trust) {
        this(instance.getModpackConfigurationFile(), trust);
    }

    /// Accepts an isolated fixture path in tests.
    PackSubscriptions(Path file, PackTrust trust) {
        this.file = file.toAbsolutePath().normalize();
        this.trust = trust;
    }

    /// Route a launch without trusting, parsing or verifying the embedded publication.
    /// Only recognizable server records, including damaged ones, enter the pack flow.
    static boolean recognizes(Path file) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            return false;
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            String json = new String(input.readNBytes(MAX_CONFIG + 1), StandardCharsets.UTF_8);
            try {
                @Nullable JsonObject root = JSON.fromJson(json, JsonObject.class);
                if (root == null)
                    return false;
                if (root.has("type") && root.get("type").isJsonPrimitive()
                        && TYPE.equals(root.get("type").getAsString()))
                    return true;
                if (root.has("manifest") && root.get("manifest").isJsonObject()) {
                    JsonObject data = root.getAsJsonObject("manifest");
                    return data.has("directory") && data.has("json") && data.has("signature");
                }
                return false;
            } catch (JsonParseException e) {
                return json.contains(TYPE) || json.contains("\"directory\"") && json.contains("\"signature\"");
            }
        } catch (IOException e) {
            return false;
        }
    }

    /// Empty for absent configuration or another provider. Unreadable state is an error, never a default binding.
    public Optional<PackPublication> load() throws IOException {
        return read().map(Installed::publication);
    }

    /// Local history and the publication are read from one atomic file generation.
    @NotNullByDefault
    record Installed(PackPublication publication, State state, @Nullable UUID transaction) {
    }

    /// P4 records lack local history. New records require both state and transaction identity.
    Optional<Installed> read() throws IOException {
        if (!Files.isDirectory(file.getParent(), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Invalid instance directory");
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS))
            return Optional.empty();
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Invalid modpack configuration target");
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_CONFIG + 1);
            if (bytes.length > MAX_CONFIG)
                throw new IOException("Modpack configuration too large");
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            @Nullable JsonObject root = JSON.fromJson(json, JsonObject.class);
            if (root == null || !root.has("manifest") || root.get("manifest").isJsonNull())
                throw new IOException("Incomplete modpack configuration");
            if (!TYPE.equals(string(root, "type"))) {
                if (root.get("manifest").isJsonObject()) {
                    JsonObject data = root.getAsJsonObject("manifest");
                    if (data.has("directory") && data.has("signature") && data.has("json"))
                        throw new IOException("Inconsistent server pack configuration type");
                }
                return Optional.empty();
            }
            JsonObject data = root.getAsJsonObject("manifest");
            URI directory = URI.create(string(data, "directory"));
            byte[] signature = Base64.getDecoder().decode(string(data, "signature"));
            PackPublication installed = trust.verify(directory, string(data, "json").getBytes(StandardCharsets.UTF_8), signature);
            if (!installed.manifest().id().equals(string(data, "id"))
                    || !installed.manifest().name().equals(string(root, "name"))
                    || !installed.manifest().version().equals(string(root, "version")))
                throw new IOException("Installed pack metadata mismatch");
            if (!data.has("state") && !data.has("transaction"))
                return Optional.of(new Installed(installed, State.EMPTY, null));
            UUID transaction = UUID.fromString(string(data, "transaction"));
            try {
                State state = JSON.fromJson(data.get("state"), State.class);
                if (state == null)
                    throw new IOException("Missing local pack state");
                return Optional.of(new Installed(installed, state, transaction));
            } catch (RuntimeException e) {
                // Gson wraps rejected record constructor arguments in RuntimeException.
                throw new IOException("Invalid local pack state", e);
            }
        } catch (JsonParseException | IllegalArgumentException | ClassCastException e) {
            throw new IOException("Malformed modpack configuration");
        }
    }

    /// Does not coerce missing, numeric or null fields to strings.
    private static String string(JsonObject object, String key) throws IOException {
        if (!object.has(key) || !object.get(key).isJsonPrimitive() || !object.getAsJsonPrimitive(key).isString()
                || object.get(key).getAsString().isBlank())
            throw new IOException("Invalid modpack configuration field: " + key);
        return object.get(key).getAsString();
    }

    /// Commits only after the caller has installed the publication. Never adopts a foreign instance.
    public void saveInstalled(PackPublication candidate) throws IOException {
        saveInstalled(candidate, null, State.EMPTY);
    }

    /// Publish history and the commit decision together, including repairs at the same revision.
    void saveInstalled(PackPublication candidate, @Nullable UUID transaction, State state) throws IOException {
        PackPublication verified = trust.reverify(candidate);
        synchronized (WRITE_LOCK) {
            Optional<Installed> current = read();
            if (current.isPresent()) {
                PackTrust.checkSuccessor(current.get().publication(), verified);
                if (transaction == null && !current.get().publication().manifest().game().equals(verified.manifest().game()))
                    throw new IOException("Loader change requires a transaction");
            } else if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Another modpack already owns this instance");

            JsonObject data = new JsonObject();
            data.addProperty("directory", verified.directory().toString());
            data.addProperty("id", verified.manifest().id());
            data.addProperty("json", verified.json());
            data.addProperty("signature", verified.signature());
            if (transaction != null) {
                data.addProperty("transaction", transaction.toString());
                data.add("state", JSON.toJsonTree(state));
            } else if (current.isPresent() && current.get().transaction() != null) {
                throw new IOException("Existing pack requires a transaction");
            }
            var pack = verified.manifest();
            var config = new ModpackConfiguration<>(data, TYPE, pack.name(), pack.version(), List.of());
            byte[] bytes = JSON.toJson(config).getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_CONFIG)
                throw new IOException("Modpack configuration too large");

            Path temp = Files.createTempFile(file.getParent(), ".yanyuge-pack-", ".tmp");
            try {
                Files.write(temp, bytes, java.nio.file.StandardOpenOption.SYNC);
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }
}
