package cn.qwaecd.publisher.core.handoff;

import cn.qwaecd.publisher.core.SnapshotBuilder;
import cn.qwaecd.publisher.core.history.PublicationHistory;
import cn.qwaecd.publisher.core.scan.PackScanner;
import cn.qwaecd.publisher.core.scan.ScanRequest;
import cn.qwaecd.publisher.core.snapshot.BuildRequest;
import cn.qwaecd.publisher.core.snapshot.PackKeys;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.InvalidKeyException;
import java.security.PublicKey;
import java.security.SignatureException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// 隔离的临时签名目录和发布记录，不依赖现有项目、云端凭据或玩家文件。
@NotNullByDefault
class HandoffMaterialTest {
    /// 本地历史绑定到完整的 URL 拼写。
    private static final String URL = "https://example.org:443/main/";

    /// 测试私钥和公钥可以来自不同目录。
    @TempDir
    Path root;

    /// 轮换后仍持有旧公钥。原件为 PEM 或 Base64，归档内统一存 DER。
    @Test
    void keys() throws Exception {
        PackKeys.generate(root.resolve("old"));
        var current = PackKeys.generate(root.resolve("current"));
        Path secret = root.resolve("current/private-key.pem");
        Path old = root.resolve("old/public-key.pem");
        Path trusted = Files.writeString(root.resolve("current.spki"), current.publicKey());
        Path work = root.resolve(".publisher");
        assertThrows(InvalidKeyException.class,
                () -> PackKeys.exportVerified(secret, List.of(PackKeys.trusted(old)), ignored -> fail("公钥不匹配时不能交付私钥")));
        assertThrows(InvalidKeyException.class,
                () -> HandoffMaterial.read(secret, List.of(old), work, URL, "dev", "cloud", false));
        byte[] material;
        Path restored = root.resolve("received/secrets/private.der");
        try (var handoff = HandoffMaterial.read(secret, List.of(old, trusted), work, URL, "dev", "cloud", false)) {
            assertEquals(0, handoff.revision());
            assertEquals(current.fingerprint(), handoff.fingerprint());
            assertEquals(Set.of("secrets/private.der", "secrets/public-0.der", "secrets/public-1.der"),
                    handoff.files().keySet());
            assertArrayEquals(PackKeys.trusted(old).getEncoded(), handoff.files().get("secrets/public-0.der"));
            assertArrayEquals(PackKeys.trusted(trusted).getEncoded(), handoff.files().get("secrets/public-1.der"));
            material = Objects.requireNonNull(handoff.files().get("secrets/private.der"));
            HandoffMaterial.writeSecret(restored, material);
            byte @Unmodifiable [] message = "handoff".getBytes(UTF_8);
            assertArrayEquals(PackKeys.sign(secret, URL, message), PackKeys.sign(restored, URL, message));
            assertThrows(FileAlreadyExistsException.class, () -> HandoffMaterial.writeSecret(restored, new byte[0]));
        }
        assertArrayEquals(new byte[material.length], material);
        try (var again = HandoffMaterial.read(restored, List.of(trusted), work, URL, "dev", "cloud", false)) {
            assertEquals(current.fingerprint(), again.fingerprint());
        }
        if (Files.getFileStore(restored).supportsFileAttributeView("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(restored)));
        } else {
            @Nullable var acl = Files.getFileAttributeView(restored, AclFileAttributeView.class);
            assertNotNull(acl);
            assertEquals(1, acl.getAcl().size());
            assertEquals(acl.getOwner(), acl.getAcl().get(0).principal());
        }
    }

    /// 原始签名可以跨版本复验，仅保留选中目标和连接的时间戳；本地接管使用全新的站点。
    @Test
    void history() throws Exception {
        PackKeys.generate(root.resolve("keys"));
        Path key = root.resolve("keys/private-key.pem");
        Path pub = root.resolve("keys/public-key.pem");
        @Unmodifiable List<PublicKey> anchors = List.of(PackKeys.trusted(pub));
        Path work = root.resolve(".publisher");
        Path dir = work.resolve("history").resolve(SignedManifest.digest(URL.getBytes(UTF_8)));
        var history = new PublicationHistory(work, URL, anchors);
        Path input = Files.createDirectory(root.resolve("client"));
        Files.writeString(input.resolve("config.toml"), "test");
        var scan = PackScanner.scan(new ScanRequest(input, List.of("config.toml"), List.of(), List.of("mods"),
                true, Set.of(), Set.of(), List.of(), List.of(), Set.of()), ignored -> {});
        for (int revision : List.of(1, 2)) {
            var request = new BuildRequest(input, work, root.resolve("dist/dev"), URL, "example", "Pack", "v1",
                    revision, null, "1.21.1", "neoforge", "21.1." + revision, key, List.of(pub), scan);
            SnapshotBuilder.build(request, Map.of());
            history.record(request.output(), "other", "otherCloud", PublicationHistory.State.STORED);
            history.record(request.output(), "dev", "cloud", revision == 1
                    ? PublicationHistory.State.PUBLISHED : PublicationHistory.State.STORED);
        }
        Path receipt = dir.resolve("revision-1/publication.json");
        var metadata = JsonParser.parseString(Files.readString(receipt)).getAsJsonObject();
        metadata.addProperty("extra", "unknown");
        Files.writeString(receipt, metadata.toString());
        Files.writeString(dir.resolve("revision-2/extra"), "ignored");
        Files.createDirectories(work.resolve("history/other/revision-8"));
        for (boolean local : List.of(false, true)) {
            Path destination = root.resolve(local ? "local" : "cloud");
            try (var handoff = HandoffMaterial.read(key, List.of(pub), work, URL, "dev", "cloud", local)) {
                assertEquals(2, handoff.revision());
                assertEquals(8, handoff.files().size());
                handoff.checkIdentity("example", "1.21.1", "neoforge", "21.1.234");
                assertThrows(VersionConflict.class,
                        () -> handoff.checkIdentity("other", "1.21.1", "neoforge", "21.1.234"));
                for (var entry : handoff.files().entrySet())
                    HandoffMaterial.writeSecret(destination.resolve(entry.getKey()), entry.getValue());
            }
            var received = new PublicationHistory(destination.resolve(".publisher"), URL, anchors);
            var baseline = received.read();
            assertEquals(2, Objects.requireNonNull(baseline.used()).revision());
            assertEquals(1, Objects.requireNonNull(baseline.published()).revision());
            assertEquals(!local, received.recorded("dev", "cloud"));
            assertFalse(received.recorded("other", "otherCloud"));
            assertFalse(Files.readString(destination.resolve(root.relativize(receipt))).contains("unknown"));
        }

        Files.writeString(dir.resolve("revision-1/manifest.json"), "{}");
        assertThrows(SignatureException.class,
                () -> HandoffMaterial.read(key, List.of(pub), work, URL, "dev", "cloud", false));
        Files.createDirectories(work.resolve("transactions/incomplete"));
        var failure = assertThrows(VersionConflict.class,
                () -> HandoffMaterial.read(key, List.of(pub), work, URL, "dev", "cloud", false));
        assertEquals("TRANSACTION_PENDING", failure.getMessage());
    }
}
