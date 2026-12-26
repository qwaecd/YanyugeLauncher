package cn.qwaecd.publisher.core;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.io.outputstream.ZipOutputStream;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.EncryptionMethod;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.InvalidKeyException;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/// 只用临时生成的合成密钥和随机口令测试交接，不依赖本机签名配置。
@NotNullByDefault
class KeyArchiveTest {
    /// 独立测试工作区。
    @TempDir
    Path root;

    /// 每个测试独立生成口令。
    private final char @Unmodifiable [] password = UUID.randomUUID().toString().toCharArray();

    /// 验证签名脚本的 DER 输入能原样传输，且只导出两个加密条目。
    @Test
    void derRoundTrip() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Path keys = Files.createDirectory(root.resolve("keys"));
        Path pub = Files.write(keys.resolve("public.der"), pair.getPublic().getEncoded());
        Path secret = Files.write(keys.resolve("private.der"), pair.getPrivate().getEncoded());
        Files.writeString(keys.resolve("other.txt"), "ignored");
        Path archive = root.resolve("交接.zip");
        var result = KeyArchive.exportPair(keys, archive, password);
        try (var zip = new ZipFile(archive.toFile())) {
            assertEquals(List.of("public.der", "private.der"), zip.getFileHeaders().stream().map(h -> h.getFileName()).toList());
            for (var header : zip.getFileHeaders()) {
                assertTrue(header.isEncrypted());
                assertEquals(EncryptionMethod.AES, header.getEncryptionMethod());
                assertEquals(AesKeyStrength.KEY_STRENGTH_256, header.getAesExtraDataRecord().getAesKeyStrength());
            }
        }
        Path dest = Files.createDirectory(root.resolve("dest"));
        assertEquals(result, KeyArchive.importPair(archive, dest, password, result.fingerprint().toUpperCase(java.util.Locale.ROOT)));
        assertEquals(-1, Files.mismatch(pub, dest.resolve(result.publicKeyFile())));
        Path restored = dest.resolve(result.privateKeyFile());
        assertEquals(-1, Files.mismatch(secret, restored));
        assertFalse(Files.exists(dest.resolve("other.txt")));
        if (Files.getFileStore(dest).supportsFileAttributeView("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(restored)));
        } else {
            @Nullable var acl = Files.getFileAttributeView(restored, AclFileAttributeView.class);
            assertNotNull(acl);
            assertEquals(1, acl.getAcl().size());
            assertEquals(acl.getOwner(), acl.getAcl().get(0).principal());
        }
    }

    /// 错误口令、错误指纹、密文损坏、尾部截断均在创建输出前拒绝。
    @Test
    void invalidArchive() throws Exception {
        Path keys = root.resolve("keys");
        PackKeys.generate(keys);
        Path archive = root.resolve("keys.zip");
        KeyArchive.exportPair(keys, archive, password);
        Path dest = root.resolve("dest");
        assertThrows(IOException.class, () -> KeyArchive.importPair(archive, dest, UUID.randomUUID().toString().toCharArray(), null));
        assertThrows(KeyArchive.FingerprintMismatch.class, () -> KeyArchive.importPair(archive, dest, password, "0".repeat(64)));
        byte[] bytes = Files.readAllBytes(archive);
        try (var zip = new ZipFile(archive.toFile())) {
            // 修改第二个条目的认证数据，保留可读的中央目录与第一个条目。
            var header = zip.getFileHeaders().get(1);
            int offset = Math.toIntExact(header.getOffsetLocalHeader() + 30 + header.getFileNameLength()
                    + header.getExtraFieldLength() + header.getCompressedSize() - 1);
            bytes[offset] ^= 1;
        }
        Files.write(archive, bytes);
        assertThrows(IOException.class, () -> KeyArchive.importPair(archive, dest, password, null));
        Files.write(archive, Arrays.copyOf(bytes, bytes.length - 1));
        assertThrows(IOException.class, () -> KeyArchive.importPair(archive, dest, password, null));
        assertFalse(Files.exists(dest));
    }

    /// 输出已存在、源文件混用、错配和过短口令均不改写已有文件。
    @Test
    void refusesOverwriteAndAmbiguity() throws Exception {
        Path first = root.resolve("first");
        Path second = root.resolve("second");
        PackKeys.generate(first);
        PackKeys.generate(second);
        Path archive = root.resolve("keys.zip");
        assertThrows(IllegalArgumentException.class, () -> KeyArchive.exportPair(first, archive, new char[0]));
        assertThrows(IllegalArgumentException.class, () -> KeyArchive.exportPair(first, archive, "    ".toCharArray()));
        assertThrows(IllegalArgumentException.class, () -> KeyArchive.exportPair(first, archive, "🔑🔑🔑".toCharArray()));
        KeyArchive.exportPair(first, archive, password);
        assertThrows(FileAlreadyExistsException.class, () -> KeyArchive.exportPair(second, archive, password));
        Path target = Files.createDirectory(root.resolve("target"));
        Path saved = Files.writeString(target.resolve("private-key.pem"), "existing");
        assertThrows(FileAlreadyExistsException.class, () -> KeyArchive.importPair(archive, target, password, null));
        assertEquals("existing", Files.readString(saved));
        assertFalse(Files.exists(target.resolve("public-key.pem")));
        Path another = root.resolve("other.zip");
        Path extra = Files.createFile(first.resolve("private.der"));
        assertThrows(InvalidKeyException.class, () -> KeyArchive.exportPair(first, another, password));
        Files.delete(extra);
        Files.copy(second.resolve("public-key.pem"), first.resolve("public-key.pem"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertThrows(InvalidKeyException.class, () -> KeyArchive.exportPair(first, another, password));
        assertFalse(Files.exists(another));
    }

    /// 即使 ZIP 带有相同注释，也拒绝明文、额外条目、重名、穿越路径和超限内容。
    @Test
    void rejectsForeignEntries() throws Exception {
        Path keys = root.resolve("keys");
        PackKeys.generate(keys);
        Path archive = root.resolve("input.zip");
        Path dest = root.resolve("dest");
        String pub = "public-key.pem";
        String secret = "private-key.pem";
        for (String kind : List.of("plain", "extra", "duplicate", "traversal", "oversize")) {
            try (var zip = new ZipOutputStream(Files.newOutputStream(archive), password)) {
                zip.setComment("Yanyuge-Pack-Keys/v1");
                for (String name : kind.equals("extra") ? List.of(pub, secret, "other") : List.of(pub, secret)) {
                    var options = new ZipParameters();
                    options.setFileNameInZip(!name.equals(secret) ? name : switch (kind) {
                        case "duplicate" -> pub;
                        case "traversal" -> "../outside";
                        default -> name;
                    });
                    if (!kind.equals("plain")) {
                        options.setEncryptFiles(true);
                        options.setEncryptionMethod(EncryptionMethod.AES);
                    }
                    zip.putNextEntry(options);
                    if (kind.equals("oversize") || name.equals("other"))
                        zip.write(new byte[PackKeys.MAX_KEY_BYTES + 1]);
                    else
                        Files.copy(keys.resolve(name), zip);
                    zip.closeEntry();
                }
            }
            assertThrows(IOException.class, () -> KeyArchive.importPair(archive, dest, password, null), kind);
            assertFalse(Files.exists(dest));
            assertFalse(Files.exists(root.resolve("outside")));
        }
    }
}
