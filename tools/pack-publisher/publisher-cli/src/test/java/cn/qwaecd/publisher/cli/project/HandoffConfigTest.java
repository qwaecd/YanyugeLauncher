package cn.qwaecd.publisher.cli.project;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// 只验证配置转换与隔离，不联网、不要求实际游戏或签名文件。
@NotNullByDefault
class HandoffConfigTest {
    /// 用于测试内联 COS 连接及其凭据来源的虚构目标。
    private static final String CLOUD = """

            [storage.cloud]
            type = "cos"
            region = "ap-shanghai"
            bucket = "example-1234567890"
            [storage.cloud.credentials]
            """;

    /// 每例使用独立的临时交接目录。
    @TempDir
    Path dir;

    /// 从实际模板构造项目，避免遗漏必填字段或依赖开发机文件。
    private String template() throws IOException {
        try (var stream = Objects.requireNonNull(getClass().getResourceAsStream("/publisher.toml"))) {
            return new String(stream.readAllBytes(), UTF_8);
        }
    }

    /// 在临时目录中模拟解密得到的两个配置文件，完成后清除导出缓冲区。
    private void write(HandoffConfig portable) throws IOException {
        try (portable) {
            Files.write(dir.resolve("publisher.toml"), portable.project());
            Files.write(Files.createDirectory(dir.resolve("secrets")).resolve("storage.toml"), portable.storage());
        }
        assertArrayEquals(new byte[portable.storage().length], portable.storage());
    }

    /// 保留命名表、规则次序、更新说明、整数类型和临时凭据。原始树始终处于脱敏状态。
    @Test
    void selectedSharedConnection() throws IOException {
        String secret = UUID.randomUUID() + "\\+/\"";
        Path file = Files.writeString(dir.resolve("source.toml"), template()
                .replace("[publish]", "[publish]\nstorage_config = 'external.toml'")
                .replace("revision = \"auto\"", "revision = 9007199254740993\nchangelog = \"首行\\n下一行\"")
                .replace("providers = [\"modrinth\", \"curseforge\"]", "providers = []")
                .replace("./keys/public-key.pem", "../first.pem\", \"../second.pem") + """

                [[rules]]
                match = "config/中文/*.cfg"
                policy = "preserve"
                [targets."正式.服"]
                storage = "云.端"
                public_url = "https://example.org/packs/"
                prefix = "release/"
                """);
        Files.writeString(dir.resolve("external.toml"), """
                [storage."云.端"]
                type = "cos"
                region = "ap-shanghai"
                bucket = "example-1234567890"
                [storage."云.端".credentials]
                secret_id = "SYNTHETIC_ID"
                secret_key = '%s'
                session_token = "SYNTHETIC_TOKEN"
                [storage.unselected]
                type = "cos"
                region = "ap-shanghai"
                bucket = "unused-1234567890"
                [storage.unselected.credentials]
                secret_id_env = "UNUSED_SYNTHETIC_ID"
                secret_key_env = "UNUSED_SYNTHETIC_KEY"
                """.formatted(secret));
        var connections = new Configuration();
        var source = connections.load(file, Map.of("publish.target", "正式.服"), false);
        assertTrue(connections.errors.isEmpty());
        JsonObject before = source.deepCopy();
        write(HandoffConfig.create(source, connections));
        assertEquals(before, source);

        var received = HandoffConfig.validate(dir);
        var reload = new Configuration();
        assertEquals(received, reload.load(dir.resolve("publisher.toml"), Map.of(), false));
        assertEquals(1, received.getAsJsonObject("targets").size());
        assertEquals(1, received.getAsJsonObject("storage").size());
        assertEquals(source.getAsJsonObject("targets").get("正式.服"), received.getAsJsonObject("targets").get("正式.服"));
        for (String field : List.of("pack", "game", "rules", "sources", "upload", "verify"))
            assertEquals(source.get(field), received.get(field));
        assertEquals(9007199254740993L, received.getAsJsonObject("pack").get("revision").getAsLong());
        assertEquals("./secrets/public-1.der", received.getAsJsonObject("signing")
                .getAsJsonArray("trusted_public_keys").get(1).getAsString());
        assertFalse(Files.readString(dir.resolve("publisher.toml")).contains("SYNTHETIC"));
        assertFalse(received.toString().contains("SYNTHETIC"));
        assertFalse(Files.readString(dir.resolve("secrets/storage.toml")).contains("unselected"));
        var credentials = reload.cosCredentials("云.端");
        assertFalse(credentials.fromEnvironment());
        assertEquals("SYNTHETIC_ID", credentials.secretId());
        assertTrue(secret.equals(credentials.secretKey()));
        assertEquals("SYNTHETIC_TOKEN", credentials.sessionToken());
    }

    /// 接收端仅可引用自己的目录，拒绝主配置及共享文件中的路径替换。
    @ParameterizedTest
    @CsvSource({
            "publisher.toml, ./secrets/storage.toml, ../outside.toml",
            "publisher.toml, ./client, ../client",
            "publisher.toml, ./dist, ../dist",
            "publisher.toml, ./secrets/private.der, ../private.der",
            "publisher.toml, ./secrets/public-0.der, ../public.der",
            "publisher.toml, ./changelog.txt, ../changelog.txt",
            "secrets/storage.toml, ../staging, ../../staging"
    })
    void localPaths(String path, String expected, String replacement) throws IOException {
        Path file = Files.writeString(dir.resolve("source.toml"), template()
                .replace("[pack]", "[pack]\nchangelog_file = '../original.md'")
                .replace("./staging", "../local-site"));
        var connections = new Configuration();
        var config = connections.load(file, Map.of(), false);
        assertTrue(connections.errors.isEmpty());
        write(HandoffConfig.create(config, connections));
        assertEquals(new Configuration().load(dir.resolve("publisher.toml"), Map.of(), false), HandoffConfig.validate(dir));
        Path component = dir.resolve(path);
        String original = Files.readString(component);
        assertTrue(original.contains(expected));
        Files.writeString(component, original.replace(expected, replacement));
        assertThrows(IOException.class, () -> HandoffConfig.validate(dir));
    }

    /// 配置检查只验证变量名，交接时则必须得到完整的实际凭据。
    @Test
    void absentCredentials() throws IOException {
        Path file = Files.writeString(dir.resolve("source.toml"), template().replace("storage = \"local\"", "storage = 'cloud'") + CLOUD + """
                secret_id_env = "UNSET_SYNTHETIC_ID"
                secret_key_env = "UNSET_SYNTHETIC_KEY"
                """);
        var connections = new Configuration();
        var config = connections.load(file, Map.of(), false);
        assertTrue(connections.errors.isEmpty());
        assertThrows(IOException.class, () -> HandoffConfig.create(config, connections));
    }

    /// 即使 TOML 本身合法，交接也拒绝脱敏占位符和指向接收端环境的 COS 凭据。
    @Test
    void requireActualCredentials() throws IOException {
        String source = template().replace("storage = \"local\"", "storage = 'cloud'") + CLOUD + """
                secret_id = "SYNTHETIC_ID"
                secret_key = "***"
                """;
        Path file = Files.writeString(dir.resolve("source.toml"), source);
        var masked = new Configuration();
        var config = masked.load(file, Map.of(), false);
        assertTrue(masked.errors.isEmpty());
        assertThrows(IOException.class, () -> HandoffConfig.create(config, masked));

        Files.writeString(file, source.replace("***", UUID.randomUUID().toString()));
        var connections = new Configuration();
        write(HandoffConfig.create(connections.load(file, Map.of(), false), connections));
        Path shared = dir.resolve("secrets/storage.toml");
        assertFalse(Files.readString(shared).contains("session_token"));
        Files.writeString(shared, CLOUD + """
                secret_id_env = "SYNTHETIC_ID"
                secret_key_env = "SYNTHETIC_SECRET"
                """);
        assertThrows(IOException.class, () -> HandoffConfig.validate(dir));
    }
}
