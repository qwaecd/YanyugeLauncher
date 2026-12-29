package cn.qwaecd.publisher.core.handoff;

import cn.qwaecd.publisher.core.scan.ArchiveMarker;
import cn.qwaecd.publisher.core.scan.PackScanner;
import cn.qwaecd.publisher.core.scan.ScanRequest;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;

import net.lingala.zip4j.io.outputstream.ZipOutputStream;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.EncryptionMethod;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.*;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// 只用合成数据验证两层归档、认证及受限解包。项目配置和签名由上层独立检查。
@NotNullByDefault
class HandoffArchiveTest {
    /// 交接格式的公开标记。
    private static final String MARKER = "Yanyuge-Pack-Handoff/v1";

    /// 每例使用独立目录和随机口令。
    @TempDir
    Path root;

    /// 超过下限，测试不得依赖环境凭据。
    private final char @Unmodifiable [] password = UUID.randomUUID().toString().toCharArray();

    /// 只将指定目录中的有效文件交给归档器。
    private ScanRequest request() {
        return new ScanRequest(root.resolve("input"), List.of("config"), List.of("**/*.bak"),
                List.of("mods"), true, Set.of(), Set.of(), List.of(), List.of(), Set.of());
    }

    /// 生成跨越读取缓冲区的普通字节流，另附一个应排除的备份。
    private Path createBundle() throws Exception {
        var request = request();
        Path config = Files.createDirectories(request.root().resolve("config"));
        byte[] bytes = new byte[150000];
        new SecureRandom().nextBytes(bytes);
        Files.write(config.resolve("配置.dat"), bytes);
        Files.writeString(config.resolve("excluded.bak"), "backup");
        var scan = PackScanner.scan(request, ignored -> {});
        Path archive = root.resolve("renamed.dat");
        Path jar = Files.writeString(root.resolve("tool.jar"), "tool");
        @Unmodifiable Map<String, byte @Unmodifiable []> metadata = Map.of(
                "secrets/private.der", UUID.randomUUID().toString().getBytes(UTF_8),
                "secrets/storage.toml", UUID.randomUUID().toString().getBytes(UTF_8));
        String hash = HandoffArchive.write(archive, jar, "guide".getBytes(UTF_8), password, metadata, request, scan);
        assertEquals(SignedManifest.digest(Files.readAllBytes(archive)), hash);
        assertThrows(FileAlreadyExistsException.class,
                () -> HandoffArchive.write(archive, jar, new byte[0], password, metadata, request, scan));
        return archive;
    }

    /// 解出受保护的项目层，故意不用默认文件名。
    private Path project(Path archive) throws IOException {
        Path file = root.resolve("renamed.bin");
        try (var zip = new ZipFile(archive.toFile())) {
            assertEquals(MARKER, zip.getComment());
            assertEquals(3, zip.size());
            assertNotNull(zip.getEntry("pack-publisher.jar"));
            assertNotNull(zip.getEntry("README.md"));
            try (var input = zip.getInputStream(Objects.requireNonNull(zip.getEntry("project.zip")))) {
                Files.copy(input, file);
            }
        }
        return file;
    }

    /// 导入密钥和存储配置的明文仅文件所有者可读。
    private static void ownerOnly(Path path) throws IOException {
        if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(path)));
        } else {
            @Nullable var acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
            assertNotNull(acl);
            assertEquals(1, acl.getAcl().size());
            assertEquals(acl.getOwner(), acl.getAcl().get(0).principal());
        }
    }

    /// 外层和内层都能独立导入，均能被扫描器识别，只有工具和说明在密文之外。
    @Test
    void roundTrip() throws Exception {
        Path bundle = createBundle();
        Path nested = project(bundle);
        try (var zip = new net.lingala.zip4j.ZipFile(nested.toFile())) {
            assertEquals(MARKER, zip.getComment());
            assertEquals(1, zip.getFileHeaders().size());
            var header = zip.getFileHeaders().get(0);
            assertEquals("project.bin", header.getFileName());
            assertTrue(header.isEncrypted());
            assertEquals(EncryptionMethod.AES, header.getEncryptionMethod());
            assertEquals(AesKeyStrength.KEY_STRENGTH_256, header.getAesExtraDataRecord().getAesKeyStrength());
        }
        for (var archive : List.of(bundle, nested)) {
            assertTrue(Files.size(archive) > 65536);
            assertTrue(ArchiveMarker.marked(archive, Files.size(archive)));
            Path stage = Files.createTempDirectory(root, "stage-");
            assertEquals(Set.of("client/config/配置.dat", "secrets/private.der", "secrets/storage.toml"),
                    HandoffArchive.unpack(archive, stage, password));
            assertEquals(-1, Files.mismatch(root.resolve("input/config/配置.dat"), stage.resolve("client/config/配置.dat")));
            assertFalse(Files.exists(stage.resolve("project.zip")));
            assertFalse(Files.exists(stage.resolve("client/config/excluded.bak")));
            ownerOnly(stage.resolve("secrets/private.der"));
            ownerOnly(stage.resolve("secrets/storage.toml"));
        }
    }

    /// 修改单个认证字节，保留完整的压缩数据、中央目录和注释，必须在校验完成前拒绝。
    @Test
    void authentication() throws Exception {
        Path archive = project(createBundle());
        assertThrows(IOException.class, () -> HandoffArchive.unpack(archive, Files.createDirectory(root.resolve("wrong")),
                UUID.randomUUID().toString().toCharArray()));
        byte[] bytes = Files.readAllBytes(archive);
        try (var zip = new net.lingala.zip4j.ZipFile(archive.toFile())) {
            var entry = zip.getFileHeaders().get(0);
            int start = Math.toIntExact(entry.getOffsetLocalHeader());
            var local = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            int data = start + 30 + Short.toUnsignedInt(local.getShort(start + 26))
                    + Short.toUnsignedInt(local.getShort(start + 28));
            bytes[data + Math.toIntExact(entry.getCompressedSize()) - 1] ^= 1;
        }
        Files.write(archive, bytes);
        Path bad = Files.createDirectory(root.resolve("bad"));
        assertThrows(IOException.class, () -> HandoffArchive.unpack(archive, bad, password));
        assertFalse(Files.exists(bad.resolve("secrets/private.der")));
        assertFalse(Files.exists(bad.resolve("secrets/storage.toml")));
        Files.write(archive, Arrays.copyOf(bytes, bytes.length - 1));
        assertThrows(IOException.class, () -> HandoffArchive.unpack(archive, Files.createDirectory(root.resolve("cut")), password));
    }

    /// 口令长度按 Unicode 码点检查，扫描后即使只改动等长内容也不得完成导出。
    @Test
    void changedInput() throws Exception {
        assertFalse(HandoffArchive.validPassword(" ".repeat(20).toCharArray()));
        assertFalse(HandoffArchive.validPassword("🔑".repeat(15).toCharArray()));
        assertTrue(HandoffArchive.validPassword("🔑".repeat(16).toCharArray()));
        var request = request();
        Path file = Files.createDirectories(request.root().resolve("config")).resolve("value");
        Files.writeString(file, "one");
        var scan = PackScanner.scan(request, ignored -> {});
        Files.writeString(file, "two");
        Path archive = root.resolve("team.zip");
        Path jar = Files.writeString(root.resolve("tool.jar"), "tool");
        assertThrows(IOException.class, () -> HandoffArchive.write(archive, jar, new byte[0], password, Map.of(), request, scan));
        assertFalse(Files.exists(archive));
    }

    /// 用相同的 ZIP 标记和已知口令构造非法项目，验证导入时独立执行格式和资源限制检查。
    @ParameterizedTest
    @ValueSource(strings = {"plain", "weak", "escape", "reserved", "unknown", "duplicate", "negative", "huge",
            "metadata", "count", "truncated", "trailing"})
    void invalidProject(String kind) throws Exception {
        Path path = root.resolve("project.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(path), password)) {
            zip.setComment(MARKER);
            var options = new ZipParameters();
            options.setFileNameInZip("project.bin");
            if (!kind.equals("plain")) {
                options.setEncryptFiles(true);
                options.setEncryptionMethod(EncryptionMethod.AES);
                options.setAesKeyStrength(kind.equals("weak") ? AesKeyStrength.KEY_STRENGTH_128 : AesKeyStrength.KEY_STRENGTH_256);
            }
            zip.putNextEntry(options);
            var payload = new DataOutputStream(zip);
            payload.writeUTF(MARKER);
            payload.writeInt(kind.equals("count") ? 100001 : kind.equals("duplicate") ? 2 : 1);
            payload.writeUTF(switch (kind) {
                case "escape" -> "client/../../outside";
                case "reserved" -> "client/logs/player.log";
                case "unknown" -> "secrets/other.txt";
                case "metadata" -> "publisher.toml";
                default -> "client/data";
            });
            payload.writeLong(switch (kind) {
                case "negative" -> -1;
                case "huge" -> (64L << 30) + 1;
                case "metadata" -> (4 << 20) + 1;
                case "truncated" -> 42;
                default -> 0;
            });
            if (kind.equals("duplicate")) {
                payload.writeUTF("client/DATA");
                payload.writeLong(0);
            }
            if (kind.equals("trailing"))
                payload.writeByte(1);
            zip.closeEntry();
        }
        Path stage = Files.createDirectory(root.resolve("stage"));
        assertThrows(IOException.class, () -> HandoffArchive.unpack(path, stage, password));
        assertFalse(Files.exists(root.resolve("outside")));
        if (Set.of("escape", "reserved", "unknown", "negative", "huge", "metadata", "count").contains(kind)) {
            try (var entries = Files.list(stage)) {
                assertTrue(entries.findAny().isEmpty());
            }
        }
    }
}
