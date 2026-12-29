package cn.qwaecd.publisher.core.scan;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// 临时合成文件验证扫描边界，不依赖实际游戏或平台。
@NotNullByDefault
class PackScannerTest {
    /// 合成输入根。
    @TempDir
    Path root;

    /// 创建一个普通样本。
    private Path file(String path, String content) throws IOException {
        Path dest = root.resolve(path);
        Files.createDirectories(dest.getParent());
        return Files.writeString(dest, content);
    }

    /// 合成描述文件和不可执行的嵌套依赖。
    private void jar(String name, String key, String text) throws IOException {
        Path dest = file("mods/" + name, "");
        try (var zip = new ZipOutputStream(Files.newOutputStream(dest))) {
            zip.putNextEntry(new ZipEntry(key));
            zip.write(text.getBytes(UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("META-INF/jars/nested.jar"));
            zip.write(0);
        }
    }

    /// 使用固定规则扫描，覆盖重复包含、Glob、私有路径及权限。
    private ScanResult scan(String @Unmodifiable ... paths) {
        return PackScanner.scan(new ScanRequest(root, List.of(paths), List.of("**/*.bak", "config/tmp"),
                List.of("mods"), true, Set.of("opt"), Set.of("must"), List.of(
                new ScanRequest.Rule("config/**", "script", "once"),
                new ScanRequest.Rule("config/*.txt", null, "managed"),
                new ScanRequest.Rule("mods/**", "other", "preserve")),
                List.of("mods/local/**"), Set.of(root.resolve("config/output"))), ignored -> {});
    }

    /// 交接包及旧密钥包即使改成普通资源的名字也不得进入构建或报告。
    @ParameterizedTest
    @ValueSource(strings = {"Yanyuge-Pack-Handoff/v1", "Yanyuge-Pack-Keys/v1"})
    void blocksRenamedHandoff(String marker) throws IOException {
        Path renamed = file("config/renamed.dat", "");
        try (var zip = new ZipOutputStream(Files.newOutputStream(renamed))) {
            zip.setComment(marker);
            zip.putNextEntry(new ZipEntry("data"));
            zip.write(0);
        }
        file("config/ordinary.txt", "regular content");
        var result = scan("config");
        assertTrue(result.errors().contains(new ScanDiagnostic("SENSITIVE")));
        assertFalse(result.toString().contains("renamed"));
        assertEquals(List.of("config/ordinary.txt"), result.files().stream()
                .filter(f -> f.status().equals("candidate")).map(ScanResult.Entry::path).toList());
    }

    /// 五种格式只提取顶层真实 ID，忽略依赖声明和嵌套内容。
    @Test
    void loaders() throws IOException {
        jar("a.JAR", "META-INF/neoforge.mods.toml", "[[mods]]\nmodId='z'\n[[mods]]\nmodId='opt'\n[[mods]]\nmodId='z'");
        jar("b.jar", "META-INF/mods.toml", "[[mods]]\nmodId='must'\n[[dependencies.must]]\nmodId='ignored'");
        jar("c.jar", "fabric.mod.json", "{\"id\":\"fabric\",\"jars\":[{\"file\":\"nested.jar\"}]}");
        jar("d.jar", "quilt.mod.json", "{\"quilt_loader\":{\"id\":\"quilt\"}}");
        jar("local/e.jar", "mcmod.info", "{\"modList\":[{\"modid\":\"old\"}]}");
        var result = scan("mods", "mods/b.jar");
        assertTrue(result.errors().isEmpty());
        assertEquals(List.of("neoforge", "forge", "fabric", "quilt", "legacyforge"),
                result.files().stream().map(ScanResult.Entry::loader).toList());
        assertEquals(List.of("opt", "z"), result.files().get(0).modIds());
        assertEquals(false, result.files().get(0).required());
        assertEquals(List.of("must"), result.files().get(1).modIds());
        assertEquals(true, result.files().get(1).required());
        assertEquals("FORCE_LOCAL", result.files().get(4).reason());
        assertTrue(result.warnings().toString().contains("CUSTOM_MOD_PATH"));
        assertTrue(result.files().stream().allMatch(f -> "managed".equals(f.policy()) && "mod".equals(f.kind())));
    }

    /// 未知、损坏和缺元数据的 JAR 必须原样降级，且无 Mod 权限。
    @Test
    void fallback() throws IOException {
        file("mods/bad.jar", "abc");
        jar("broken.jar", "fabric.mod.json", "{");
        jar("missing.jar", "other.json", "{}");
        file("mods/skip.jar.disabled", "disabled");
        file("outside.jar", "abc");
        var result = scan("mods", "outside.jar");
        assertEquals(3, result.files().stream().filter(f -> f.reason().equals("UNKNOWN_JAR")).count());
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                result.files().get(0).sha256());
        assertTrue(result.files().stream().allMatch(f -> f.modIds() == null && f.required() == null));
        assertEquals("DISABLED", result.files().get(3).reason());
        assertEquals("LOCAL", result.files().get(4).reason());
        assertTrue(result.warnings().toString().contains("MISSING_ID"));
    }

    /// 共享身份列出全部路径，单个 JAR 内互斥声明阻塞。
    @Test
    void collisions() throws IOException {
        jar("a.jar", "mcmod.info", "[{\"modid\":\"must\"},{\"modid\":\"opt\"}]");
        jar("b.jar", "fabric.mod.json", "{\"id\":\"must\"}");
        file("mods/b.jar.disabled/child", "abc");
        var result = scan("mods");
        assertTrue(result.errors().contains(ScanDiagnostic.file("MOD_POLICY_CONFLICT", "mods/a.jar")));
        assertTrue(result.errors().contains(ScanDiagnostic.file("PATH_CONFLICT", "mods/b.jar.disabled/child")));
        assertTrue(result.warnings().contains(new ScanDiagnostic("DUPLICATE_ID", null, "must mods/a.jar, mods/b.jar")));
    }

    /// 单星号不跨目录，双星号可匹配零层；隐含目录不扩大包含范围。
    @Test
    void filtering() throws IOException {
        for (String name : List.of("config/.hide.txt", "config/deep/a.txt", "config/tmp/a", "config/sub/file.bak",
                "a.bak", "options.txt", "servers.dat", "scripts/a", "unused"))
            file(name, "abc");
        var result = scan("config", "config/.hide.txt", "config/tmp/a", "a.bak", "servers.dat", "options.txt", "scripts");
        var included = result.files().stream().filter(f -> f.status().equals("candidate")).toList();
        assertEquals(List.of("config/.hide.txt", "config/deep/a.txt", "options.txt", "scripts/a", "servers.dat"),
                included.stream().map(ScanResult.Entry::path).toList());
        assertEquals(List.of("managed", "once", "once", "managed", "once"),
                included.stream().map(ScanResult.Entry::policy).toList());
        assertEquals("script", included.get(0).kind());
        assertTrue(result.errors().isEmpty());
    }

    /// 明确请求私有路径失败，递归发现不展开，疑似密钥与缺失输入共同阻塞。
    @Test
    void sensitive() throws IOException {
        file("config/.git/secret", "hidden");
        file("config/output/secret", "hidden");
        file("config/data.txt", "-----BEGIN PRIVATE KEY-----");
        file("config/readme", "abc");
        var result = scan("config", "missing", "logs/private", "modpack.cfg");
        assertTrue(result.errors().contains(new ScanDiagnostic("PRIVATE")));
        assertTrue(result.errors().contains(new ScanDiagnostic("SENSITIVE")));
        assertTrue(result.errors().contains(ScanDiagnostic.file("MISSING", "missing")));
        assertTrue(result.warnings().contains(new ScanDiagnostic("PRIVATE")));
        assertFalse(result.toString().contains("secret"));
        assertFalse(result.toString().contains("data.txt"));
        assertTrue(scan("config/output").errors().contains(new ScanDiagnostic("EMPTY_SCAN")));
    }

    /// 默认策略和普通 JAR 不受 Mod 规则影响。
    @Test
    void defaults() throws IOException {
        for (String name : List.of("config/a", "defaultconfigs/a", "kubejs/a", "resourcepacks/a", "shaderpacks/a"))
            file(name, "abc");
        var request = new ScanRequest(root, List.of("config", "defaultconfigs", "kubejs", "resourcepacks", "shaderpacks"),
                List.of(), List.of("mods"), false, Set.of(), Set.of(), List.of(), List.of(), Set.of());
        var result = PackScanner.scan(request, ignored -> {});
        assertEquals(List.of("config", "config", "script", "resourcepack", "shaderpack"),
                result.files().stream().map(ScanResult.Entry::kind).toList());
        assertEquals("preserve", result.files().get(0).policy());
        assertEquals("managed", result.files().get(1).policy());
    }

    /// 无论宿主文件系统大小写行为如何，都拒绝冲突的目标名。
    @Test
    void caseConflict() throws IOException {
        file("config/a", "one");
        file("config/A", "two");
        assertTrue(scan("config/a", "config/A").errors().stream().anyMatch(s -> s.code().equals("PATH_CONFLICT")));
    }

    /// 模拟首项处理完成后第二个显式输入消失，保留可读项。
    @Test
    void interruptedInput() throws IOException {
        file("a", "one");
        Path next = file("b", "two");
        var request = new ScanRequest(root, List.of("a", "b"), List.of(), List.of("mods"),
                false, Set.of(), Set.of(), List.of(), List.of(), Set.of());
        var result = PackScanner.scan(request, ignored -> assertDoesNotThrow(() -> Files.delete(next)));
        assertTrue(result.errors().contains(ScanDiagnostic.file("MISSING", "b")));
        assertEquals("candidate", result.files().get(0).status());
    }

    /// 所有平台使用相同的目标路径词法约束。
    @ParameterizedTest
    @ValueSource(strings = {"", "../outside", "/abs", "C:/abc", "mods//a", "x/CON.jar", "lpt¹.txt", "x.", "x ", "a\\b"})
    void invalid(String name) {
        assertTrue(scan(name).errors().contains(new ScanDiagnostic("INVALID_PATH")));
    }

    /// 在支持符号链接的平台尝试实际链接；Windows 无创建权限时使用目录连接。
    @Test
    void links() throws Exception {
        Path outside = Files.createDirectory(root.resolve("other"));
        file("other/hidden", "abc");
        Path link = root.resolve("link");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (IOException e) {
            if (!System.getProperty("os.name").startsWith("Windows"))
                throw e;
            assertEquals(0, new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", "link", "other")
                    .directory(root.toFile()).start().waitFor());
        }
        assertTrue(scan("link").errors().contains(ScanDiagnostic.file("UNSAFE_OR_UNREADABLE", "link")));
        assertTrue(scan("link/hidden").errors().contains(ScanDiagnostic.file("UNSAFE_OR_UNREADABLE", "link/hidden")));
    }
}
