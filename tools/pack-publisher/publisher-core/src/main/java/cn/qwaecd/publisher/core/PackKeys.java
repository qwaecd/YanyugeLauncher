package cn.qwaecd.publisher.core;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/// Ed25519 密钥文件和 v1 原始字节签名。只向调用方返回公开标识。
@NotNullByDefault
public final class PackKeys {
    /// 不持有密钥状态。
    private PackKeys() {
    }

    /// 对外展示的 SPKI 和小写 SHA-256 指纹。
    @NotNullByDefault
    public record Identity(String publicKey, String fingerprint) {
    }

    /// 显式生成独立 PEM 密钥对。文件均以独占创建方式写入。
    public static Identity generate(Path directory) throws IOException, GeneralSecurityException {
        ScanPaths.createDirectory(directory);
        Path pub = directory.resolve("public-key.pem");
        Path secret = directory.resolve("private-key.pem");
        if (Files.exists(pub, NOFOLLOW_LINKS) || Files.exists(secret, NOFOLLOW_LINKS))
            throw new java.nio.file.FileAlreadyExistsException("key");
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte @Unmodifiable [] spki = pair.getPublic().getEncoded();
        java.nio.file.attribute.FileAttribute<?> @Unmodifiable [] attrs = Files.getFileStore(directory).supportsFileAttributeView("posix")
                ? new java.nio.file.attribute.FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(
                        PosixFilePermissions.fromString("rw-------"))}
                : new java.nio.file.attribute.FileAttribute<?>[0];
        try (var channel = Files.newByteChannel(secret, java.util.Set.of(CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE), attrs);
             var stream = java.nio.channels.Channels.newOutputStream(channel)) {
            stream.write(pem("PRIVATE", pair.getPrivate().getEncoded()));
            Files.write(pub, pem("PUBLIC", spki), CREATE_NEW);
        }
        return new Identity(Base64.getEncoder().encodeToString(spki),
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(spki)));
    }

    /// PEM 使用固定标签与 LF 行尾。
    private static byte @Unmodifiable [] pem(String type, byte @Unmodifiable [] bytes) {
        String body = Base64.getMimeEncoder(64, new byte[]{10}).encodeToString(bytes);
        return ("-----BEGIN " + type + " KEY-----\n" + body + "\n-----END " + type + " KEY-----\n").getBytes(US_ASCII);
    }

    /// 只接受单份 PEM 或 DER，另允许公钥为纯 SPKI Base64。
    private static byte[] read(Path file, String type) throws GeneralSecurityException {
        try {
            if (!ScanPaths.check(file).isRegularFile())
                throw new InvalidKeyException();
            try (var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
                byte[] bytes = in.readNBytes(16385);
                if (bytes.length == 0 || bytes.length > 16384)
                    throw new InvalidKeyException();
                if (bytes[0] == 0x30)
                    return bytes;
                String text = new String(bytes, US_ASCII).strip();
                String start = "-----BEGIN " + type + " KEY-----";
                String end = "-----END " + type + " KEY-----";
                if (text.startsWith(start) && text.endsWith(end))
                    text = text.substring(start.length(), text.length() - end.length());
                else if (!type.equals("PUBLIC"))
                    throw new InvalidKeyException();
                return Base64.getDecoder().decode(text.replaceAll("\\s+", ""));
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new InvalidKeyException();
        }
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
    static byte @Unmodifiable [] sign(Path key, String url, byte @Unmodifiable [] raw) throws GeneralSecurityException {
        byte[] der = read(key, "PRIVATE");
        try {
            var engine = Signature.getInstance("Ed25519");
            engine.initSign(KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(der)));
            update(engine, url, raw);
            return engine.sign();
        } finally {
            Arrays.fill(der, (byte) 0);
        }
    }

    /// 仅信任显式配置的公钥，拒绝非 64 字节签名。
    static void verify(List<PublicKey> trust, String url, byte @Unmodifiable [] raw,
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
