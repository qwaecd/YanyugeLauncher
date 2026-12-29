package cn.qwaecd.publisher.core;

import net.lingala.zip4j.io.inputstream.ZipInputStream;
import net.lingala.zip4j.io.outputstream.ZipOutputStream;
import net.lingala.zip4j.model.AbstractFileHeader;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.CompressionLevel;
import net.lingala.zip4j.model.enums.EncryptionMethod;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/// 公开工具和说明随包提供。项目路径、长度和内容作为同一个 AES 条目认证，不能单独替换或删除文件。
@NotNullByDefault
public final class HandoffArchive {
    /// 交接口令按 Unicode 码点计数。
    public static final int MIN_PASSWORD_LENGTH = 16;

    /// 解压外层后可直接交给导入命令的文件名。
    public static final String PROJECT = "project.zip";

    /// 随包发送及在项目目录中继续使用的工具名。
    public static final String TOOL = "pack-publisher.jar";

    /// 外层和加密层共用尾标记，扫描器无需口令即可拦截改名后的文件。
    private static final String MARKER = "Yanyuge-Pack-Handoff/v1";

    /// 只保留旧归档的扫描保护，不再提供旧格式读写命令。
    private static final String LEGACY = "Yanyuge-Pack-Keys/v1";

    /// 限制解密后文件总量，实际读取也逐项扣减，不能只依赖 ZIP 头。
    private static final long MAX_BYTES = 64L << 30;

    /// 限制文件数量和目录索引的内存开销。
    private static final int MAX_FILES = 100_000;

    /// 只提供无状态归档操作。
    private HandoffArchive() {
    }

    /// 读取 ZIP 注释所在的文件尾部，扫描阶段不解析任意 ZIP 目录。
    static boolean marked(Path file, long size) throws IOException {
        if (size < LEGACY.length())
            return false;
        var buffer = ByteBuffer.allocate((int) Math.min(size, MARKER.length()));
        try (var input = Files.newByteChannel(file, READ, NOFOLLOW_LINKS)) {
            input.position(size - buffer.capacity());
            while (buffer.hasRemaining()) {
                if (input.read(buffer) < 0)
                    throw new IOException("CHANGED");
            }
        }
        String tail = new String(buffer.array(), US_ASCII);
        return tail.equals(MARKER) || tail.endsWith(LEGACY);
    }

    /// 导入导出共用口令下限，空白不能充当整个口令。
    public static boolean validPassword(char @Unmodifiable [] password) {
        return Character.codePointCount(password, 0, password.length) >= MIN_PASSWORD_LENGTH
                && !java.nio.CharBuffer.wrap(password).codePoints().allMatch(Character::isWhitespace);
    }

    /// 一次写出完整交接包并返回文件摘要。只在 ZIP 完成后移入新路径，不创建明文项目副本。
    public static String write(Path archive, Path jar, byte @Unmodifiable [] guide, char @Unmodifiable [] password,
                               Map<String, byte[]> metadata, ScanRequest request, ScanResult scan)
            throws IOException, GeneralSecurityException {
        if (!validPassword(password) || !scan.errors().isEmpty() || !ScanPaths.check(jar).isRegularFile())
            throw new IOException("HANDOFF_INPUT");
        @Unmodifiable List<ScanResult.Entry> files = scan.files().stream().filter(e -> e.status().equals("candidate")).toList();
        long size = payloadSize(metadata, files);
        Path parent = Objects.requireNonNull(archive.toAbsolutePath().getParent());
        ScanPaths.createDirectory(parent);
        if (Files.exists(archive, NOFOLLOW_LINKS))
            throw new FileAlreadyExistsException("handoff");
        var digest = MessageDigest.getInstance("SHA-256");
        Path temp = Files.createTempFile(parent, ".handoff-", ".tmp");
        try {
            try (var file = new DigestOutputStream(Files.newOutputStream(temp, WRITE, NOFOLLOW_LINKS), digest);
                 var outer = new java.util.zip.ZipOutputStream(new BufferedOutputStream(file))) {
                outer.setComment(MARKER);
                // 发行 JAR 和加密数据均无需二次压缩，外层保留流式 ZIP64 支持。
                outer.setLevel(0);
                outer.putNextEntry(new ZipEntry(TOOL));
                try (var in = Files.newInputStream(jar, NOFOLLOW_LINKS)) {
                    in.transferTo(outer);
                }
                outer.closeEntry();
                outer.putNextEntry(new ZipEntry("README.md"));
                outer.write(guide);
                outer.closeEntry();
                outer.putNextEntry(new ZipEntry(PROJECT));
                // 内层关闭时写完中央目录，外层仍由调用方负责收尾。
                try (var zip = new ZipOutputStream(new BufferedOutputStream(outer) {
                    /// 只提交本条目的缓冲，不关闭外层 ZIP。
                    @Override
                    public void close() throws IOException {
                        flush();
                    }
                }, password)) {
                    zip.setComment(MARKER);
                    var options = new ZipParameters();
                    options.setFileNameInZip("project.bin");
                    options.setEntrySize(size);
                    options.setEncryptFiles(true);
                    options.setEncryptionMethod(EncryptionMethod.AES);
                    options.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
                    options.setCompressionLevel(CompressionLevel.FASTEST);
                    zip.putNextEntry(options);
                    writeFiles(new DataOutputStream(zip), metadata, request, files);
                    zip.closeEntry();
                }
                outer.closeEntry();
            }
            Files.move(temp, archive);
            return HexFormat.of().formatHex(digest.digest());
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /// 只计算头部编码和扫描时的字节数，让 Zip4j 在写本地头前就能为大项目选择 ZIP64。
    private static long payloadSize(Map<String, byte[]> metadata, List<ScanResult.Entry> files) throws IOException {
        int count = metadata.size() + files.size();
        if (count > MAX_FILES || files.isEmpty())
            throw new IOException("HANDOFF_COUNT");
        var names = new DataOutputStream(OutputStream.nullOutputStream());
        names.writeUTF(MARKER);
        long remaining = MAX_BYTES;
        for (var item : metadata.entrySet()) {
            remaining = check(item.getKey(), item.getValue().length, remaining);
            names.writeUTF(item.getKey());
        }
        for (var entry : files) {
            String name = "client/" + entry.path();
            remaining = check(name, Objects.requireNonNull(entry.size()), remaining);
            names.writeUTF(name);
        }
        return MAX_BYTES - remaining + names.size() + Integer.BYTES + (long) count * Long.BYTES;
    }

    /// 加密流依次保存协议标记、文件数及各文件的相对路径、字节数和原文。复制时重算候选摘要。
    private static void writeFiles(DataOutputStream out, Map<String, byte[]> metadata, ScanRequest request,
                                   List<ScanResult.Entry> files) throws IOException, GeneralSecurityException {
        out.writeUTF(MARKER);
        out.writeInt(metadata.size() + files.size());
        for (var item : metadata.entrySet()) {
            out.writeUTF(item.getKey());
            out.writeLong(item.getValue().length);
            out.write(item.getValue());
        }
        for (var entry : files) {
            String name = "client/" + entry.path();
            long size = Objects.requireNonNull(entry.size());
            Path file = request.root().resolve(entry.path());
            if (ScanPaths.reserved(request, file) || !ScanPaths.check(file).isRegularFile())
                throw new IOException("HANDOFF_INPUT");
            out.writeUTF(name);
            out.writeLong(size);
            var hash = MessageDigest.getInstance("SHA-256");
            try (var input = new DigestInputStream(Files.newInputStream(file, NOFOLLOW_LINKS), hash)) {
                if (input.transferTo(out) != size || !HexFormat.of().formatHex(hash.digest()).equals(entry.sha256()))
                    throw new IOException("INPUT_CHANGED");
            }
        }
    }

    /// 白名单仅覆盖输入和迁移所需的元数据。所有路径必须是跨平台的安全相对路径。
    private static long check(String name, long size, long remaining) throws IOException {
        if (size < 0 || size > remaining || name.length() > 4096 || !ScanPaths.valid(name))
            throw new IOException("HANDOFF_ENTRY");
        if (name.startsWith("client/")) {
            // 迁移后输入根名固定为 client，不能留下会被接收端判定为实例元数据的文件。
            if (ScanPaths.privateTarget(name) || name.equalsIgnoreCase("client/client.jar")
                    || name.equalsIgnoreCase("client/client.json"))
                throw new IOException("HANDOFF_INPUT");
        } else if (size > (4 << 20) || !(name.equals("publisher.toml") || name.equals("changelog.txt")
                || name.matches("secrets/(private\\.der|public-[0-9]+\\.der|storage\\.toml)")
                || name.matches("\\.publisher/history/[a-f0-9]{64}/revision-[1-9][0-9]*/(manifest\\.json(\\.sig)?|publication\\.json)"))) {
            throw new IOException("HANDOFF_ENTRY");
        }
        return remaining - size;
    }

    /// 接受完整交接包或单独的加密层。外层的代码与说明不作为导入来源，调用者继续使用当前可信 JAR。
    public static @Unmodifiable Set<String> unpack(Path archive, Path stage, char @Unmodifiable [] password)
            throws IOException {
        var attrs = ScanPaths.check(archive);
        if (!validPassword(password) || !attrs.isRegularFile() || !marked(archive, attrs.size())
                || !ScanPaths.check(stage).isDirectory())
            throw new IOException("HANDOFF_FORMAT");
        try (var zip = new net.lingala.zip4j.ZipFile(archive.toFile())) {
            if (zip.isSplitArchive() || !MARKER.equals(zip.getComment()))
                throw new IOException("HANDOFF_FORMAT");
            if (zip.getFileHeaders().size() == 1)
                return decrypt(archive, zip, stage, password);
        }

        // 完整包只取固定名称的密文，避免按外层提供的路径写文件。
        Path nested = Files.createTempFile(stage, ".cipher-", ".zip");
        try (var outer = new ZipFile(archive.toFile())) {
            @Nullable ZipEntry entry = outer.getEntry(PROJECT);
            if (outer.size() != 3 || entry == null || outer.getEntry(TOOL) == null || outer.getEntry("README.md") == null
                    || entry.getSize() <= 0 || entry.getSize() > MAX_BYTES * 2 || entry.getSize() > attrs.size())
                throw new IOException("HANDOFF_FORMAT");
            try (var input = outer.getInputStream(entry); var output = Files.newOutputStream(nested, WRITE, NOFOLLOW_LINKS)) {
                copy(input, output, entry.getSize());
                if (input.read() != -1)
                    throw new IOException("HANDOFF_SIZE");
            }
            try (var zip = new net.lingala.zip4j.ZipFile(nested.toFile())) {
                return decrypt(nested, zip, stage, password);
            }
        } finally {
            Files.deleteIfExists(nested);
        }
    }

    /// 中央目录与本地头均须声明唯一的 AES-256 项目条目。
    private static boolean encrypted(@Nullable AbstractFileHeader header) {
        return header != null && "project.bin".equals(header.getFileName()) && !header.isDirectory()
                && header.isEncrypted() && header.getEncryptionMethod() == EncryptionMethod.AES
                && header.getAesExtraDataRecord() != null
                && header.getAesExtraDataRecord().getAesKeyStrength() == AesKeyStrength.KEY_STRENGTH_256;
    }

    /// 解密到调用方独占的临时目录。必须读到条目末尾通过认证，才能交由上层验签及安装。
    private static @Unmodifiable Set<String> decrypt(Path archive, net.lingala.zip4j.ZipFile zip, Path stage,
                                                   char @Unmodifiable [] password) throws IOException {
        var headers = zip.getFileHeaders();
        if (zip.isSplitArchive() || !MARKER.equals(zip.getComment()) || headers.size() != 1 || !encrypted(headers.get(0)))
            throw new IOException("HANDOFF_HEADER");
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Map<Path, byte[]> secrets = new LinkedHashMap<>();
        try (var raw = Files.newInputStream(archive, NOFOLLOW_LINKS);
             var stream = new ZipInputStream(raw, password)) {
            if (!encrypted(stream.getNextEntry()))
                throw new IOException("HANDOFF_HEADER");
            var input = new DataInputStream(new BufferedInputStream(stream, 65536));
            if (!input.readUTF().equals(MARKER))
                throw new IOException("HANDOFF_FORMAT");
            int count = input.readInt();
            if (count <= 0 || count > MAX_FILES)
                throw new IOException("HANDOFF_COUNT");
            long remaining = MAX_BYTES;
            for (int i = 0; i < count; i++) {
                String name = input.readUTF();
                long size = input.readLong();
                remaining = check(name, size, remaining);
                if (!names.add(name))
                    throw new IOException("HANDOFF_DUPLICATE");
                Path file = stage.resolve(name);
                ScanPaths.createDirectory(Objects.requireNonNull(file.getParent()));
                if (name.equals("secrets/private.der") || name.equals("secrets/storage.toml")) {
                    // 到条目末尾才完成认证。此时之前不将私钥或存储凭据写入临时目录。
                    byte[] data = new byte[(int) size];
                    secrets.put(file, data);
                    input.readFully(data);
                } else {
                    try (var out = Files.newOutputStream(file, CREATE_NEW)) {
                        copy(input, out, size);
                    }
                }
            }
            if (input.read() != -1 || stream.getNextEntry() != null)
                throw new IOException("HANDOFF_TRAILING");
            for (var secret : secrets.entrySet())
                HandoffMaterial.writeSecret(secret.getKey(), secret.getValue());
        } finally {
            secrets.values().forEach(data -> Arrays.fill(data, (byte) 0));
        }
        return Set.copyOf(names);
    }

    /// 流式复制精确长度，拒绝截断，避免按输入文件大小分配内存。
    private static void copy(InputStream input, OutputStream output, long size) throws IOException {
        byte[] buffer = new byte[(int) Math.min(size, 65536)];
        while (size > 0) {
            int n = input.read(buffer, 0, (int) Math.min(size, buffer.length));
            if (n < 0)
                throw new EOFException();
            output.write(buffer, 0, n);
            size -= n;
        }
    }
}
