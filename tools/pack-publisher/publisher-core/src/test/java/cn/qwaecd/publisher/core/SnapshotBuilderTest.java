package cn.qwaecd.publisher.core;

import cn.qwaecd.publisher.core.scan.PackScanner;
import cn.qwaecd.publisher.core.scan.ScanRequest;
import cn.qwaecd.publisher.core.snapshot.BuildRequest;
import cn.qwaecd.publisher.core.snapshot.ManifestV1;
import cn.qwaecd.publisher.core.snapshot.SnapshotVerifier;

import cn.qwaecd.publisher.core.snapshot.PackKeys;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// 独立公开向量、临时密钥和候选目录保护。
@NotNullByDefault
class SnapshotBuilderTest {
    /// 测试项目。
    @TempDir
    Path project;

    /// 固定签名输入目录。
    private static final String URL = "https://packs.example.com/main/";

    /// 使用协议文档中独立生成的向量，拒绝 URL 或字节变化。
    @Test
    void vector() throws Exception {
        String spki = "MCowBQYDK2VwAyEAcXveVLkMqzZT27SglVeDT0DCSwU39LF4VOd7bi0Am7w=";
        var key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(spki)));
        byte @Unmodifiable [] sig = Base64.getDecoder().decode(
                "FZChUNJ4w8V02XuAlumUURciofJsIVP2D9hzAE0MykH/B569abbYD/W1vIiSwCBt9E4CUvteNKAnTt9rrq4cCA==");
        String json = """
                {"schemaVersion":1,"id":"test","name":"Test","version":"v1","revision":1,"game":{"minecraft":"1.20.1","loader":{"type":"forge","version":"47"}},"files":[]}""";
        PackKeys.verify(List.of(key), URL, json.getBytes(UTF_8), sig);
        for (String changed : List.of(URL + "other/", URL.substring(0, URL.length() - 1), URL.replace("com/", "com:443/")))
            assertThrows(SignatureException.class, () -> PackKeys.verify(List.of(key), changed, json.getBytes(UTF_8), sig));
        assertThrows(SignatureException.class, () -> PackKeys.verify(List.of(key), URL, (json + "\n").getBytes(UTF_8), sig));
    }

    /// 合成两个内容相同的目标。
    private BuildRequest fixture() throws Exception {
        Path input = Files.createDirectory(project.resolve("client"));
        Files.writeString(input.resolve("a"), "abc");
        Files.writeString(input.resolve("b"), "abc");
        PackKeys.generate(project.resolve("keys"));
        var scan = PackScanner.scan(new ScanRequest(input, List.of("a", "b"), List.of(), List.of(), true,
                Set.of(), Set.of(), List.of(), List.of(), Set.of()), ignored -> {});
        return new BuildRequest(input, project.resolve(".publisher"), project.resolve("dist/test"), URL, "example",
                "示例", "v1", 1, "更新\n", "1.21.1", "neoforge", "21.1.233",
                project.resolve("keys/private-key.pem"), List.of(project.resolve("keys/public-key.pem")), scan);
    }

    /// 确认去重、密钥轮换、等长损坏和清单上限。
    @Test
    void diskIntegrity() throws Exception {
        var request = fixture();
        assertThrows(IOException.class, () -> PackKeys.generate(project.resolve("keys")));
        assertEquals(1, SnapshotBuilder.build(request, Map.of()).objects());
        Path dir = request.output();
        var key = PackKeys.trusted(request.trustedKeys().get(0));
        var wrong = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
        assertThrows(GeneralSecurityException.class, () -> SnapshotVerifier.verify(dir, List.of(wrong), URL, null));
        SnapshotVerifier.verify(dir, List.of(wrong, key), URL, null);
        Path object = dir.resolve(ManifestV1.object(Objects.requireNonNull(request.scan().files().get(0).sha256())));
        Files.writeString(object, "xyz");
        assertThrows(SignatureException.class, () -> SnapshotVerifier.verify(dir, List.of(key), URL, null));
        Files.delete(object);
        assertThrows(IOException.class, () -> SnapshotVerifier.verify(dir, List.of(key), URL, null));
        Files.write(dir.resolve("manifest.json"), new byte[ManifestV1.LIMIT + 1]);
        assertThrows(SignatureException.class, () -> SnapshotVerifier.verify(dir, List.of(key), URL, null));
    }

    /// 复制失败、未知文件和错误密钥均不得覆盖现有候选。
    @Test
    void preservation() throws Exception {
        var request = fixture();
        SnapshotBuilder.build(request, Map.of());
        Path manifest = request.output().resolve("manifest.json");
        String original = Files.readString(manifest);
        Files.writeString(request.input().resolve("b"), "xyz");
        assertThrows(IOException.class, () -> SnapshotBuilder.build(request, Map.of()));
        Files.writeString(request.input().resolve("b"), "abc");
        Path extra = Files.writeString(request.output().resolve("unmanaged"), "keep");
        assertThrows(IOException.class, () -> SnapshotBuilder.build(request, Map.of()));
        assertEquals("keep", Files.readString(extra));
        Files.delete(extra);
        Files.write(request.privateKey(), KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate().getEncoded());
        assertThrows(GeneralSecurityException.class, () -> SnapshotBuilder.build(request, Map.of(), true));
        assertEquals(original, Files.readString(manifest));
    }
}
