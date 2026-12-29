// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import xin.yanyuge.launcher.modpack.publication.PackPublication;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.jackhuang.hmcl.download.DefaultCacheRepository;
import org.jackhuang.hmcl.download.DownloadProvider;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import xin.yanyuge.launcher.Distribution;
import xin.yanyuge.launcher.modpack.download.PackDownloads;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import static java.nio.charset.StandardCharsets.UTF_8;

import static org.junit.jupiter.api.Assertions.*;

/// Opt-in file-only interoperability check with an explicitly supplied standalone publisher JAR.
@NotNullByDefault
@EnabledIfEnvironmentVariable(named = "YANYUGE_TEST_PUBLISHER_JAR", matches = ".+")
class PublisherInteropTest {
    /// Runs the external tool with synthetic input, isolated keys and an ephemeral loopback subscription.
    @Test
    void fetchDownloadAndUpdate(@TempDir Path root) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/main/");
        Path output = root.resolve("staging/main");
        server.createContext("/main/", exchange -> {
            try (exchange) {
                Path file = output.resolve(exchange.getRequestURI().getPath().substring(6)).normalize();
                if (!file.startsWith(output) || !Files.isRegularFile(file)) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                exchange.sendResponseHeaders(200, Files.size(file));
                Files.copy(file, exchange.getResponseBody());
            }
        });
        server.start();
        try {
            run(root, "init");
            String key = JsonParser.parseString(run(root, "keygen", "--output", "keys", "--json"))
                    .getAsJsonObject().getAsJsonObject("data").get("publicKey").getAsString();
            Path config = root.resolve("publisher.toml");
            Files.writeString(config, "development = true\n" + Files.readString(config)
                    .replace("https://packs.example.com/main/", base.toString())
                    .replace("verification = \"storage\"", "verification = \"public\"")
                    .replace("\"kubejs\"]", "\"kubejs\", \"resourcepacks\"]")
                    .replace("private_key_env = \"PACK_PRIVATE_KEY_PATH\"", "private_key_file = \"keys/private-key.pem\""));
            Files.createDirectories(root.resolve("client/mods"));
            Files.createDirectories(root.resolve("client/kubejs"));
            Path input = Files.createDirectories(root.resolve("client/config")).resolve("示例.toml");
            Files.writeString(input, "value = 1");
            Files.writeString(root.resolve("client/config/extra.toml"), "extra = true");
            Files.writeString(Files.createDirectories(root.resolve("client/resourcepacks")).resolve("test.zip"), "resource");
            Path local = root.resolve("client/mods/local.jar");
            mod(local, "internal", false, root);
            Path optional = root.resolve("client/mods/optional.jar");
            mod(optional, "example_optional", true, root);
            String other = mod(root.resolve("client/mods/other.jar"), "other", true, root);
            run(root, "build", "--offline");
            publish(root, 4);
            var source = PackSettings.Subscription.parse(base.toString(), Files.readString(root.resolve("keys/public-key.pem")));
            assertEquals(key, source.publicKey());
            var trust = Distribution.DEVELOPMENT ? PackTrust.custom(source) : PackTrust.development(List.of(key), true);
            if (Distribution.DEVELOPMENT)
                assertTrue(PackSettingsPane.preview(source).contains("revision 1"));
            var client = new PackClient(trust);
            var first = client.fetch(base);
            assertEquals(1, first.manifest().revision());
            assertEquals(6, first.manifest().files().size());
            assertTrue(Files.notExists(output.resolve("files/sha256/" + other.substring(0, 2) + "/" + other)));
            assertFalse(first.manifest().files().stream().filter(f -> f.path().equals("mods/optional.jar"))
                    .findFirst().orElseThrow().required());
            var downloads = new PackDownloads(new DownloadProvider(), new DefaultCacheRepository(root.resolve("cache")),
                    trust, first);
            Path staged = downloads.stage(first.manifest().files().stream()
                    .filter(f -> f.path().equals("config/示例.toml")).findFirst().orElseThrow(), Files.createDirectory(root.resolve("stage")), null).run();
            assertArrayEquals(Files.readAllBytes(input), Files.readAllBytes(staged));
            Files.writeString(input, "value = 2");
            String original = Files.readString(config);
            Files.writeString(config, original.replace("optional = [\"example_optional\"]", "optional = []")
                    .replace("loader_version = \"21.1.233\"", "loader_version = \"21.1.234\""));
            byte @Unmodifiable [] saved = Files.readAllBytes(optional);
            Files.delete(optional);
            Path mod = root.resolve("client/mods/test.jar");
            String hash = mod(mod, "added", true, root);
            run(root, "build", "--offline", "--version", "v2");
            publish(root, 1);
            var second = client.check(first);
            assertEquals("21.1.234", second.manifest().game().loaderVersion());
            assertEquals(2, second.manifest().revision());
            assertEquals("v2", second.manifest().version());
            assertEquals(6, second.manifest().files().size());
            var external = second.manifest().files().stream().filter(f -> f.path().equals("mods/test.jar"))
                    .findFirst().orElseThrow();
            assertEquals(hash, external.sha256());
            assertEquals(2, external.sources().size());
            assertTrue(external.required());
            assertTrue(Files.notExists(output.resolve("files/sha256/" + hash.substring(0, 2) + "/" + hash)));
            Files.writeString(input, "value = 3");
            run(root, "build", "--offline", "--version", "v3");
            publish(root, 1);
            publish(root, 0);
            var third = client.check(second);
            assertEquals(3, third.manifest().revision());
            Files.writeString(input, "value = 1");
            Files.delete(mod);
            Files.write(optional, saved);
            Files.writeString(config, original);
            run(root, "build", "--offline", "--version", "v4");
            publish(root, 0);
            var restored = client.check(third);
            assertEquals(first.manifest().game(), restored.manifest().game());
            assertEquals(4, restored.manifest().revision());
            assertEquals(first.manifest().files(), restored.manifest().files());
            if (Distribution.DEVELOPMENT)
                editInstalledPack(root, trust, restored);
        } finally {
            server.stop(0);
        }
    }

    /// The standalone publisher must accept the launcher's real metadata, then leave that installation intact.
    private static void editInstalledPack(Path root, PackTrust trust, PackPublication installed) throws Exception {
        Path folder = Files.createDirectories(root.resolve("versions/Editor"));
        Files.writeString(folder.resolve("Editor.json"), """
                {"mainClass":"fixture.Main","root":true,"patches":[{"id":"game","version":"1.21.1"},{"id":"neoforge","version":"21.1.233"}]}""");
        for (var file : installed.manifest().files()) {
            Path destination = folder.resolve(file.path());
            Files.createDirectories(destination.getParent());
            Files.copy(root.resolve("client").resolve(file.path()), destination);
        }
        var repository = new PackWorkspace(root.resolve("versions"));
        repository.refresh();
        var instance = repository.getInstance(new GameInstanceID("Editor"));
        var subscriptions = new PackSubscriptions(instance, trust);
        subscriptions.saveInstalled(installed);
        PackAuthoring.set(instance, trust, true);
        run(root, "instance", "--input", folder.toString());
        var plan = JsonParser.parseString(run(root, "sync", "--json")).getAsJsonObject().getAsJsonObject("data");
        assertEquals("Editor", plan.getAsJsonObject("instance").get("name").getAsString());
        assertEquals("4", plan.get("baseRevision").getAsString());
        assertEquals(0, plan.get("conflicts").getAsInt());
        run(root, "sync", "--apply", "--plan", plan.get("plan").getAsString());
        assertEquals(installed, subscriptions.load().orElseThrow());
        assertTrue(PackAuthoring.active(instance, installed));
        Files.writeString(folder.resolve("config/editor.toml"), "enabled = true");
        run(root, "build", "--offline", "--version", "v5");
        assertTrue(Files.readString(root.resolve("dist/staging/manifest.json")).contains("config/editor.toml"));
        run(root, "instance", "--unbind");
        PackAuthoring.set(instance, trust, false);
    }

    /// Exercise the real commit and anonymous verification path with the standalone JAR.
    private static void publish(Path root, int objects) throws Exception {
        var result = JsonParser.parseString(run(root, "publish", "--json")).getAsJsonObject().getAsJsonObject("data");
        assertEquals("PUBLISHED", result.get("state").getAsString());
        assertEquals(objects, result.get("uploadObjects").getAsInt());
    }

    /// Create a synthetic mod and optional public platform cache entries.
    private static String mod(Path mod, String id, boolean cached, Path root) throws Exception {
        try (var zip = new ZipOutputStream(Files.newOutputStream(mod))) {
            zip.putNextEntry(new ZipEntry("fabric.mod.json"));
            zip.write(("{\"id\":\"" + id + "\"}").getBytes(UTF_8));
        }
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(mod)));
        Path shard = Files.createDirectories(root.resolve(".publisher/cache/sources/" + hash.substring(0, 2)));
        // Public-only synthetic hits keep this test independent of both platform services.
        if (!cached)
            return hash;
        for (String platform : List.of("modrinth", "curseforge")) {
            Files.writeString(shard.resolve(hash + "-" + platform + ".json"), """
                    {"version":1,"hash":"%s","size":%d,"provider":"%s","time":%d,
                    "source":{"type":"%s","projectId":"42","fileId":"77","url":"https://example.org/mod.jar"}}
                    """.formatted(hash, Files.size(mod), platform, System.currentTimeMillis(), platform));
        }
        return hash;
    }

    /// No publisher classes on the launcher classpath. Output remains inside the temporary fixture.
    private static String run(Path root, String @Unmodifiable ... args) throws Exception {
        var cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", System.getenv("YANYUGE_TEST_PUBLISHER_JAR")));
        cmd.addAll(List.of(args));
        Path stdout = root.resolve("stdout");
        Path stderr = root.resolve("stderr");
        Process process = new ProcessBuilder(cmd).directory(root.toFile())
                .redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue(), Files.readString(stderr));
            return Files.readString(stdout);
        } finally {
            process.destroyForcibly();
        }
    }
}
