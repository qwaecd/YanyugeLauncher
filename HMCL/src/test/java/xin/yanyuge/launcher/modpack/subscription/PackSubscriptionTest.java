// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import xin.yanyuge.launcher.modpack.publication.PackPublication;

import com.google.gson.JsonObject;
import org.jackhuang.hmcl.download.DefaultCacheRepository;
import org.jackhuang.hmcl.download.DownloadProvider;
import org.jackhuang.hmcl.modpack.ModpackConfiguration;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jackhuang.hmcl.util.gson.JsonUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import xin.yanyuge.launcher.modpack.download.PackDownloads;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/// Transport, signature, subscription persistence and publication staging.
@NotNullByDefault
class PackSubscriptionTest extends PackFixture {
    /// Initialize the isolated signing and loopback fixture.
    PackSubscriptionTest() throws Exception {
    }

    /// Cross-checks a Node.js-generated vector, including byte and directory binding.
    @Test
    void interoperability() throws Exception {
        String key = VECTOR_KEY;
        byte[] signature = Base64.getDecoder().decode(
                "FZChUNJ4w8V02XuAlumUURciofJsIVP2D9hzAE0MykH/B569abbYD/W1vIiSwCBt9E4CUvteNKAnTt9rrq4cCA==");
        URI url = URI.create("https://packs.example.com/main/");
        PackTrust ring = PackTrust.development(List.of(encoded(signer), key), false);
        byte[] bytes = VECTOR.getBytes(StandardCharsets.UTF_8);
        assertEquals("test", ring.verify(url, bytes, signature).manifest().id());
        assertThrows(IOException.class, () -> ring.verify(url.resolve("/pre-test/"), bytes, signature));
        assertThrows(IOException.class, () -> ring.verify(url, (VECTOR + "\n").getBytes(StandardCharsets.UTF_8), signature));
        assertThrows(IOException.class, () -> trust.verify(url, bytes, signature));
    }

    /// No request leaves the client for an invalid directory.
    @ParameterizedTest
    @ValueSource(strings = {"http://example.com/main/", "http://localhost/main/", "file:///main/",
            "https://example.com/main", "https://example.com/a/../main/", "https://example.com/%2e%2e/",
            "https://example.com/main/?x", "https://user@example.com/main/", "https://example.com/main/#fragment"})
    void invalidDirectory(String url) {
        assertThrows(IOException.class, () -> client.fetch(URI.create(url)));
        assertEquals(0, requests.get());
    }

    /// Neither HTTPS-only mode nor a redirect may reach a plain HTTP target.
    @Test
    void transport() throws Exception {
        PackClient secure = new PackClient(PackTrust.development(List.of(encoded(signer)), false));
        assertThrows(IOException.class, () -> secure.fetch(main));
        assertEquals(0, requests.get());
        assertThrows(IOException.class, () -> client.fetch(main.resolve("/redirect/")));
        assertEquals(1, requests.get());
        assertThrows(IOException.class, () -> client.fetch(main));
        publish(main, VECTOR);
        responses.put("/main/manifest.json.sig", new byte[65]);
        assertThrows(IOException.class, () -> client.fetch(main));
        responses.put("/main/manifest.json", new byte[PackTrust.MAX_BYTES + 1]);
        assertThrows(IOException.class, () -> client.fetch(main));
        PackClient shortBudget = new PackClient(trust, Duration.ofMillis(100));
        assertThrows(HttpTimeoutException.class, () -> shortBudget.fetch(main.resolve("/slow/")));
    }

    /// Malformed JSON is only parsed after signature verification.
    @Test
    void verificationOrder() throws Exception {
        publish(main, VECTOR);
        responses.put("/main/manifest.json", new byte[]{'{'});
        assertTrue(assertThrows(IOException.class, () -> client.fetch(main)).getMessage().contains("signature"));
        publish(main, "{");
        assertTrue(assertThrows(IOException.class, () -> client.fetch(main)).getMessage().contains("manifest"));
        responses.remove("/main/manifest.json.sig");
        assertThrows(IOException.class, () -> client.fetch(main));
    }

    /// Separate paths and instance names survive restart. Checking alone cannot commit an update.
    @Test
    void subscriptions(@TempDir Path root) throws Exception {
        URI preview = main.resolve("/pre-test/");
        publish(main, VECTOR.replace("Test", "测试"));
        publish(preview, VECTOR.replace("test", "preview"));
        Path first = Files.createDirectory(root.resolve("first"));
        Path second = Files.createDirectory(root.resolve("second")).resolve("modpack.json");
        new PackSubscriptions(first.resolve("modpack.json"), trust).saveInstalled(client.fetch(main));
        PackSubscriptions other = new PackSubscriptions(second, trust);
        other.saveInstalled(client.fetch(preview));
        Path renamed = Files.move(first, root.resolve("renamed")).resolve("modpack.json");
        PackSubscriptions store = new PackSubscriptions(renamed, trust);
        var current = store.load().orElseThrow();
        assertEquals(main, current.directory());
        assertEquals("测试", current.manifest().name());
        assertEquals("YanyugeServer", JsonUtils.fromJsonFile(renamed,
                ModpackConfiguration.typeOf(JsonObject.class)).getType());
        assertEquals(preview, client.check(other.load().orElseThrow()).directory());
        assertThrows(IOException.class, () -> store.saveInstalled(other.load().orElseThrow()));
        publish(main, VECTOR.replace("\"revision\":1", "\"revision\":3"));
        var next = client.check(current);
        assertEquals(3, next.manifest().revision());
        assertEquals(current, store.load().orElseThrow());
        store.saveInstalled(next);
        assertEquals(next, store.load().orElseThrow());
        assertThrows(IOException.class, () -> store.saveInstalled(current));
        assertEquals(1, other.load().orElseThrow().manifest().revision());
    }

    /// Valid signatures cannot authorize an incompatible successor or reuse a revision for new bytes.
    @Test
    void incompatible() throws Exception {
        publish(main, VECTOR);
        var installed = client.fetch(main);
        assertEquals(installed, client.check(installed));
        String newer = VECTOR.replace("\"revision\":1", "\"revision\":2");
        for (String json : List.of(VECTOR.replace("\"revision\":1", "\"revision\":0"),
                VECTOR + " ", newer.replace("test", "another"), newer.replace("forge", "fabric"),
                VECTOR.replace("47", "48"), newer.replace("1.20.1", "1.21"))) {
            publish(main, json);
            assertThrows(IOException.class, () -> client.check(installed));
        }
    }

    /// A higher revision changes only one supported pin. A standalone envelope write cannot install it.
    @ParameterizedTest
    @ValueSource(strings = {"neoforge", "fabric", "forge", "quilt", "legacyfabric", "liteloader", "cleanroom"})
    void loaderPolicy(String type, @TempDir Path root) throws Exception {
        var vector = VECTOR.replace("forge", type);
        publish(main, vector);
        var installed = client.fetch(main);
        var store = new PackSubscriptions(root.resolve("modpack.cfg"), trust);
        store.saveInstalled(installed);
        publish(main, vector.replace("\"revision\":1", "\"revision\":2").replace("47", "46"));
        if (List.of("neoforge", "fabric", "forge").contains(type)) {
            var candidate = client.check(installed);
            assertEquals("46", candidate.manifest().game().loaderVersion());
            assertThrows(IOException.class, () -> store.saveInstalled(candidate));
        } else {
            assertThrows(IOException.class, () -> client.check(installed));
        }
        assertEquals(installed, store.load().orElseThrow());
    }

    /// Missing, foreign and corrupt state stay distinct. No failed write replaces the existing file.
    @Test
    void ownership(@TempDir Path root) throws Exception {
        Path file = root.resolve("modpack.json");
        PackSubscriptions store = new PackSubscriptions(file, trust);
        assertTrue(store.load().isEmpty());
        publish(main, VECTOR);
        var publication = client.fetch(main);
        String foreign = "{\"type\":\"Server\",\"manifest\":{}}";
        Files.writeString(file, foreign);
        assertTrue(store.load().isEmpty());
        assertThrows(IOException.class, () -> store.saveInstalled(publication));
        assertEquals(foreign, Files.readString(file));
        Files.writeString(file, "{");
        assertThrows(IOException.class, store::load);
        assertThrows(IOException.class, () -> store.saveInstalled(publication));
        assertEquals("{", Files.readString(file));
        Files.delete(file);
        store.saveInstalled(publication);
        String saved = Files.readString(file);
        for (String broken : List.of(saved.replace("/main/", "/pre-test/"), saved.replace("Test", "Other"),
                saved.replace("YanyugeServer", "Server"), saved.replace("\"version\":\"v1\"", "\"version\":\"v2\""),
                saved.replace("\"id\":\"test\"", "\"id\":\"other\""), saved.replace("\"signature\"", "\"missing\""))) {
            assertNotEquals(saved, broken);
            Files.writeString(file, broken);
            assertThrows(IOException.class, store::load);
        }
    }

    /// Reloads the original signed file list and rejects a different trust set at commit time.
    @Test
    void retainedFiles(@TempDir Path root) throws Exception {
        String json = VECTOR.replace("[]", """
                [{"path":"mods/a.jar","kind":"mod","policy":"managed","required":false,
                "modIds":["a","b"],"size":42,"sha256":"%s",
                "sources":[{"type":"http","url":"files/a.jar"}]}]
                """.formatted("ab".repeat(32)));
        publish(main, json);
        var candidate = client.fetch(main);
        Path file = root.resolve("modpack.json");
        KeyPair other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        PackTrust wrong = PackTrust.development(List.of(encoded(other)), true);
        PackSubscriptions untrusted = new PackSubscriptions(file, wrong);
        assertThrows(IOException.class, () -> untrusted.saveInstalled(candidate));
        assertTrue(Files.notExists(file));
        new PackSubscriptions(file, trust).saveInstalled(candidate);
        assertThrows(IOException.class, untrusted::load);
        var loaded = new PackSubscriptions(file, trust).load().orElseThrow();
        assertEquals(candidate, loaded);
        assertEquals(List.of("a", "b"), loaded.manifest().files().get(0).modIds());
    }

    /// P3 stages a verified relative payload without committing or altering the subscription.
    @Test
    void stagePublication(@TempDir Path root) throws Exception {
        byte[] payload = "fixture".getBytes(StandardCharsets.UTF_8);
        responses.put("/main/files/config", payload);
        publish(main, VECTOR.replace("[]", """
                [{"path":"config/test.toml","kind":"config","policy":"preserve","size":7,
                "sha256":"%s","sources":[{"type":"http","url":"files/config"}]}]
                """.formatted(DigestUtils.digestToString("SHA-256", payload))));
        var publication = client.fetch(main);
        var provider = new DownloadProvider();
        var cache = new DefaultCacheRepository(root.resolve("common"));
        var batch = new PackDownloads(provider, cache, trust, publication);
        Path staging = Files.createDirectory(root.resolve("staging"));
        Path staged = batch.stage(publication.manifest().files().get(0), staging, null).run();
        assertArrayEquals(payload, Files.readAllBytes(staged));
        assertEquals(3, requests.get());
        assertTrue(Files.notExists(root.resolve("modpack.json")));
        assertTrue(Files.notExists(root.resolve("config")));
        var forged = new PackPublication(main, VECTOR, publication.signature(), publication.manifest());
        assertThrows(IOException.class, () -> new PackDownloads(provider, cache, trust, forged));
    }
}
