// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.manifest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jackhuang.hmcl.game.GameComponentType;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static xin.yanyuge.launcher.modpack.manifest.PackManifest.*;

/// In-memory protocol tests. All hosts and file names are synthetic.
@NotNullByDefault
class PackManifestParserTest {
    /// Synthetic lowercase SHA-256 representation.
    private static final String HASH = "ab".repeat(32);

    /// Two kinds of entries and all three download protocols, without disk fixtures.
    private static final String JSON = """
            {
              "schemaVersion":1,"id":"test","name":"测试","version":"preview","revision":0,
              "game":{"minecraft":"1.20.1","loader":{"type":"forge","version":"47.3.0"}},
              "files":[
                {"path":"mods/test.jar","kind":"mod","modIds":["test","test_api"],"required":false,
                 "policy":"managed","size":3000000000,"sha256":"%s","sources":[
                   {"type":"modrinth","projectId":"p","versionId":"v","url":"https://example.com/a"},
                   {"type":"curseforge","projectId":1,"fileId":2}]},
                {"path":"config/example.toml","kind":"config","policy":"preserve","size":0,
                 "sha256":"%s","sources":[{"type":"http","url":"files/a"}]}
              ]
            }
            """.formatted(HASH, HASH);

    /// Checks optional metadata, typed coordinates, large sizes and immutable snapshots.
    @Test
    void snapshot() {
        PackManifest pack = PackManifestParser.parse(JSON);
        assertEquals("测试", pack.name());
        assertNull(pack.publishedAt());
        assertNull(pack.changelog());
        assertEquals(new Game("1.20.1", GameComponentType.FORGE, "47.3.0"), pack.game());
        Entry mod = pack.files().get(0);
        assertEquals(List.of("test", "test_api"), mod.modIds());
        assertFalse(mod.required());
        assertEquals(3000000000L, mod.size());
        assertEquals("v", assertInstanceOf(Modrinth.class, mod.sources().get(0)).versionId());
        assertEquals(new CurseForge(1, 2, null), mod.sources().get(1));
        Entry config = pack.files().get(1);
        assertEquals(Policy.PRESERVE, config.policy());
        assertFalse(assertInstanceOf(Http.class, config.sources().get(0)).url().isAbsolute());
        assertThrows(UnsupportedOperationException.class, pack.files()::clear);
        assertThrows(UnsupportedOperationException.class, mod.sources()::clear);
        assertThrows(UnsupportedOperationException.class, mod.modIds()::clear);
    }

    /// Supports required mods, timestamps with offsets and absolute file hosts.
    @Test
    void metadata() {
        PackManifest pack = PackManifestParser.parse(JSON.replace("false", "true")
                .replace("preserve", "once").replace("files/a", "https://example.org/b")
                .replace(HASH, HASH.toUpperCase(java.util.Locale.ROOT))
                .replace("\"revision\":0", """
                        "revision":4,"publishedAt":"2026-01-01T01:02:03+08:00","changelog":"changes"
                        """));
        assertNotNull(pack.publishedAt());
        assertEquals("changes", pack.changelog());
        assertTrue(pack.files().get(0).required());
        assertEquals(HASH, pack.files().get(0).sha256());
        assertEquals(Policy.ONCE, pack.files().get(1).policy());
    }

    /// Replaces a known fixture fragment and verifies the diagnostic points to the rejected field.
    private static void reject(String fragment, String replacement, String field) {
        assertTrue(JSON.contains(fragment));
        var error = assertThrows(IllegalArgumentException.class,
                () -> PackManifestParser.parse(JSON.replace(fragment, replacement)));
        assertTrue(error.getMessage().contains(field), error::getMessage);
    }

    /// Rejects incorrect types, missing values, unsupported components and malformed coordinates.
    @Test
    void fields() {
        reject("\"schemaVersion\":1", "\"schemaVersion\":2", "schemaVersion");
        reject("\"id\":\"test\",", "", "id");
        reject("\"测试\"", "null", "name");
        reject("preview", "  ", "version");
        reject("\"revision\":0", "\"revision\":1.5", "revision");
        reject("\"revision\":0", "\"revision\":-1", "revision");
        reject("\"revision\":0", "\"revision\":0,\"publishedAt\":\"2026-01-01\"", "publishedAt");
        reject("\"forge\"", "\"game\"", "loader.type");
        reject("\"forge\"", "\"unknown\"", "loader.type");
        reject("\"forge\"", "\"fabric-api\"", "loader.type");
        reject("1.20.1", "", "minecraft");
        reject("47.3.0", "", "loader.version");
        reject("3000000000", "9223372036854775808", "size");
        reject("3000000000", "-1", "size");
        reject("3000000000", "\"1\"", "size");
        reject(HASH, "aa", "sha256");
        reject(HASH, "x".repeat(64), "sha256");
        reject("preserve", "overwrite", "policy");
        reject("managed", "once", "policy");
        reject("\"config\"", "\"unknown\"", "kind");
        reject("false", "\"false\"", "required");
        reject("\"required\":false,", "", "required");
        reject("\"test\",\"test_api\"", "", "modIds");
        reject("\"test_api\"", "null", "modIds");
        reject("\"projectId\":\"p\"", "\"projectId\":1", "projectId");
        reject("\"fileId\":2", "\"fileId\":\"2\"", "fileId");
        reject("\"fileId\":2", "\"fileId\":0", "fileId");
        reject("\"versionId\":\"v\"", "\"versionId\":null", "versionId");
        reject("\"http\"", "\"storage\"", "type");
        reject("{\"type\":\"http\",\"url\":\"files/a\"}", "", "sources");
    }

    /// The entire input must be one strict document without shadowed members.
    @Test
    void syntax() {
        for (String input : List.of("", "null", "[]", "{", JSON + "{}", "// comment\n" + JSON,
                JSON.replaceFirst("\\{", "{\"id\":\"another\","), JSON.replace("false", "False"),
                "[".repeat(100) + "]".repeat(100))) {
            assertThrows(IllegalArgumentException.class, () -> PackManifestParser.parse(input));
        }
    }

    /// Rejects Windows aliases even when the test suite is run on a different operating system.
    @ParameterizedTest
    @ValueSource(strings = {"../a", "/a", "C:/a", "C:a", "\\\\host\\share", "mods\\test.jar",
            "a/../x", "a/./x", "a//b", "a/", "mods/CON.jar", "mods/file.", "mods/file ",
            "mods/a:b", "mods/a\u0000", "saves/a", "Logs/test", "screenshots/a", "modpack.json",
            "mods/test.jar", "MODS/TEST.jar", "mods", "mods/test.jar/child"})
    void paths(String path) {
        JsonObject root = JsonParser.parseString(JSON).getAsJsonObject();
        root.getAsJsonArray("files").get(1).getAsJsonObject().addProperty("path", path);
        assertThrows(IllegalArgumentException.class, () -> PackManifestParser.parse(root.toString()));
    }

    /// Relative sources stay below the subscription directory. URL secrets stay out of diagnostics.
    @ParameterizedTest
    @ValueSource(strings = {"../a", "./file", "/root", "//host/a", "https:///missing", "file:///a",
            "http://example.com/a", "%2e%2e/a", "%252e%252e/a", "a%2Fb", "a%5Cb", "?query",
            "https://user@example.com/a", "https://example.com:99999/a", "a b"})
    void urls(String url) {
        var error = assertThrows(IllegalArgumentException.class,
                () -> PackManifestParser.parse(JSON.replace("files/a", url + "?private")));
        assertFalse(error.getMessage().contains("private"));
    }
}
