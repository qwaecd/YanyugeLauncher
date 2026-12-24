// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher;

import com.sun.net.httpserver.HttpServer;
import org.jackhuang.hmcl.upgrade.UpdateChannel;
import org.jackhuang.hmcl.upgrade.UpdateChecker;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// Exercises release checks without contacting COS, starting another process or using signing keys.
@NotNullByDefault
class LauncherUpdatesTest {
    /// Illustrative metadata for a numeric stable release.
    private static final String JSON = """
            {"version":"1.10.0","jar":"https://content.yanyuge.qwaecd.cn/launcher/releases/1.10.0/YanyugeLauncher-1.10.0.jar",
             "jarsha256":"%s","force":false}
            """.formatted("a".repeat(64));

    /// No numeric downgrade, repeat, development or preview update is offered.
    @Test
    void stableOnly() throws IOException {
        var release = LauncherUpdates.parse(JSON);
        assertEquals("SHA-256", release.integrityCheck().algorithm());
        assertEquals("a".repeat(64), release.integrityCheck().checksum());
        assertTrue(LauncherUpdates.newer("1.9.9", release));
        assertFalse(LauncherUpdates.newer("1.10.0", release));
        assertFalse(LauncherUpdates.newer("2.0.0", release));
        assertFalse(LauncherUpdates.newer("0.1.0-dev.12345678", release));
        UpdateChecker.requestCheckUpdate(UpdateChannel.DEVELOPMENT, false);
        UpdateChecker.requestCheckUpdate(UpdateChannel.STABLE, true);
        assertFalse(UpdateChecker.isCheckingUpdate());
    }

    /// A malformed descriptor cannot select another host or bypass version checks.
    @Test
    void rejectInvalid() {
        for (String invalid : List.of("{}", "[]", JSON + "{}", JSON.replace("false", "true"),
                JSON.replace("false", "\"false\""), JSON.replace("1.10.0", "1.10.0-rc"),
                JSON.replace("https:", "http:"), JSON.replace("content.", "other."),
                JSON.replace("aaaa", "zzzz"), JSON.replace(".jar", ".exe"),
                JSON.replace("{", "{\"version\":\"1.10.0\","))) {
            assertThrows(IOException.class, () -> LauncherUpdates.parse(invalid));
        }
    }

    /// The static request needs no query string and fails closed on transport errors.
    @Test
    void staticObject() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var root = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        server.createContext("/stable.json", exchange -> {
            try (exchange) {
                if (!exchange.getRequestURI().toString().equals("/stable.json")
                        || !"GET".equals(exchange.getRequestMethod())
                        || !"no-cache".equals(exchange.getRequestHeaders().getFirst("Cache-Control"))) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(JSON.getBytes(UTF_8));
            }
        });
        server.createContext("/redirect", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().add("Location", "/stable.json");
                exchange.sendResponseHeaders(302, -1);
            }
        });
        server.createContext("/large", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write((JSON + " ".repeat(16384)).getBytes(UTF_8));
            }
        });
        server.start();
        try {
            var timeout = Duration.ofSeconds(4);
            var url = root.resolve("stable.json");
            assertEquals(LauncherUpdates.parse(JSON), LauncherUpdates.fetch(url, timeout));
            for (String path : List.of("redirect", "missing", "large"))
                assertThrows(IOException.class, () -> LauncherUpdates.fetch(root.resolve(path), timeout));
            assertThrows(HttpTimeoutException.class, () -> LauncherUpdates.fetch(url, Duration.ZERO));
        } finally {
            server.stop(0);
        }
    }

    /// Isolates the post-signature identity check with synthetic archives.
    @Test
    void signedBuildIdentity(@TempDir Path dir) throws IOException {
        String metadata = "hmcl.version=1.10.0\nhmcl.version.type=stable\nyanyuge.build=release\nyanyuge.appId=xin.yanyuge.launcher\n";
        var file = dir.resolve("test.jar");
        for (String text : List.of(metadata, metadata.replace("release", "ci"),
                metadata.replace("stable", "dev"), metadata.replace("xin.yanyuge", "example"))) {
            try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
                zip.putNextEntry(new ZipEntry("assets/hmcl.properties"));
                zip.write(text.getBytes(UTF_8));
            }
            if (metadata.equals(text))
                LauncherUpdates.checkBuild(file, "1.10.0");
            else
                assertThrows(IOException.class, () -> LauncherUpdates.checkBuild(file, "1.10.0"));
            assertThrows(IOException.class, () -> LauncherUpdates.checkBuild(file, "1.11.0"));
        }
    }
}
