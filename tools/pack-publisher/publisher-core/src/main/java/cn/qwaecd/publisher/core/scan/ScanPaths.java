package cn.qwaecd.publisher.core.scan;

import java.util.Map;
import java.util.HashMap;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/// 可移植路径约束和输入边界。所有文件系统检查均禁止跟随链接。
@NotNullByDefault
public final class ScanPaths {
    /// 玩家数据、启动器元数据和工具私有目录。
    private static final @Unmodifiable Set<String> PRIVATE = Set.of(
            "saves", "screenshots", "logs", "crash-reports", "backups", "backup", "journeymap",
            "xaero", "xaeroworldmap", "xaerominimap", "voxelmap", "waypoints", "modpack.json",
            "hmclversion.cfg", "hmcl.json", "accounts.json", "launcher_profiles.json", "launcher_accounts.json",
            "versions", "libraries", "assets", "natives", ".hmcl", ".minecraft", "modpack.cfg",
            ".git", ".svn", ".hg", ".publisher", "publisher.toml", "storage.toml", "keys", ".env",
            "usercache.json", "launcher_log.txt", "launcher_settings.json", "instance.cfg", "mmc-pack.json");

    /// 仅提供静态检查。
    private ScanPaths() {
    }

    /// 在已核验的父目录下逐级创建目录，禁止穿过链接或普通文件。
    public static void createDirectory(Path path) throws IOException {
        Path cursor = path.toAbsolutePath().getRoot();
        for (Path segment : path.toAbsolutePath()) {
            cursor = cursor.resolve(segment);
            if (Files.notExists(cursor, LinkOption.NOFOLLOW_LINKS))
                Files.createDirectory(cursor);
            if (!ordinary(cursor).isDirectory())
                throw new IOException("UNSAFE_DIRECTORY");
        }
    }

    /// 检查每个祖先，拒绝符号链接、Windows 目录连接与特殊文件。
    public static BasicFileAttributes check(Path path) throws IOException {
        Path cursor = path.toAbsolutePath().getRoot();
        for (Path segment : path.toAbsolutePath()) {
            cursor = cursor.resolve(segment);
            ordinary(cursor);
        }
        return ordinary(cursor);
    }

    /// 仅读取当前节点，调用方应先检查其父目录。
    public static BasicFileAttributes ordinary(Path path) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attrs.isSymbolicLink() || attrs.isOther() || !(attrs.isDirectory() || attrs.isRegularFile()))
            throw new IOException("UNSAFE_NODE");
        return attrs;
    }

    /// 禁止盘符、空段、穿越、保留名和 Windows 路径别名。
    public static boolean valid(String relative) {
        for (String part : relative.split("/", -1)) {
            if (part.isEmpty() || part.endsWith(".") || part.endsWith(" ")
                    || part.matches("(?i)(con|prn|aux|nul|com[1-9¹²³]|lpt[1-9¹²³])(\\..*)?")
                    || part.chars().anyMatch(c -> Character.isISOControl(c) || "<>:\"\\|?*".indexOf(c) >= 0))
                return false;
        }
        return true;
    }

    /// 对磁盘清单执行与扫描一致的静态保护检查。
    public static boolean privateTarget(String path) {
        for (String part : path.split("/"))
            if (PRIVATE.contains(part.toLowerCase(Locale.ROOT)))
                return true;
        return false;
    }

    /// 显式包含私有目录的后代也视为显式包含私有数据。
    public static boolean reserved(ScanRequest request, Path path) {
        for (Path segment : request.root().relativize(path)) {
            if (PRIVATE.contains(segment.toString().toLowerCase(Locale.ROOT)))
                return true;
        }
        String first = request.root().relativize(path).getName(0).toString();
        if (first.equalsIgnoreCase(request.root().getFileName() + ".json")
                || first.equalsIgnoreCase(request.root().getFileName() + ".jar"))
            return true;
        return request.protectedPaths().stream().anyMatch(path::startsWith);
    }

    /// 检查声明的输入范围与私有路径，尚未应用排除规则。定位已排除的文件也需通过此检查。
    public static boolean inScope(ScanRequest request, String path) {
        return valid(path) && !reserved(request, request.root().resolve(path))
                && request.include().stream().anyMatch(dir -> path.equals(dir) || path.startsWith(dir + "/"));
    }

    /// 同步只能写入用户明确纳入扫描范围的地址，祖先排除规则与扫描器相同。
    public static boolean writable(ScanRequest request, String path) {
        return inScope(request, path) && !excluded(request, path, new HashMap<>());
    }

    /// 扫描与同步写入均需检查文件及所有祖先目录。
    static boolean excluded(ScanRequest request, String path, Map<String, Pattern> patterns) {
        for (var exclude : request.exclude()) {
            var pattern = patterns.computeIfAbsent(exclude, ScanPaths::glob);
            for (int end = path.length(); end > 0; end = path.lastIndexOf('/', end - 1))
                if (pattern.matcher(path.substring(0, end)).matches())
                    return true;
        }
        return false;
    }

    /// 仅星号具备模式语义，双星号目录可匹配零层。
    static Pattern glob(String value) {
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            if (value.startsWith("**/", i) && (i == 0 || value.charAt(i - 1) == '/')) {
                regex.append("(?:.*/)?");
                i += 2;
            } else if (value.startsWith("**", i)) {
                regex.append(".*");
                i++;
            } else if (value.charAt(i) == '*') {
                regex.append("[^/]*");
            } else {
                regex.append(Pattern.quote(value.substring(i, i + 1)));
            }
        }
        return Pattern.compile(regex.toString());
    }
}
