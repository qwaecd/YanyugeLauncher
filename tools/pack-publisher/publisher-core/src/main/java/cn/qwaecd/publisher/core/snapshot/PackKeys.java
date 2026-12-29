package cn.qwaecd.publisher.core.snapshot;

import cn.qwaecd.publisher.core.scan.ScanPaths;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/// Ed25519 密钥文件和 v1 原始字节签名。仅在交接时向接收方提供经过配对验证的私钥副本。
@NotNullByDefault
public final class PackKeys {
    /// 单个密钥文件的原始字节上限。
    static final int MAX_KEY_BYTES = 16384;

    /// 不持有密钥状态。
    private PackKeys() {
    }

    /// 对外展示的 SPKI 和小写 SHA-256 指纹。
    @NotNullByDefault
    public record Identity(String publicKey, String fingerprint) {
    }

    /// 显式生成独立 PEM 密钥对。文件均以独占创建方式写入。
    public static Identity generate(Path directory) throws IOException, GeneralSecurityException {
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] der = pair.getPrivate().getEncoded();
        byte[] secret = pem("PRIVATE", der);
        try {
            writePair(directory, "private-key.pem", secret, "public-key.pem", pem("PUBLIC", pair.getPublic().getEncoded()));
            return identity(pair.getPublic());
        } finally {
            Arrays.fill(der, (byte) 0);
            Arrays.fill(secret, (byte) 0);
        }
    }

    /// 生成与签名脚本相同的 SPKI 指纹。
    private static Identity identity(PublicKey key) throws GeneralSecurityException {
        byte @Unmodifiable [] spki = key.getEncoded();
        return new Identity(Base64.getEncoder().encodeToString(spki),
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(spki)));
    }

    /// 先独占创建公钥，再写入受限的私钥。失败只撤销本次新建的文件。
    private static void writePair(Path directory, String privateName, byte @Unmodifiable [] secret,
                          String publicName, byte @Unmodifiable [] pub) throws IOException {
        ScanPaths.createDirectory(directory);
        Path publicFile = directory.resolve(publicName);
        writeNew(publicFile, pub, false);
        try {
            writeNew(directory.resolve(privateName), secret, true);
        } catch (IOException | RuntimeException e) {
            Files.delete(publicFile);
            throw e;
        }
    }

    /// 交接私钥和凭据一律限制访问权限，调用方没有关闭保护的选项。
    public static void writeSecret(Path file, byte @Unmodifiable [] data) throws IOException {
        writeNew(file, data, true);
    }

    /// 限制敏感文件访问权限后才写入内容。已有文件或链接一律不打开。
    private static void writeNew(Path file, byte @Unmodifiable [] data, boolean secret) throws IOException {
        boolean posix = secret && Files.getFileStore(file.toAbsolutePath().getParent()).supportsFileAttributeView("posix");
        FileAttribute<?> @Unmodifiable [] attrs = posix
                ? new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                : new FileAttribute<?>[0];
        var channel = Files.newByteChannel(file, Set.of(CREATE_NEW, WRITE), attrs);
        try (var stream = java.nio.channels.Channels.newOutputStream(channel)) {
            if (secret && !posix) {
                @Nullable var acl = Files.getFileAttributeView(file, AclFileAttributeView.class, NOFOLLOW_LINKS);
                if (acl == null)
                    throw new IOException("KEY_PERMISSIONS");
                acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
            }
            stream.write(data);
        } catch (IOException | RuntimeException e) {
            Files.delete(file);
            throw e;
        }
    }

    /// PEM 使用固定标签与 LF 行尾。
    private static byte[] pem(String type, byte @Unmodifiable [] bytes) {
        String body = Base64.getMimeEncoder(64, new byte[]{10}).encodeToString(bytes);
        return ("-----BEGIN " + type + " KEY-----\n" + body + "\n-----END " + type + " KEY-----\n").getBytes(US_ASCII);
    }

    /// 有界读取原始密钥，归档和校验使用同一份字节。
    private static byte[] keyFile(Path file) throws IOException, InvalidKeyException {
        if (!ScanPaths.check(file).isRegularFile())
            throw new InvalidKeyException();
        try (var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(MAX_KEY_BYTES + 1);
            if (bytes.length == 0 || bytes.length > MAX_KEY_BYTES) {
                Arrays.fill(bytes, (byte) 0);
                throw new InvalidKeyException();
            }
            return bytes;
        }
    }

    /// 只接受单份 PEM 或 DER，另允许公钥为纯 SPKI Base64。
    private static byte[] decode(byte @Unmodifiable [] bytes, String type) throws InvalidKeyException {
        if (bytes.length == 0)
            throw new InvalidKeyException();
        if (bytes[0] == 0x30)
            return bytes.clone();
        String text = new String(bytes, US_ASCII).strip();
        String start = "-----BEGIN " + type + " KEY-----";
        String end = "-----END " + type + " KEY-----";
        if (text.startsWith(start) && text.endsWith(end))
            text = text.substring(start.length(), text.length() - end.length());
        else if (!type.equals("PUBLIC"))
            throw new InvalidKeyException();
        try {
            return Base64.getDecoder().decode(text.replaceAll("\\s+", ""));
        } catch (IllegalArgumentException e) {
            throw new InvalidKeyException();
        }
    }

    /// 独立使用密钥时只保留解码后的 DER。
    private static byte[] read(Path file, String type) throws InvalidKeyException {
        try {
            byte[] bytes = keyFile(file);
            try {
                return decode(bytes, type);
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        } catch (IOException e) {
            throw new InvalidKeyException();
        }
    }

    /// 从指定的 PEM 或 DER 文件读取 Ed25519 私钥，清空临时解码缓冲。
    private static PrivateKey privateKey(Path path) throws GeneralSecurityException {
        byte[] der = read(path, "PRIVATE");
        try {
            return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(der));
        } finally {
            Arrays.fill(der, (byte) 0);
        }
    }

    /// 先核对轮换期间的可信公钥，再交付同一把私钥的 DER 副本。接收方负责使用后清零。
    public static Identity exportVerified(Path path, List<PublicKey> anchors, Consumer<byte[]> receive)
            throws GeneralSecurityException {
        var key = privateKey(path);
        var identity = checkPair(key, anchors);
        receive.accept(key.getEncoded());
        return identity;
    }

    /// 以独立消息试签，返回轮换期间与当前私钥配对的那枚可信公钥标识。
    private static Identity checkPair(PrivateKey secret, List<PublicKey> anchors) throws GeneralSecurityException {
        var engine = Signature.getInstance("Ed25519");
        byte @Unmodifiable [] message = "Yanyuge-KeyPair/v1".getBytes(US_ASCII);
        engine.initSign(secret);
        engine.update(message);
        byte @Unmodifiable [] signature = engine.sign();
        for (var key : anchors) {
            engine.initVerify(key);
            engine.update(message);
            if (engine.verify(signature))
                return identity(key);
        }
        throw new InvalidKeyException();
    }

    /// 导入外部信任锚点。任一文件无效时拒绝继续。
    public static PublicKey trusted(Path path) throws GeneralSecurityException {
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(read(path, "PUBLIC")));
    }

    /// 不规范化地址，不重新编码清单或预先计算摘要。
    private static void update(Signature engine, String url, byte @Unmodifiable [] raw) throws SignatureException {
        engine.update(("YanyugeServer/v1\n" + url + "\n").getBytes(US_ASCII));
        engine.update(raw);
    }

    /// 从 PKCS#8 签名，并清空解码后的私钥缓冲。
    public static byte @Unmodifiable [] sign(Path key, String url, byte @Unmodifiable [] raw) throws GeneralSecurityException {
        var engine = Signature.getInstance("Ed25519");
        engine.initSign(privateKey(key));
        update(engine, url, raw);
        return engine.sign();
    }

    /// 仅信任显式配置的公钥，拒绝非 64 字节签名。
    public static void verify(List<PublicKey> trust, String url, byte @Unmodifiable [] raw,
                       byte @Unmodifiable [] signature) throws GeneralSecurityException {
        if (signature.length != 64)
            throw new SignatureException();
        for (PublicKey key : trust) {
            var engine = Signature.getInstance("Ed25519");
            engine.initVerify(key);
            update(engine, url, raw);
            if (engine.verify(signature))
                return;
        }
        throw new SignatureException();
    }
}
