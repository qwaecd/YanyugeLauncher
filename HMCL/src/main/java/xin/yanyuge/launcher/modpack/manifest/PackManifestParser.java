// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.manifest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.jackhuang.hmcl.game.GameComponentType;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static xin.yanyuge.launcher.modpack.manifest.PackManifest.*;

/// Strict v1 decoder. Does not access the network, filesystem or user settings.
@NotNullByDefault
public final class PackManifestParser {
    /// Exact SHA-256 encoding, independent of letter case.
    private static final Pattern DIGEST = Pattern.compile("[0-9a-fA-F]{64}");

    /// No parser state is shared between calls.
    private PackManifestParser() {
    }

    /// Decodes one complete document. Callers are responsible for verifying its signature first.
    ///
    /// @throws IllegalArgumentException if the JSON syntax or v1 structure is invalid
    public static PackManifest parse(String json) {
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement root = read(reader, 0);
            if (reader.peek() != JsonToken.END_DOCUMENT)
                throw new IllegalArgumentException("Trailing JSON content");
            return new Fields(root, "$").manifest();
        } catch (IOException | JsonParseException e) {
            throw new IllegalArgumentException("Invalid manifest JSON");
        }
    }

    /// Rejects duplicate members before a JSON tree can silently overwrite them.
    private static JsonElement read(JsonReader reader, int depth) throws IOException {
        if (depth > 16)
            throw new IllegalArgumentException("Manifest nesting too deep");
        return switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                reader.beginObject();
                JsonObject object = new JsonObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (object.has(name))
                        throw new IllegalArgumentException("Duplicate JSON member");
                    object.add(name, read(reader, depth + 1));
                }
                reader.endObject();
                yield object;
            }
            case BEGIN_ARRAY -> {
                reader.beginArray();
                JsonArray array = new JsonArray();
                while (reader.hasNext())
                    array.add(read(reader, depth + 1));
                reader.endArray();
                yield array;
            }
            case STRING, NUMBER, BOOLEAN, NULL -> JsonParser.parseReader(reader);
            default -> throw new IllegalArgumentException("Expected JSON value");
        };
    }

    /// Object reader retaining only schema-defined paths in error messages.
    @NotNullByDefault
    private record Fields(JsonObject object, String path) {
        /// Requires an object at this position.
        Fields(JsonElement value, String path) {
            this(asObject(value, path), path);
        }

        /// Avoids Gson coercions and unhelpful cast failures.
        private static JsonObject asObject(JsonElement value, String path) {
            if (!value.isJsonObject())
                throw new IllegalArgumentException(path + ": expected object");
            return value.getAsJsonObject();
        }

        /// Names the failed field without including its potentially sensitive value.
        private IllegalArgumentException invalid(String key) {
            return new IllegalArgumentException(path + "." + key + ": invalid or missing value");
        }

        /// Reads a mandatory member. Explicit null never substitutes for absence.
        private JsonElement get(String key) {
            @Nullable JsonElement value = object.get(key);
            if (value == null || value.isJsonNull())
                throw invalid(key);
            return value;
        }

        /// Reads a nonblank JSON string, also used for individual mod IDs.
        private String string(JsonElement value, String key) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || value.getAsString().isBlank())
                throw invalid(key);
            return value.getAsString();
        }

        /// Reads a mandatory string field.
        private String text(String key) {
            return string(get(key), key);
        }

        /// Rejects quoted numbers, decimal notation and values outside the signed long range.
        private long integer(String key) {
            JsonElement value = get(key);
            if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
                try {
                    return Long.parseLong(value.getAsString());
                } catch (NumberFormatException ignored) {
                    // Report the field rather than the supplied numeric literal.
                }
            }
            throw invalid(key);
        }

        /// Checks platform IDs before passing them to HMCL's integer-based file APIs.
        private int platformId(String key) {
            long id = integer(key);
            if (id <= 0 || id > Integer.MAX_VALUE)
                throw invalid(key);
            return (int) id;
        }

        /// Extracts a typed array, requiring at least one item unless it is the entire file set.
        private JsonArray array(String key) {
            JsonElement value = get(key);
            if (!value.isJsonArray() || (!key.equals("files") && value.getAsJsonArray().isEmpty()))
                throw invalid(key);
            return value.getAsJsonArray();
        }

        /// Reads a nested object with its diagnostic path.
        private Fields child(String key) {
            return new Fields(get(key), path + "." + key);
        }

        /// Decodes a snapshot and detects duplicate and file-versus-directory target conflicts.
        private PackManifest manifest() {
            if (integer("schemaVersion") != 1)
                throw invalid("schemaVersion");
            long revision = integer("revision");
            if (revision < 0)
                throw invalid("revision");
            @Nullable OffsetDateTime published = null;
            if (object.has("publishedAt")) {
                try {
                    published = OffsetDateTime.parse(text("publishedAt"));
                } catch (DateTimeParseException e) {
                    throw invalid("publishedAt");
                }
            }
            Fields game = child("game");
            Fields loader = game.child("loader");
            @Nullable GameComponentType type = GameComponentType.fromPatchId(loader.text("type"));
            if (type == null || !type.isModLoader())
                throw loader.invalid("type");
            Game components = new Game(game.text("minecraft"), type, loader.text("version"));
            List<Entry> files = new ArrayList<>();
            var targets = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            for (JsonElement item : array("files")) {
                Fields file = new Fields(item, "$.files[" + files.size() + "]");
                Entry entry = file.entry();
                if (!targets.add(entry.path()))
                    throw file.invalid("path");
                files.add(entry);
            }
            for (String target : targets) {
                for (int i = target.indexOf('/'); i >= 0; i = target.indexOf('/', i + 1)) {
                    if (targets.contains(target.substring(0, i)))
                        throw new IllegalArgumentException("$.files: file and directory paths conflict");
                }
            }
            return new PackManifest(1, text("id"), text("name"), text("version"), revision, published,
                    object.has("changelog") ? text("changelog") : null, components, files);
        }

        /// Decodes exact lowercase wire names without accepting aliases.
        private <T extends Enum<T>> T category(String key, Class<T> type) {
            String value = text(key);
            for (T option : type.getEnumConstants()) {
                if (option.name().toLowerCase(Locale.ROOT).equals(value))
                    return option;
            }
            throw invalid(key);
        }

        /// Checks file metadata and requires explicit mod ownership on mod archives.
        private Entry entry() {
            String target = text("path");
            if (!PackPaths.validTarget(target))
                throw invalid("path");
            Kind kind = category("kind", Kind.class);
            Policy policy = category("policy", Policy.class);
            List<String> ids = new ArrayList<>();
            boolean required = false;
            if (kind == Kind.MOD) {
                if (policy != Policy.MANAGED)
                    throw invalid("policy");
                for (JsonElement id : array("modIds"))
                    ids.add(string(id, "modIds"));
                JsonElement flag = get("required");
                if (!flag.isJsonPrimitive() || !flag.getAsJsonPrimitive().isBoolean())
                    throw invalid("required");
                required = flag.getAsBoolean();
            } else if (object.has("modIds") || object.has("required")) {
                throw invalid("kind");
            }
            long size = integer("size");
            if (size < 0)
                throw invalid("size");
            String hash = text("sha256");
            if (!DIGEST.matcher(hash).matches())
                throw invalid("sha256");
            List<Source> sources = new ArrayList<>();
            for (JsonElement source : array("sources"))
                sources.add(new Fields(source, path + ".sources[" + sources.size() + "]").source());
            return new Entry(target, kind, ids, required, policy, size, hash.toLowerCase(Locale.ROOT), sources);
        }

        /// Reads an optional absolute direct link for a known platform.
        private @Nullable URI platformUrl() {
            return object.has("url") ? PackPaths.source(text("url"), false, path + ".url") : null;
        }

        /// Reads only the fields belonging to the selected download protocol.
        private Source source() {
            return switch (text("type")) {
                case "http" -> new Http(PackPaths.source(text("url"), true, path + ".url"));
                case "modrinth" -> new Modrinth(text("projectId"), text("versionId"), platformUrl());
                case "curseforge" -> new CurseForge(platformId("projectId"), platformId("fileId"), platformUrl());
                default -> throw invalid("type");
            };
        }
    }
}
