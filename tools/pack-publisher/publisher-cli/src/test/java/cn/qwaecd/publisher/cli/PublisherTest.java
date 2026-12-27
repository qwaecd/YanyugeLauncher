package cn.qwaecd.publisher.cli;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.file.StandardOpenOption;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// 每例使用独立项目，避免依赖机器配置、凭据或网络。
@NotNullByDefault
class PublisherTest {
    /// 临时项目根目录。
    @TempDir
    Path dir;

    /// 真实签名的多版本本地发布，覆盖只读预演、锁、内容复用、回滚、单独换版及元数据丢失。
    @Test
    void localPublication() throws Exception {
        Path file = template();
        client(dir);
        invoke(0, "keygen", "--output", dir.resolve("keys").toString());
        Files.writeString(file, Files.readString(file).replace("private_key_env = \"PACK_PRIVATE_KEY_PATH\"",
                "private_key_file = \"keys/private-key.pem\""));
        String project = file.toString();
        invoke(0, "build", "--config", project, "--no-external");
        Path candidate = dir.resolve("dist/staging");
        assertEquals("UNVERIFIED", invoke(0, "inspect", candidate.toString()).getAsJsonObject("data").get("signature").getAsString());
        invoke(0, "inspect", candidate.toString(), "--public-key", dir.resolve("keys/public-key.pem").toString(),
                "--public-url", "https://packs.example.com/main/");
        invoke(6, "inspect", candidate.toString(), "--public-key", dir.resolve("keys/public-key.pem").toString(),
                "--public-url", "https://packs.example.com/other/");
        Path site = dir.resolve("staging/main");
        var plan = invoke(0, "publish", "--dry-run", "--config", project).getAsJsonObject("data");
        assertEquals(2, plan.get("uploadObjects").getAsInt());
        assertFalse(Files.exists(site));
        assertFalse(Files.exists(dir.resolve(".publisher/transactions")));
        assertFalse(Files.exists(dir.resolve(".publisher/history")));
        try (var channel = FileChannel.open(dir.resolve(".publisher/work.lock"), StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            invoke(12, "publish", "--config", project);
        }
        assertEquals("STORED", invoke(0, "publish", "--config", project).getAsJsonObject("data").get("state").getAsString());
        assertEquals(0, invoke(0, "publish", "--config", project).getAsJsonObject("data").get("uploadObjects").getAsInt());
        Path config = dir.resolve("client/config/中文/test.toml");
        for (int i = 2; i <= 4; i++) {
            Files.writeString(config, "example = " + (i == 4 ? 1 : i));
            invoke(0, "build", "--no-external", "--config", project);
            var data = invoke(0, "publish", "--config", project).getAsJsonObject("data");
            assertEquals(i, data.get("revision").getAsInt());
            assertEquals(i == 4 ? 0 : 1, data.get("uploadObjects").getAsInt());
            assertEquals(-1, Files.mismatch(candidate.resolve("manifest.json"), site.resolve("manifest.json")));
        }
        Files.writeString(file, Files.readString(file).replace("21.1.233", "21.1.234"));
        // 本地候选必须精确匹配配置，历史兼容性不能放宽验证。
        invoke(7, "publish", "--dry-run", "--config", project);
        invoke(0, "build", "--no-external", "--config", project);
        var diff = invoke(0, "diff", "--config", project).getAsJsonObject("data");
        assertEquals("21.1.233", diff.get("previousLoaderVersion").getAsString());
        assertEquals("21.1.234", diff.get("loaderVersion").getAsString());
        assertEquals("game.loader.version", diff.getAsJsonArray("metadata").get(0).getAsString());
        var published = invoke(0, "publish", "--config", project).getAsJsonObject("data");
        assertEquals(5, published.get("revision").getAsInt());
        assertEquals(0, published.get("uploadObjects").getAsInt());
        Files.delete(site.resolve("manifest.json.sig"));
        invoke(6, "publish", "--config", project);
        Files.delete(site.resolve("manifest.json"));
        invoke(7, "publish", "--config", project);
    }

    /// 只有显式任务才会选择此测试。真实桶使用唯一前缀，所有输入均合成。
    @Test
    @org.junit.jupiter.api.Tag("cos")
    void cosIntegration() throws Exception {
        String bucket = java.util.Objects.requireNonNull(System.getenv("PUBLISHER_TEST_BUCKET"));
        String region = java.util.Objects.requireNonNull(System.getenv("PUBLISHER_TEST_REGION"));
        assertTrue(bucket.matches("[a-z0-9-]+-[0-9]+") && region.matches("[a-z0-9-]+"));
        String prefix = "publisher-integration/" + java.util.UUID.randomUUID() + "/";
        System.out.println("COS prefix " + prefix);
        Path file = template();
        client(dir);
        Files.write(dir.resolve("client/config/large.bin"), new byte[6 << 20]);
        String anchor = invoke(0, "keygen", "--output", dir.resolve("keys").toString())
                .getAsJsonObject("data").get("publicKey").getAsString();
        boolean requirePublic = Boolean.parseBoolean(System.getenv("PUBLISHER_TEST_PUBLIC"));
        String url = "https://" + bucket + ".cos." + region + ".myqcloud.com/" + prefix;
        String config = Files.readString(file).replace("private_key_env = \"PACK_PRIVATE_KEY_PATH\"",
                "private_key_file = \"keys/private-key.pem\"").replace("https://packs.example.com/main/", url)
                .replace("\"main/\"", "\"" + prefix + "\"").replace("storage = \"local\"", "storage = \"dev\"")
                + "\n[storage.dev]\ntype=\"cos\"\nbucket=\"" + bucket + "\"\nregion=\"" + region
                + "\"\n[storage.dev.credentials]\nsecret_id_env=\"COS_SECRET_ID\"\nsecret_key_env=\"COS_SECRET_KEY\"\n"
                + (System.getenv("COS_SESSION_TOKEN") == null ? "" : "session_token_env=\"COS_SESSION_TOKEN\"\n");
        if (requirePublic)
            Files.writeString(file, config.replace("verification = \"storage\"", "verification = \"public\""));
        else
            Files.writeString(file, config);
        String project = file.toString();
        invoke(0, "build", "--config", project, "--no-external");
        assertEquals(3, realPublish(file, "--dry-run").get("uploadObjects").getAsInt());
        var first = realPublish(file);
        assertEquals(3, first.get("uploadObjects").getAsInt());
        if (requirePublic) {
            assertEquals("PUBLISHED", first.get("state").getAsString());
            invoke(0, "verify", "--remote", "--config", project);
        }
        assertEquals(3, realPublish(file).get("skipObjects").getAsInt());
        Files.writeString(file, config);
        Files.writeString(dir.resolve("client/config/中文/test.toml"), "example = 2");
        invoke(0, "build", "--config", project, "--no-external");
        assertEquals(1, realPublish(file).get("uploadObjects").getAsInt());
        Files.writeString(file, config.replace("verification = \"storage\"", "verification = \"public\"")
                + "\n[upload]\nverification=\"full\"\n");
        var last = realPublish(file);
        assertEquals(3, last.get("skipObjects").getAsInt());
        var status = invoke(0, "status", "--config", project).getAsJsonObject("data");
        assertEquals("SYNCED", status.get("storageState").getAsString());
        System.out.println("Public " + status.get("publicState").getAsString());
        if (requirePublic) {
            assertEquals("PUBLISHED", last.get("state").getAsString());
            assertEquals("SYNCED", status.get("publicState").getAsString());
            assertEquals(2, status.get("publicRevision").getAsInt());
            assertFalse(status.get("pendingTransaction").getAsBoolean());
            var verified = invoke(0, "verify", "--remote", "--config", project).getAsJsonObject("data");
            assertEquals(3, verified.get("remoteSourcesChecked").getAsInt());
            // 仅输出合成项目的公开订阅地址和临时验签公钥，供独立玩家端测试使用。
            System.out.println("Public fixture " + url + " " + anchor);
        }
    }

    /// 使用实际发行 JAR，避免 SDK 资源遗漏被测试类路径掩盖。只输出白名单计数与状态。
    private JsonObject realPublish(Path file, String @Unmodifiable ... options) throws Exception {
        var args = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", System.getProperty("publisher.jar"), "publish", "--config", file.toString(), "--json"));
        args.addAll(List.of(options));
        var process = new ProcessBuilder(args).directory(dir.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertTrue(process.waitFor(180, TimeUnit.SECONDS));
            assertTrue(process.exitValue() == 0 || process.exitValue() == 10, "CLI exit " + process.exitValue());
            var data = JsonParser.parseString(new String(process.getInputStream().readAllBytes(), UTF_8))
                    .getAsJsonObject().getAsJsonObject("data");
            System.out.printf("%s revision=%d upload=%d skip=%d bytes=%d%n", data.get("state").getAsString(),
                    data.get("revision").getAsLong(), data.get("uploadObjects").getAsInt(),
                    data.get("skipObjects").getAsInt(), data.get("uploadBytes").getAsLong());
            return data;
        } finally {
            process.destroyForcibly();
        }
    }

    /// 用实际 init 建立模板。
    private Path template() {
        Path file = dir.resolve("中文.toml");
        invoke(0, "init", "--config", file.toString());
        return file;
    }

    /// 验证 stdout 只有一个 JSON 文档，错误与进程返回码一致。
    private JsonObject invoke(int exit, String @Unmodifiable ... args) {
        StringWriter stdout = new StringWriter();
        StringWriter stderr = new StringWriter();
        var cli = new Publisher(new PrintWriter(stdout, true), new PrintWriter(stderr, true));
        List<String> command = new ArrayList<>(List.of(args));
        command.add("--json");
        assertEquals(exit, cli.run(command.toArray(String[]::new)), stderr::toString);
        assertFalse((stdout.toString() + stderr).contains("PRIVATE_SENTINEL"));
        assertEquals(1, stdout.toString().lines().count());
        JsonObject result = JsonParser.parseString(stdout.toString()).getAsJsonObject();
        assertEquals(1, result.get("schemaVersion").getAsInt());
        assertEquals(exit, result.get("exitCode").getAsInt());
        assertEquals(exit == 0, result.get("success").getAsBoolean());
        assertTrue(result.get("durationMs").getAsLong() >= 0);
        if (exit != 0) {
            if (exit != 4)
                assertTrue(result.get("data").isJsonNull());
            var error = result.getAsJsonArray("errors").get(0).getAsJsonObject();
            assertFalse(error.get("retryable").getAsBoolean());
            assertTrue(stderr.toString().contains(error.get("code").getAsString()));
        }
        return result;
    }

    /// 超时仅接受正整数秒，临时覆盖不写回，代理中的凭据不能出现在输出里。
    @Test
    void networkArguments() throws IOException {
        Path file = template();
        String original = Files.readString(file);
        var defaults = invoke(0, "config", "show", "--config", file.toString())
                .getAsJsonObject("data").getAsJsonObject("verify");
        assertEquals(8, defaults.get("connect_timeout_seconds").getAsInt());
        assertEquals(30, defaults.get("request_timeout_seconds").getAsInt());
        assertEquals(60, defaults.get("read_timeout_seconds").getAsInt());
        String project = original + "\n[verify]\nread_timeout_seconds = 180\n";
        Files.writeString(file, project);
        var section = invoke(0, "config", "show", "--config", file.toString(), "--connect-timeout-seconds", "15",
                "--request-timeout-seconds", "45", "--read-timeout-seconds", "300")
                .getAsJsonObject("data").getAsJsonObject("verify");
        assertEquals(15, section.get("connect_timeout_seconds").getAsInt());
        assertEquals(45, section.get("request_timeout_seconds").getAsInt());
        assertTrue(section.getAsJsonPrimitive("read_timeout_seconds").isNumber());
        assertEquals(300, section.get("read_timeout_seconds").getAsInt());
        assertEquals(project, Files.readString(file));
        for (String bad : List.of("0", "-2", "2147483648", "1.5", "true", "\"60\"")) {
            invoke(2, "verify", "--remote", "--read-timeout-seconds", bad, "--config", file.toString());
            Files.writeString(file, original + "\n[verify]\nread_timeout_seconds = " + bad);
            invoke(3, "config", "validate", "--config", file.toString());
        }
        for (String bad : List.of("socks5://127.0.0.1:80", "http://host", "http://host:0", "http://host:65536",
                "http://user:PRIVATE_SENTINEL@host:80", "http://host:80/a", "http://host:80/?PRIVATE_SENTINEL",
                "http://host:80#PRIVATE_SENTINEL", "http://:80", "not a proxy")) {
            invoke(2, "verify", "--remote", "--proxy", bad, "--debug");
        }
        invoke(2, "verify", "--proxy", "http://127.0.0.1:8080");
        invoke(2, "--proxy", "http://127.0.0.1:8080", "verify", "--remote", "--proxy", "http://localhost:8888");
    }

    /// 在本地模拟显式 HTTP 代理，按不同故障返回已签名快照或坏响应。
    @Test
    void remoteDiagnostics() throws Exception {
        Path file = template();
        client(dir);
        invoke(0, "keygen", "--output", dir.resolve("keys").toString());
        String config = "development = true\n" + Files.readString(file)
                .replace("private_key_env = \"PACK_PRIVATE_KEY_PATH\"", "private_key_file = \"keys/private-key.pem\"")
                .replace("https://packs.example.com/main/", "http://127.0.0.1:1/main/")
                + "\n[verify]\nread_timeout_seconds = 1\n";
        Files.writeString(file, config);
        invoke(0, "build", "--no-external", "--config", file.toString());
        Path dist = dir.resolve("dist/staging");
        var mode = new AtomicReference<>("ok");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String proxy = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/main/", exchange -> {
            try (exchange) {
                var uri = exchange.getRequestURI();
                if (!uri.isAbsolute() || uri.getPort() != 1 || exchange.getRequestHeaders().containsKey("Authorization")) {
                    exchange.sendResponseHeaders(403, -1);
                    return;
                }
                String action = mode.get();
                String key = uri.getPath().substring(6);
                if (action.equals("redirect")) {
                    exchange.getResponseHeaders().set("Location", "https://example.com/?token=PRIVATE_SENTINEL");
                    exchange.sendResponseHeaders(302, -1);
                    return;
                }
                if (action.equals("headers") && key.equals("manifest.json.sig"))
                    pauseResponse();
                byte[] bytes = Files.readAllBytes(dist.resolve(key));
                boolean data = key.startsWith("files/");
                if (data && action.equals("corrupt"))
                    bytes[0]++;
                if (data && action.equals("short"))
                    bytes = new byte[1];
                exchange.sendResponseHeaders(200, bytes.length);
                var body = exchange.getResponseBody();
                if (data && action.equals("body")) {
                    body.write(bytes, 0, 1);
                    body.flush();
                    pauseResponse();
                    body.write(bytes, 1, bytes.length - 1);
                } else {
                    body.write(bytes);
                }
            }
        });
        server.start();
        try {
            for (var item : List.of("redirect", "headers", "short", "corrupt", "body")) {
                mode.set(item);
                boolean invalid = item.equals("short") || item.equals("corrupt");
                var result = invoke(invalid ? 6 : 8, "verify", "--remote", "--config", file.toString(),
                        "--proxy", proxy, "--request-timeout-seconds", item.equals("headers") ? "1" : "5");
                var error = result.getAsJsonArray("errors").get(0).getAsJsonObject();
                assertEquals(invalid ? "VERIFICATION_FAILED" : "REMOTE_UNAVAILABLE", error.get("code").getAsString());
                String path = switch (item) {
                    case "redirect" -> "manifest.json";
                    case "headers" -> "manifest.json.sig";
                    default -> "config/中文/test.toml";
                };
                assertEquals(path, error.get("path").getAsString());
                assertTrue(error.get("message").getAsString().contains(path));
                assertFalse(error.toString().contains(proxy));
                assertEquals(switch (item) {
                    case "redirect" -> "HTTP_ERROR";
                    case "headers" -> "REQUEST_TIMEOUT";
                    case "short" -> "SIZE_MISMATCH";
                    case "corrupt" -> "SHA256_MISMATCH";
                    default -> "READ_TIMEOUT";
                }, error.get("reason").getAsString());
                if (item.equals("redirect"))
                    assertTrue(error.get("message").getAsString().contains("302"));
            }
            var verified = invoke(0, "--proxy", proxy, "verify", "--remote", "--config", file.toString(),
                    "--read-timeout-seconds", "5").getAsJsonObject("data");
            assertTrue(verified.get("remoteVerified").getAsBoolean());
            assertEquals(2, verified.get("remoteSourcesChecked").getAsInt());
            assertEquals(config, Files.readString(file));
        } finally {
            server.stop(0);
        }
    }

    /// 将回环响应延迟到一秒时限之后，留出调度余量。
    private static void pauseResponse() {
        try {
            Thread.sleep(1500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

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
        var fields = schema.getAsJsonArray("fields");
        assertEquals(Field.ALL.size(), fields.size());
        for (int i = 0; i < fields.size(); i++) {
            Field expected = Field.ALL.get(i);
            var field = fields.get(i).getAsJsonObject();
            assertEquals(expected.path(), field.get("path").getAsString());
            assertEquals(expected.fallback() != null, field.has("default"));
            assertFalse(field.get("description").getAsString().isBlank());
        }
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
        var config = new Configuration();
        var parsed = config.load(file, java.util.Map.of(), false);
        assertTrue(config.errors.isEmpty());
        assertFalse(parsed.toString().contains("PRIVATE_SENTINEL"));
        var direct = config.cosCredentials("cloud");
        assertFalse(direct.fromEnvironment());
        assertEquals("PRIVATE_SENTINEL_ID", direct.secretId());
        assertEquals("PRIVATE_SENTINEL_KEY+/", direct.secretKey());
        assertEquals("PRIVATE_SENTINEL_TOKEN=", direct.sessionToken());
        assertTrue(config.cosCredentials("other").fromEnvironment());
        assertEquals("PRIVATE_SENTINEL_TOKEN_ENV", config.cosCredentials("other").sessionToken());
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

    /// 合成模板所需输入，包含中文目录、普通配置和可选 Mod。
    private void client(Path project) throws IOException {
        Files.createDirectories(project.resolve("client/mods"));
        Files.createDirectories(project.resolve("client/kubejs"));
        Files.createDirectories(project.resolve("client/config/中文"));
        Files.writeString(project.resolve("client/config/中文/test.toml"), "example = 1");
        try (var zip = new ZipOutputStream(Files.newOutputStream(project.resolve("client/mods/test.jar")))) {
            zip.putNextEntry(new ZipEntry("fabric.mod.json"));
            zip.write("{\"id\":\"example_optional\"}".getBytes(UTF_8));
        }
    }

    /// 传给扫描器的是原始路径。报告不包含凭据内容、绝对路径或降级 JAR 的身份字段。
    @Test
    void scanReport() throws Exception {
        Path file = template();
        client(dir);
        Files.writeString(dir.resolve("client/mods/broken.jar"), "PRIVATE_SENTINEL");
        JsonObject data = invoke(0, "scan", "--config", file.toString(), "--input", dir.resolve("client").toString(),
                "--offline", "--verbose").getAsJsonObject("data");
        assertFalse(data.has("files"));
        Path report = dir.resolve(data.get("report").getAsString());
        String text = Files.readString(report);
        assertFalse(text.contains("PRIVATE_SENTINEL"));
        assertFalse(text.contains(dir.getFileName().toString()));
        JsonObject full = JsonParser.parseString(text).getAsJsonObject();
        assertEquals(3, full.get("fileCount").getAsInt());
        var unknown = full.getAsJsonArray("files").get(1).getAsJsonObject();
        assertFalse(unknown.has("modIds") || unknown.has("required"));
        JsonObject strict = invoke(4, "scan", "--config", file.toString(), "--no-external", "--details", "--strict");
        assertTrue(strict.getAsJsonObject("data").toString().contains("FORCE_LOCAL"));
        assertTrue(Files.exists(dir.resolve(strict.getAsJsonObject("data").get("report").getAsString())));
    }

    /// 锁冲突返回 12，私有工作目录不能写入输入目录。
    @Test
    void lockAndIsolation() throws Exception {
        Path file = template();
        client(dir);
        invoke(4, "scan", "--config", file.toString(), "--input", ".");
        assertFalse(Files.exists(dir.resolve(".publisher")));
        Path lock = Files.createDirectory(dir.resolve(".publisher")).resolve("work.lock");
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var held = channel.lock()) {
            invoke(12, "scan", "--config", file.toString());
        }
        assertFalse(Files.exists(dir.resolve(".publisher/reports")));
    }

    /// 旧报告与日志按类型轮转，保留未知文件。
    @Test
    void rotation() throws Exception {
        Path file = template();
        client(dir);
        Path reports = Files.createDirectories(dir.resolve(".publisher/reports"));
        Path logs = Files.createDirectories(dir.resolve(".publisher/logs"));
        Path foreign = Files.writeString(logs.resolve("scan-2001-01-01.log"), "unrelated");
        Path old = Files.writeString(logs.resolve("scan-2001-01-02.log"), "# pack-publisher scan v1\n");
        for (int i = 0; i < 30; i++) {
            String name = "scan-" + (1000000000000L + i) + "-" + java.util.UUID.randomUUID() + ".json";
            Files.writeString(reports.resolve(name), "{\"report\":\".publisher/reports/" + name + "\",\"files\":[]}");
        }
        invoke(0, "scan", "--offline", "--config", file.toString());
        assertEquals("unrelated", Files.readString(foreign));
        assertFalse(Files.exists(old));
        try (var files = Files.list(reports)) {
            assertEquals(30, files.count());
        }
    }

    /// 显式生成密钥后构建。快速模式复用属性时仍须重新校验自托管对象。
    @Test
    void signedBuild() throws Exception {
        Path file = template();
        client(dir);
        Path keys = dir.resolve("keys");
        var identity = invoke(0, "keygen", "--output", keys.toString()).getAsJsonObject("data");
        assertEquals(64, identity.get("fingerprint").getAsString().length());
        assertFalse(identity.toString().contains("PRIVATE"));
        invoke(6, "keygen", "--output", keys.toString());
        Files.writeString(file, Files.readString(file).replace("private_key_env = \"PACK_PRIVATE_KEY_PATH\"",
                "private_key_file = \"keys/private-key.pem\""));
        var first = invoke(0, "build", "--config", file.toString(), "--no-external").getAsJsonObject("data");
        assertEquals(2, first.get("objects").getAsInt());
        Path output = dir.resolve("dist/staging");
        assertEquals(64, Files.size(output.resolve("manifest.json.sig")));
        Path entry = dir.resolve("client/config/中文/test.toml");
        var time = Files.getLastModifiedTime(entry);
        Files.writeString(entry, "example = 2");
        Files.setLastModifiedTime(entry, time);
        var second = invoke(0, "build", "--config", file.toString(), "--no-external", "--fast", "--details");
        assertTrue(second.toString().contains("重新计算"));
        var manifest = JsonParser.parseString(Files.readString(output.resolve("manifest.json"))).getAsJsonObject();
        var link = manifest.getAsJsonArray("files").get(0).getAsJsonObject().getAsJsonArray("sources").get(0);
        assertEquals("example = 2", Files.readString(output.resolve(link.getAsJsonObject().get("url").getAsString())));
        invoke(2, "build", "--offline", "--refresh");
        invoke(2, "scan", "--no-external", "--refresh");
    }

    /// 无变化复用原件。只读命令不依赖私钥、扫描输入、候选记录或工作目录。
    @Test
    void readOnlyCommands() throws Exception {
        Path file = template();
        client(dir);
        Path keys = dir.resolve("keys");
        invoke(0, "keygen", "--output", keys.toString());
        String template = Files.readString(file);
        Files.writeString(file, template.replace("private_key_env = \"PACK_PRIVATE_KEY_PATH\"",
                "private_key_file = \"keys/private-key.pem\""));
        invoke(0, "build", "--config", file.toString(), "--no-external");
        var same = invoke(0, "build", "--config", file.toString(), "--no-external");
        assertEquals("NO_CHANGES", same.get("status").getAsString());
        var forced = invoke(0, "build", "--config", file.toString(), "--no-external", "--allow-unchanged");
        assertEquals("SUCCESS", forced.get("status").getAsString());
        Files.move(dir.resolve(".publisher"), dir.resolve("saved"));
        Files.move(dir.resolve("client"), dir.resolve("unused"));
        Files.delete(keys.resolve("private-key.pem"));
        Files.writeString(file, template.replace("private_key_env =", "# private_key_env ="));
        var verified = invoke(0, "verify", "--config", file.toString(), "--target", "staging").getAsJsonObject("data");
        assertFalse(verified.get("remoteVerified").getAsBoolean());
        assertEquals(2, verified.get("localObjects").getAsInt());
        var diff = invoke(0, "diff", "--config", file.toString()).getAsJsonObject("data");
        assertEquals("NONE", diff.get("baseline").getAsString());
        assertEquals(2, diff.getAsJsonArray("added").size());
        Files.writeString(file, Files.readString(file).replace("neoforge", "forge"));
        invoke(7, "verify", "--config", file.toString());
        Files.writeString(dir.resolve("dist/staging/manifest.json"), "{}");
        invoke(6, "diff", "--config", file.toString());
        assertFalse(Files.exists(dir.resolve(".publisher")));
    }

    /// 验证发行 JAR 的口令长度边界，使用导入的私钥签名并由原公钥验签。
    @Test
    void keyTransfer() throws Exception {
        Path source = dir.resolve("sender");
        String fingerprint = invoke(0, "keygen", "--output", source.toString()).getAsJsonObject("data").get("fingerprint").getAsString();
        // 前缀避免短随机口令偶然命中输出中的十六进制公钥指纹。
        String password = "#" + java.util.UUID.randomUUID().toString().substring(0, 3);
        String tooShort = password.substring(0, 3);
        var rejected = transfer(2, tooShort, "export", "--input", "sender", "--output", "bundle.zip", "--password-env", "TEST_ARCHIVE_PASSWORD");
        assertEquals("KEY_PASSWORD_INVALID", rejected.getAsJsonArray("errors").get(0).getAsJsonObject().get("code").getAsString());
        assertFalse(Files.exists(dir.resolve("bundle.zip")));
        var sent = transfer(0, password, "export", "--input", "sender", "--output", "bundle.zip", "--password-env", "TEST_ARCHIVE_PASSWORD");
        assertEquals(fingerprint, sent.getAsJsonObject("data").get("fingerprint").getAsString());
        transfer(2, tooShort, "import", "--input", "bundle.zip", "--output", "keys");
        var wrong = transfer(6, password, "import", "--input", "bundle.zip", "--output", "keys", "--fingerprint", "0".repeat(64));
        assertEquals("KEY_FINGERPRINT_MISMATCH", wrong.getAsJsonArray("errors").get(0).getAsJsonObject().get("code").getAsString());
        transfer(6, java.util.UUID.randomUUID().toString(), "import", "--input", "bundle.zip", "--output", "keys");
        assertFalse(Files.exists(dir.resolve("keys")));
        var received = transfer(0, password, "import", "--input", "bundle.zip", "--output", "keys", "--fingerprint", fingerprint);
        assertEquals(sent.get("data"), received.get("data"));
        for (String name : List.of("public-key.pem", "private-key.pem"))
            assertEquals(-1, Files.mismatch(source.resolve(name), dir.resolve("keys").resolve(name)));
        assertFalse(Files.exists(dir.resolve(".publisher")));
        Path config = template();
        client(dir);
        Files.writeString(config, Files.readString(config).replace("private_key_env = \"PACK_PRIVATE_KEY_PATH\"",
                "private_key_file = \"keys/private-key.pem\""));
        invoke(0, "build", "--config", config.toString(), "--no-external");
        invoke(0, "inspect", dir.resolve("dist/staging").toString(), "--public-key", source.resolve("public-key.pem").toString(),
                "--public-url", "https://packs.example.com/main/");
    }

    /// 独立进程只从临时环境读取随机口令，成功和失败的调试输出都不得包含秘密。
    private JsonObject transfer(int exit, String password, String @Unmodifiable ... args) throws Exception {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", System.getProperty("publisher.jar"), "key", "--debug", "--json"));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(dir.toFile());
        builder.environment().put(args[0].equals("export") ? "TEST_ARCHIVE_PASSWORD" : "PACK_KEY_ARCHIVE_PASSWORD", password);
        Process child = builder.start();
        try {
            assertTrue(child.waitFor(15, TimeUnit.SECONDS));
            String out = new String(child.getInputStream().readAllBytes(), UTF_8);
            String err = new String(child.getErrorStream().readAllBytes(), UTF_8);
            assertFalse((out + err).contains(password));
            assertFalse((out + err).contains("PRIVATE KEY"));
            assertFalse((out + err).contains(Files.readAllLines(dir.resolve("sender/private-key.pem")).get(1)));
            assertEquals(exit, child.exitValue(), err);
            var result = JsonParser.parseString(out).getAsJsonObject();
            assertEquals("key " + args[0], result.get("command").getAsString());
            assertEquals(exit != 0, result.get("data").isJsonNull());
            return result;
        } finally {
            child.destroyForcibly();
        }
    }

    /// 非交互时不等待终端输入，也不接收裸口令。
    @Test
    void keyArguments() {
        invoke(2, "key");
        invoke(2, "key", "export", "--input", "keys", "--output", "x.zip", "--password", "PRIVATE_SENTINEL");
        invoke(2, "key", "export", "--input", "keys", "--output", "x.zip", "--prompt");
        invoke(2, "key", "import", "--input", "x.zip", "--output", "keys", "--fingerprint", "invalid");
        invoke(2, "key", "import", "--input", "x.zip", "--output", "keys", "--password-env", "MISSING_" + System.nanoTime());
        assertTrue(invoke(0, "docs", "commands/key").toString().contains("--fingerprint"));
    }

    /// 按终端字符集回读实际字节，覆盖无参数帮助、内置文档和独立的错误流。
    @ParameterizedTest
    @ValueSource(strings = {"GBK", "UTF-8"})
    void consoleText(String encoding) {
        Charset charset = Charset.forName(encoding);
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        assertEquals(0, Publisher.execute(out, err, charset));
        assertTrue(out.toString(charset).contains("整合包发布工具"));
        out.reset();
        assertEquals(0, Publisher.execute(out, err, charset, "docs", "agent-guide"));
        assertTrue(out.toString(charset).contains("操作指南"));
        assertEquals(0, err.size());
        out.reset();
        assertEquals(2, Publisher.execute(out, err, charset, "docs", "unknown"));
        assertEquals(0, out.size());
        assertTrue(err.toString(charset).contains("参数缺失"));
    }

    /// 即使在 GBK 终端，解析失败的 JSON 和诊断也能按 UTF-8 读取。
    @Test
    void jsonEncoding() {
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        assertEquals(2, Publisher.execute(out, err, Charset.forName("GBK"), "docs", "--unknown", "--json"));
        var result = JsonParser.parseString(out.toString(UTF_8)).getAsJsonObject();
        assertTrue(result.getAsJsonArray("errors").get(0).getAsJsonObject().get("message").getAsString().contains("参数缺失"));
        assertTrue(err.toString(UTF_8).contains("参数缺失"));
    }

    /// 仅复制发行 JAR，实际启动 Java 17，保留打开的 stdin 检查非交互行为。
    @Test
    void standalone() throws Exception {
        Path cwd = Files.createDirectory(dir.resolve("独立工程"));
        Files.copy(Path.of(System.getProperty("publisher.jar")), cwd.resolve("publisher.jar"));
        String help = launch(cwd);
        assertTrue(help.contains("整合包发布工具"));
        assertTrue(help.contains("docs agent-guide"));
        assertTrue(launch(cwd, "--version").contains(System.getProperty("publisher.version")));
        assertTrue(launch(cwd, "docs", "agent-guide").contains("操作指南"));
        assertTrue(launch(cwd, "--help").contains("publish"));
        assertTrue(launch(cwd, "docs", "--all").contains("STORED"));
        try (var jar = new java.util.jar.JarFile(cwd.resolve("publisher.jar").toFile())) {
            for (var path : List.of("com/qcloud/cos/COSClient.class", "META-INF/LICENSE", "META-INF/NOTICE",
                    "META-INF/maven/com.qcloud/cos_api/pom.properties", "META-INF/services/org.slf4j.spi.SLF4JServiceProvider"))
                assertNotNull(jar.getEntry(path), path);
        }
        launch(cwd, "init");
        JsonObject result = JsonParser.parseString(launch(cwd, "config", "validate", "--json")).getAsJsonObject();
        assertTrue(result.get("success").getAsBoolean());
        assertFalse(Files.exists(cwd.resolve(".publisher")));
        client(cwd);
        JsonObject scanned = JsonParser.parseString(launch(cwd, "scan", "--offline", "--json")).getAsJsonObject();
        assertEquals(1, scanned.getAsJsonObject("data").get("modCount").getAsInt());
        assertTrue(Files.exists(cwd.resolve(scanned.getAsJsonObject("data").get("report").getAsString())));
    }

    /// 子进程输出分流到临时文件以免阻塞。
    private String launch(Path cwd, String @Unmodifiable ... args) throws Exception {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", "publisher.jar"));
        command.addAll(List.of(args));
        Path out = dir.resolve("out");
        Path err = dir.resolve("err");
        Process child = new ProcessBuilder(command).directory(cwd.toFile())
                .redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        try {
            assertTrue(child.waitFor(15, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue(), Files.readString(err));
            if (args.length > 0 && args[0].equals("scan"))
                assertTrue(Files.readString(err).contains("回退自托管"));
            else
                assertEquals("", Files.readString(err));
            return Files.readString(out, UTF_8);
        } finally {
            child.destroyForcibly();
        }
    }
}
