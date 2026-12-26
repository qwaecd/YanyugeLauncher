package cn.qwaecd.publisher.core;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.io.inputstream.ZipInputStream;
import net.lingala.zip4j.io.outputstream.ZipOutputStream;
import net.lingala.zip4j.model.AbstractFileHeader;
import net.lingala.zip4j.model.FileHeader;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.EncryptionMethod;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.util.Arrays;
import java.util.List;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;

/// 仅在本地交换一对 Ed25519 密钥。口令归调用方所有，归档不携带信任设置。
@NotNullByDefault
public final class KeyArchive {
    /// 导入导出共用的口令字符数下限，按 Unicode 码点计数。
    public static final int MIN_PASSWORD_LENGTH = 4;

    /// ZIP 注释用于辨认格式，扫描器也可在文件改名后识别本工具生成的归档。
    private static final String COMMENT = "Yanyuge-Pack-Keys/v1";

    /// 两个密钥和 ZIP 头部的总大小上限。
    private static final int MAX_ARCHIVE_BYTES = 65536;

    /// 仅支持签名脚本及 keygen 的固定名称。写入磁盘的名称始终来自此表。
    private static final @Unmodifiable List<Names> FORMATS = List.of(
            new Names("public.der", "private.der"), new Names("public-key.pem", "private-key.pem"));

    /// 固定顺序为公钥、私钥。
    @NotNullByDefault
    private record Names(String pub, String secret) {
    }

    /// 仅返回已验证的公开指纹与固定文件名。
    @NotNullByDefault
    public record Result(String fingerprint, String publicKeyFile, String privateKeyFile) {
    }

    /// 归档与通过独立渠道确认的指纹不一致。
    @NotNullByDefault
    public static final class FingerprintMismatch extends GeneralSecurityException {
    }

    /// 不保存用户密钥或口令。
    private KeyArchive() {
    }

    /// 短口令和纯空白口令都不可用于密钥交接。
    private static void checkPassword(char @Unmodifiable [] password) {
        if (Character.codePointCount(password, 0, password.length) < MIN_PASSWORD_LENGTH
                || java.nio.CharBuffer.wrap(password).codePoints().allMatch(Character::isWhitespace))
            throw new IllegalArgumentException("KEY_PASSWORD");
    }

    /// 读取格式标记，不解析条目、不需要口令。
    static boolean marked(Path file, long size) throws IOException {
        if (size < COMMENT.length() || size > MAX_ARCHIVE_BYTES)
            return false;
        var buffer = ByteBuffer.allocate(COMMENT.length());
        try (var input = Files.newByteChannel(file, READ, NOFOLLOW_LINKS)) {
            input.position(size - COMMENT.length());
            while (buffer.hasRemaining()) {
                if (input.read(buffer) < 0)
                    throw new IOException("CHANGED");
            }
        }
        return COMMENT.equals(new String(buffer.array(), US_ASCII));
    }

    /// 只读固定文件，拒绝混用两种命名、文件缺失、密钥错配及覆盖已有归档。
    public static Result exportPair(Path directory, Path archive, char @Unmodifiable [] password)
            throws IOException, GeneralSecurityException {
        checkPassword(password);
        if (!ScanPaths.check(directory).isDirectory())
            throw new IOException("KEY_DIRECTORY");
        @Nullable Names names = null;
        for (Names format : FORMATS) {
            if (Files.notExists(directory.resolve(format.pub), NOFOLLOW_LINKS)
                    && Files.notExists(directory.resolve(format.secret), NOFOLLOW_LINKS))
                continue;
            if (names != null)
                throw new InvalidKeyException();
            names = format;
        }
        if (names == null)
            throw new InvalidKeyException();

        byte @Unmodifiable [] pub = PackKeys.keyFile(directory.resolve(names.pub));
        byte[] secret = PackKeys.keyFile(directory.resolve(names.secret));
        try {
            String fingerprint = PackKeys.checkPair(secret, pub).fingerprint();
            ScanPaths.createDirectory(archive.toAbsolutePath().getParent());
            var stream = Files.newOutputStream(archive, CREATE_NEW);
            try (stream; var zip = new ZipOutputStream(stream, password)) {
                zip.setComment(COMMENT);
                add(zip, names.pub, pub);
                add(zip, names.secret, secret);
            } catch (IOException | RuntimeException e) {
                Files.delete(archive);
                throw e;
            }
            return new Result(fingerprint, names.pub, names.secret);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }

    /// 两个条目均使用 Zip4j 的 AES-256 加密，直接写出密文。
    private static void add(ZipOutputStream zip, String name, byte @Unmodifiable [] bytes) throws IOException {
        var options = new ZipParameters();
        options.setFileNameInZip(name);
        options.setEncryptFiles(true);
        options.setEncryptionMethod(EncryptionMethod.AES);
        options.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
        options.setEntrySize(bytes.length);
        zip.putNextEntry(options);
        zip.write(bytes);
        zip.closeEntry();
    }

    /// 先核验整个归档及可选的预期指纹，再独占创建目标文件。禁止向已有密钥目录混入另一对。
    public static Result importPair(Path archive, Path directory, char @Unmodifiable [] password, @Nullable String expected)
            throws IOException, GeneralSecurityException {
        checkPassword(password);
        var attrs = ScanPaths.check(archive);
        if (!attrs.isRegularFile() || !marked(archive, attrs.size()))
            throw new IOException("KEY_ARCHIVE");
        try (var zip = new ZipFile(archive.toFile())) {
            List<FileHeader> entries = zip.getFileHeaders();
            if (zip.isSplitArchive() || !COMMENT.equals(zip.getComment()) || entries.size() != 2)
                throw new IOException("KEY_ARCHIVE");
            Names names = FORMATS.stream().filter(format -> format.pub.equals(entries.get(0).getFileName())
                    && format.secret.equals(entries.get(1).getFileName())).findFirst()
                    .orElseThrow(() -> new IOException("KEY_NAMES"));
            try (var input = new ZipInputStream(Files.newInputStream(archive, NOFOLLOW_LINKS), password)) {
                byte @Unmodifiable [] pub = read(input, entries.get(0));
                byte[] secret = read(input, entries.get(1));
                try {
                    if (input.getNextEntry() != null)
                        throw new IOException("KEY_ARCHIVE");
                    String fingerprint = PackKeys.checkPair(secret, pub).fingerprint();
                    if (expected != null && !fingerprint.equalsIgnoreCase(expected))
                        throw new FingerprintMismatch();
                    for (Names format : FORMATS) {
                        if (Files.exists(directory.resolve(format.pub), NOFOLLOW_LINKS)
                                || Files.exists(directory.resolve(format.secret), NOFOLLOW_LINKS))
                            throw new FileAlreadyExistsException("key");
                    }
                    PackKeys.writePair(directory, names.secret, secret, names.pub, pub);
                    return new Result(fingerprint, names.pub, names.secret);
                } finally {
                    Arrays.fill(secret, (byte) 0);
                }
            }
        }
    }

    /// 中央目录和本地文件头必须均声明 AES-256。
    private static boolean encrypted(@Nullable AbstractFileHeader header) {
        return header != null && !header.isDirectory() && header.isEncrypted()
                && header.getEncryptionMethod() == EncryptionMethod.AES && header.getAesExtraDataRecord() != null
                && header.getAesExtraDataRecord().getAesKeyStrength() == AesKeyStrength.KEY_STRENGTH_256;
    }

    /// 有界读至条目末尾，让 Zip4j 完成认证。全程不调用通用解压方法。
    private static byte[] read(ZipInputStream input, FileHeader entry) throws IOException {
        long size = entry.getUncompressedSize();
        if (!encrypted(entry) || size <= 0 || size > PackKeys.MAX_KEY_BYTES)
            throw new IOException("KEY_ENTRY");
        @Nullable var local = input.getNextEntry();
        if (local == null || !encrypted(local) || !entry.getFileName().equals(local.getFileName()))
            throw new IOException("KEY_ENTRY");
        byte[] bytes = input.readNBytes((int) size + 1);
        if (bytes.length != size) {
            Arrays.fill(bytes, (byte) 0);
            throw new IOException("KEY_SIZE");
        }
        return bytes;
    }
}
