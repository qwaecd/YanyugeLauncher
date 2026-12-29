package cn.qwaecd.publisher.cli;

import cn.qwaecd.publisher.cli.project.ProjectAssertions;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/// 项目配置的语法、覆盖规则和脱敏输出。
@NotNullByDefault
class ConfigurationCliTest extends PublisherFixture {
    /// 模板通过严格模式，覆盖仅对本次展示生效，不写入项目。
    @Test
    void templateAndOverrides() throws IOException {
        Path file = template();
        String original = Files.readString(file);
        invoke(3, "init", "--config", file.toString());
        invoke(0, "--config", file.toString(), "config", "validate", "--strict");
        JsonObject config = invoke(0, "config", "show", "--config", file.toString(), "--debug",
                "--version", "预览", "--input", "客户端", "--output", "产物", "--target", "staging",
                "--changelog-file", "变更.md").getAsJsonObject("data");
        assertEquals("预览", config.getAsJsonObject("pack").get("version").getAsString());
        assertEquals("变更.md", config.getAsJsonObject("pack").get("changelog_file").getAsString());
        assertEquals("客户端", config.getAsJsonObject("input").get("root").getAsString());
        assertEquals("产物", config.getAsJsonObject("output").get("directory").getAsString());
        assertEquals(4, config.getAsJsonObject("upload").get("concurrency").getAsInt());
        assertEquals("***", config.getAsJsonObject("signing").get("private_key_env").getAsString());
        assertEquals(original, Files.readString(file));
        try (var files = Files.list(dir)) {
            assertEquals(List.of(file), files.toList());
        }
    }

    /// 字段文档与校验表保持一致，不为必填项虚构默认值。
    @Test
    void schemaAndHelp() {
        var schema = invoke(0, "docs", "config-schema").getAsJsonObject("data");
        assertEquals(1, schema.get("configVersion").getAsInt());
        ProjectAssertions.schema(schema);
        assertTrue(invoke(0, "docs", "--all").toString().contains("操作指南"));
        assertTrue(invoke(0, "config", "show", "--help").toString().contains("脱敏配置"));
        invoke(2, "docs", "../publisher.toml");
        invoke(2, "config");
        invoke(2, "config", "validate", "--config");
        invoke(2, "--PRIVATE_SENTINEL");
        invoke(2, "init", "--quiet", "--verbose");
    }

    /// 类型、枚举、路径、来源与互斥约束。
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            config_version = 1 | config_version = 2
            config_version = 1 | config_version = true
            neoforge | unknown
            revision = "auto" | revision = 0
            required = [] | required = ["example_optional"]
            policy = "managed" | kind = "mod"
            include = ["mods", "config", "kubejs"] | include = []
            include = ["mods", "config", "kubejs"] | include = ["../escape"]
            strategy = "all" | strategy = "unknown"
            "modrinth", "curseforge" | "modrinth", "modrinth"
            https://packs.example.com/main/ | https://packs.example.com/main/?PRIVATE_SENTINEL
            https://packs.example.com/main/ | http://127.0.0.1:8080/main/
            targets.staging | targets.".."
            prefix = "main/" | prefix = "../../"
            type = "local" | type = "http"
            storage = "local" | storage = "missing"
            private_key_env | private_key_unknown
            trusted_public_keys | private_key_file
            """)
    void invalidConfiguration(String from, String to) throws IOException {
        Path file = template();
        String source = Files.readString(file);
        assertTrue(source.contains(from));
        Files.writeString(file, source.replace(from, to));
        invoke(3, "config", "show", "--debug", "--config", file.toString());
    }

    /// 同一文档尽量报告多个位置，语法失败不回显输入。
    @Test
    void diagnostics() throws IOException {
        Path file = template();
        Files.writeString(file, "config_version = 1\nunknown = 'PRIVATE_SENTINEL'\n[game]\nloader = 1");
        String result = invoke(3, "config", "validate", "--config", file.toString()).toString();
        assertTrue(result.contains("game.loader") && result.contains("pack.id") && result.contains("第 2 行"));
        Files.writeString(file, "invalid = PRIVATE_SENTINEL");
        invoke(3, "config", "validate", "--config", file.toString(), "--debug");
    }

    /// 共享连接相对于声明文件解析，同名时拒绝覆盖。
    @Test
    void sharedStorage() throws IOException {
        Path file = template();
        String source = Files.readString(file).replace("[publish]", "[publish]\nstorage_config = 'shared/store.toml'");
        Path shared = Files.createDirectory(dir.resolve("shared")).resolve("store.toml");
        Files.writeString(shared, source.substring(source.indexOf("[storage.local]")));
        Files.writeString(file, source);
        invoke(3, "config", "validate", "--config", file.toString());
        Files.writeString(file, source.substring(0, source.indexOf("[storage.local]")));
        assertEquals("shared/staging", invoke(0, "config", "show", "--config", file.toString())
                .getAsJsonObject("data").getAsJsonObject("storage").getAsJsonObject("local").get("root").getAsString());
    }

    /// 严格模式仅升级配置警告，无需读取真实平台密钥。
    @Test
    void strictAndDevelopment() throws IOException {
        Path file = template();
        Files.writeString(file, "development = true\n" + Files.readString(file)
                .replace("https://packs.example.com", "http://127.0.0.1:8080")
                .replace("api_key_env =", "# api_key_env ="));
        assertEquals(1, invoke(0, "config", "validate", "--config", file.toString()).getAsJsonArray("warnings").size());
        invoke(3, "config", "validate", "--strict", "--config", file.toString());
    }

    /// 校验帮助不能误报业务成功。
    @Test
    void validateHelp() {
        var buffer = new StringWriter();
        var cli = new Publisher(new PrintWriter(buffer), new PrintWriter(new StringWriter()));
        assertEquals(0, cli.run("config", "validate", "--help"));
        assertTrue(buffer.toString().contains("用法：publisher config validate"));
    }
}
