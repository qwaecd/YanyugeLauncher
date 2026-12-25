// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.download.DefaultCacheRepository;
import org.jackhuang.hmcl.download.DownloadProvider;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import xin.yanyuge.launcher.modpack.download.PackDownloads;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/// Explicitly opt in with the public directory and ephemeral public key printed by cosIntegration.
@NotNullByDefault
@EnabledIfEnvironmentVariable(named = "YANYUGE_TEST_PUBLIC_PACK", matches = ".+")
class PublisherPublicTest {
    /// Use only the player client and an empty cache to verify the live synthetic COS fixture.
    @Test
    void anonymousDownloads(@TempDir Path root) throws Exception {
        String[] fixture = Objects.requireNonNull(System.getenv("YANYUGE_TEST_PUBLIC_PACK")).split(" ", 2);
        URI directory = URI.create(fixture[0]);
        assertTrue(directory.getHost().endsWith(".myqcloud.com"));
        assertTrue(directory.getPath().startsWith("/publisher-integration/"));
        var trust = PackTrust.development(List.of(fixture[1]), false);
        var publication = new PackClient(trust).fetch(directory);
        assertEquals(2, publication.manifest().revision());
        assertEquals(3, publication.manifest().files().size());
        var downloads = new PackDownloads(new DownloadProvider(), new DefaultCacheRepository(root.resolve("cache")),
                trust, publication);
        Path stage = Files.createDirectory(root.resolve("stage"));
        for (var entry : publication.manifest().files()) {
            Path file = downloads.stage(entry, stage, null).run();
            assertEquals(entry.size(), Files.size(file));
            assertEquals(entry.sha256(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(Files.readAllBytes(file))));
        }
    }
}
