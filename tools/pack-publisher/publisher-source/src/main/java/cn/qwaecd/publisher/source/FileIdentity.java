package cn.qwaecd.publisher.source;

import org.jetbrains.annotations.NotNullByDefault;

import cn.qwaecd.publisher.core.scan.ScanPaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/// 平台匹配用摘要。SHA-256 始终与本次扫描核对。
@NotNullByDefault
record FileIdentity(String sha1, String sha512, String md5, long fingerprint, long size) {
    /// 先读取原始字节计算摘要与过滤长度，只有 CurseForge 才需要第二遍。
    static FileIdentity read(Path file, String expected, long size, boolean curse) throws IOException {
        if (ScanPaths.check(file).size() != size)
            throw new IOException("CHANGED");
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            var sha1 = MessageDigest.getInstance("SHA-1");
            var sha256 = MessageDigest.getInstance("SHA-256");
            var sha512 = MessageDigest.getInstance("SHA-512");
            var md5 = MessageDigest.getInstance("MD5");
            byte[] buffer = new byte[65536];
            int length = 0;
            for (int n; (n = input.read(buffer)) >= 0;) {
                sha1.update(buffer, 0, n);
                sha256.update(buffer, 0, n);
                sha512.update(buffer, 0, n);
                md5.update(buffer, 0, n);
                if (curse) {
                    for (int i = 0; i < n; i++)
                        if (included(buffer[i]))
                            length++;
                }
            }
            var hex = HexFormat.of();
            if (!expected.equals(hex.formatHex(sha256.digest())))
                throw new IOException("CHANGED");
            return new FileIdentity(hex.formatHex(sha1.digest()), hex.formatHex(sha512.digest()),
                    hex.formatHex(md5.digest()), curse ? fingerprint(file, length) : 0, size);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /// CurseForge 只忽略这四个 ASCII 空白字节。
    private static boolean included(byte b) {
        return b != 9 && b != 10 && b != 13 && b != 32;
    }

    /// 按小端字节流计算 CurseForge 使用的无符号 MurmurHash2，种子为 1。
    private static long fingerprint(Path file, int length) throws IOException {
        int m = 0x5bd1e995;
        int hash = length ^ 1;
        int word = 0;
        int shift = 0;
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = input.read(buffer)) >= 0;) {
                for (int i = 0; i < n; i++) {
                    if (!included(buffer[i]))
                        continue;
                    word |= (buffer[i] & 255) << shift;
                    shift += 8;
                    if (shift == 32) {
                        word *= m;
                        word ^= word >>> 24;
                        hash = hash * m ^ word * m;
                        word = 0;
                        shift = 0;
                    }
                }
            }
        }
        if (shift != 0)
            hash = (hash ^ word) * m;
        hash ^= hash >>> 13;
        hash *= m;
        return Integer.toUnsignedLong(hash ^ hash >>> 15);
    }
}
