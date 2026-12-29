package cn.qwaecd.publisher.cli;

import cn.qwaecd.publisher.cli.project.ProjectAssertions;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// 离线验证 COS 连接配置、凭据隔离及错误脱敏。
@NotNullByDefault
class CosConfigurationTest extends PublisherFixture {
    /// 测试用的 COS 连接头。只在本地解析，不使用真实桶或凭据。
    private static final String COS_HEADER = """

            [storage.cloud]
            type = "cos"
            region = "ap-shanghai"
            bucket = "example-1234567890"
            [storage.cloud.credentials]
            """;

    /// COS 环境变量方式只检查引用类型与必需字段，不访问真实凭据或 SDK。
    @Test
    void cos() throws IOException {
        Path file = template();
        String source = Files.readString(file) + """
                [storage.cloud]
                type = "cos"
                region = "example"
                bucket = "example"
                [storage.cloud.credentials]
                secret_id_env = "PRIVATE_SENTINEL"
                secret_key_env = "PRIVATE_SENTINEL"
                [targets.production]
                storage = "cloud"
                public_url = "https://example.org/main/"
                """;
        Files.writeString(file, source);
        var data = invoke(0, "config", "show", "--config", file.toString(), "--target", "production")
                .getAsJsonObject("data");
        assertEquals("production", data.getAsJsonObject("publish").get("target").getAsString());
        assertEquals("***", data.getAsJsonObject("storage").getAsJsonObject("cloud")
                .getAsJsonObject("credentials").get("secret_id_env").getAsString());
        Files.writeString(file, source.replace("secret_key_env =", "# secret_key_env ="));
        invoke(3, "config", "validate", "--config", file.toString());
    }

    /// 明文与环境变量可用于不同连接。配置树和两种展示格式只保留字段名。
    @Test
    void directCosCredentials() throws IOException {
        Path file = template();
        String source = Files.readString(file) + COS_HEADER + """
                secret_id = "PRIVATE_SENTINEL_ID"
                secret_key = "PRIVATE_SENTINEL_KEY+/"
                session_token = "PRIVATE_SENTINEL_TOKEN="
                """ + COS_HEADER.replace("storage.cloud", "storage.other") + """
                secret_id_env = "PRIVATE_SENTINEL_ID_ENV"
                secret_key_env = "PRIVATE_SENTINEL_KEY_ENV"
                session_token_env = "PRIVATE_SENTINEL_TOKEN_ENV"
                """;
        Files.writeString(file, source);
        ProjectAssertions.credentials(file);
        invoke(0, "config", "validate", "--debug", "--config", file.toString());
        var storage = invoke(0, "config", "show", "--debug", "--config", file.toString())
                .getAsJsonObject("data").getAsJsonObject("storage");
        for (String name : List.of("cloud", "other")) {
            var fields = storage.getAsJsonObject(name).getAsJsonObject("credentials");
            assertEquals(3, fields.size());
            fields.asMap().values().forEach(value -> assertEquals("***", value.getAsString()));
        }
        var output = new StringWriter();
        var cli = new Publisher(new PrintWriter(output, true), new PrintWriter(output, true));
        assertEquals(0, cli.run("config", "show", "--config", file.toString(), "--debug", "--verbose"));
        assertTrue(output.toString().contains("secret_key"));
        assertFalse(output.toString().contains("PRIVATE_SENTINEL"));
    }

    /// 同一组禁止混搭，令牌也不能跨来源。错误只包含字段名和位置。
    @ParameterizedTest
    @ValueSource(strings = {
            "", "secret_key = 'PRIVATE_SENTINEL'", "secret_id = 'PRIVATE_SENTINEL'",
            "secret_id = 'PRIVATE_SENTINEL'\nsecret_key = '   '",
            "secret_id = 'PRIVATE_SENTINEL'\nsecret_key = 42",
            "secret_id = 'PRIVATE_SENTINEL'\nsecret_key = 'PRIVATE_SENTINEL'\nsession_token = ''",
            "secret_id = 'PRIVATE_SENTINEL'\nsecret_key_env = 'PRIVATE_SENTINEL'",
            "secret_id_env = 'PRIVATE_SENTINEL'\nsecret_key = 'PRIVATE_SENTINEL'",
            "secret_id = 'PRIVATE_SENTINEL'\nsecret_key = 'PRIVATE_SENTINEL'\nsession_token_env = 'PRIVATE_SENTINEL'",
            "secret_id_env = 'PRIVATE_SENTINEL'\nsecret_key_env = 'PRIVATE_SENTINEL'\nsession_token = 'PRIVATE_SENTINEL'",
            "secret_id = 'PRIVATE_SENTINEL'\nsecret_key = 'PRIVATE_SENTINEL'\nsecret_id_env = 'PRIVATE_SENTINEL'\nsecret_key_env = 'PRIVATE_SENTINEL'",
            "secret_id = 'PRIVATE_SENTINEL'\nsecret_key = \"PRIVATE_SENTINEL\\n\"",
            "PRIVATE_SENTINEL = 'PRIVATE_SENTINEL'"
    })
    void invalidCosCredentials(String values) throws IOException {
        Path file = template();
        Files.writeString(file, Files.readString(file) + COS_HEADER + values);
        var errors = invoke(3, "config", "show", "--config", file.toString(), "--debug").getAsJsonArray("errors");
        assertTrue(errors.toString().contains("storage.cloud.credentials"));
    }

    /// 共享配置即使位于游戏输入内，也不能出现在签名产物、日志、报告或更新说明中。
    @Test
    void sharedCosCredentials() throws IOException {
        Path file = template();
        client(dir);
        invoke(0, "keygen", "--output", dir.resolve("keys").toString());
        String shared = "client/config/connection.toml";
        String source = Files.readString(file).replace("[publish]", "[publish]\nstorage_config = '" + shared + "'")
                .replace("storage = \"local\"", "storage = \"cloud\"")
                .replace("private_key_env = \"PACK_PRIVATE_KEY_PATH\"", "private_key_file = \"keys/private-key.pem\"");
        Files.writeString(file, source);
        Files.writeString(dir.resolve(shared), COS_HEADER + "secret_id = 'PRIVATE_SENTINEL_ID'\nsecret_key = 'PRIVATE_SENTINEL_KEY'");
        var data = invoke(0, "config", "show", "--config", file.toString(), "--debug").getAsJsonObject("data");
        var credentials = data.getAsJsonObject("storage").getAsJsonObject("cloud").getAsJsonObject("credentials");
        assertFalse(credentials.has("session_token"));
        assertEquals("***", credentials.get("secret_key").getAsString());
        invoke(0, "scan", "--config", file.toString(), "--no-external", "--debug", "--verbose", "--details");
        invoke(0, "build", "--config", file.toString(), "--no-external", "--debug", "--verbose", "--details");
        for (String protectedPath : List.of(shared, file.toString()))
            invoke(5, "build", "--config", file.toString(), "--no-external", "--changelog-file", protectedPath, "--debug");
        String manifest = Files.readString(dir.resolve("dist/staging/manifest.json"));
        assertFalse(manifest.contains("connection.toml"));
        assertFalse(manifest.contains("PRIVATE_SENTINEL"));
        for (String name : List.of("logs", "reports")) {
            try (var entries = Files.list(dir.resolve(".publisher").resolve(name))) {
                @Unmodifiable List<Path> files = entries.toList();
                assertFalse(files.isEmpty());
                for (Path entry : files)
                    assertFalse(Files.readString(entry).contains("PRIVATE_SENTINEL"));
            }
        }
        Files.writeString(dir.resolve(shared), COS_HEADER + "secret_id = 'PRIVATE_SENTINEL'\nsecret_key_env = 'PRIVATE_SENTINEL'");
        invoke(3, "publish", "--dry-run", "--config", file.toString(), "--debug");
    }

    /// 在发行 JAR 中打开真实 SDK，通过只拒绝连接的回环代理检查失败输出，禁止外部域名解析。
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cosDryRunRedaction(boolean env) throws Exception {
        Path file = template();
        client(dir);
        invoke(0, "keygen", "--output", dir.resolve("keys").toString());
        String credentials = env ? """
                secret_id_env = "PRIVATE_SENTINEL_ID_ENV"
                secret_key_env = "PRIVATE_SENTINEL_KEY_ENV"
                session_token_env = "PRIVATE_SENTINEL_TOKEN_ENV"
                """ : """
                secret_id = "PRIVATE_SENTINEL_ID"
                secret_key = "PRIVATE_SENTINEL_KEY"
                session_token = "PRIVATE_SENTINEL_TOKEN"
                """;
        Files.writeString(file, Files.readString(file).replace("storage = \"local\"", "storage = \"cloud\"")
                .replace("private_key_env = \"PACK_PRIVATE_KEY_PATH\"", "private_key_file = \"keys/private-key.pem\"")
                + COS_HEADER + credentials + """
                [upload]
                max_retries = 0
                connect_timeout_seconds = 2
                request_timeout_seconds = 3
                """);
        invoke(0, "build", "--config", file.toString(), "--no-external");
        Path hosts = Files.writeString(dir.resolve("hosts"), "127.0.0.1 localhost\n");
        try (var proxy = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            proxy.setSoTimeout(10000);
            var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Djdk.net.hosts.file=" + hosts, "-jar", System.getProperty("publisher.jar"), "publish", "--dry-run",
                    "--config", file.toString(), "--proxy", "http://127.0.0.1:" + proxy.getLocalPort(), "--debug", "--json")
                    .directory(dir.toFile());
            if (env) {
                builder.environment().put("PRIVATE_SENTINEL_ID_ENV", "PRIVATE_SENTINEL_ID");
                builder.environment().put("PRIVATE_SENTINEL_KEY_ENV", "PRIVATE_SENTINEL_KEY");
                builder.environment().put("PRIVATE_SENTINEL_TOKEN_ENV", "PRIVATE_SENTINEL_TOKEN");
            }
            var child = builder.start();
            try {
                try (var socket = proxy.accept()) {
                    socket.setSoTimeout(3000);
                    var reader = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(), UTF_8));
                    assertTrue(java.util.Objects.requireNonNull(reader.readLine()).startsWith("CONNECT "));
                    socket.getOutputStream().write("HTTP/1.1 502 PRIVATE_SENTINEL\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(UTF_8));
                }
                assertTrue(child.waitFor(15, TimeUnit.SECONDS));
                String out = new String(child.getInputStream().readAllBytes(), UTF_8);
                String err = new String(child.getErrorStream().readAllBytes(), UTF_8);
                assertFalse((out + err).contains("PRIVATE_SENTINEL"));
                assertEquals(8, child.exitValue());
                assertEquals("STORAGE_IO", JsonParser.parseString(out).getAsJsonObject()
                        .getAsJsonArray("errors").get(0).getAsJsonObject().get("code").getAsString());
            } finally {
                child.destroyForcibly();
            }
        }
    }
}
