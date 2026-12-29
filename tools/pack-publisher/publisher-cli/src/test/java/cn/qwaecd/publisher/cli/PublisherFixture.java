package cn.qwaecd.publisher.cli;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// 每例独立的临时项目、命令输出断言与模拟团队输入。
@NotNullByDefault
abstract class PublisherFixture {
    /// 临时项目根目录。
    @TempDir
    Path dir;

    /// 将第一版交给同事，双方在不同工作目录使用同一测试站点。两人均未修改过另一方的项目。
    Path shareProject() throws Exception {
        Path file = template();
        client(dir);
        invoke(0, "keygen", "--output", dir.resolve("sender").toString());
        Files.writeString(file, Files.readString(file).replace("private_key_env = \"PACK_PRIVATE_KEY_PATH\"",
                "private_key_file = 'sender/private-key.pem'").replace("./keys/", "./sender/"));
        invoke(0, "build", "--no-external", "--config", file.toString());
        invoke(0, "publish", "--config", file.toString());
        String password = java.util.UUID.randomUUID().toString();
        transfer(dir, 0, password, "export", "--config", file.toString(), "--output", "team.zip");
        transfer(dir, 0, password, "import", "--input", "team.zip", "--output", "colleague");
        Path storage = dir.resolve("colleague/secrets/storage.toml");
        Files.writeString(storage, Files.readString(storage).replace("../staging", "../../staging"));
        return file;
    }

    /// 同事发布一个只在站点和其工作目录中存在的更新。
    Path teamUpdate() throws Exception {
        Path file = shareProject();
        Path other = dir.resolve("colleague/publisher.toml");
        Files.writeString(other.resolveSibling("client/config/中文/test.toml"), "example = 2");
        Files.writeString(other.resolveSibling("client/config/team.toml"), "team = true");
        invoke(0, "build", "--no-external", "--version", "1.0.1", "--config", other.toString());
        invoke(0, "publish", "--config", other.toString());
        return file;
    }

    /// 使用启动器保存的原始签名材料和实例标记，在项目之外构造独立的游戏目录。
    static Path editor(Path root, Path site, Path publicKey, String url) throws Exception {
        Path state = Files.createDirectories(root.resolve(".hmcl/state/yanyuge-pack"));
        if (Files.notExists(state.resolve("instance.lock")))
            Files.createFile(state.resolve("instance.lock"));
        var data = new JsonObject();
        var envelope = new JsonObject();
        var marker = new JsonObject();
        var sha = java.security.MessageDigest.getInstance("SHA-256");
        var hex = java.util.HexFormat.of();
        byte @Unmodifiable [] raw = Files.readAllBytes(site.resolve("manifest.json"));
        var signed = JsonParser.parseString(new String(raw, UTF_8)).getAsJsonObject();
        data.addProperty("directory", url);
        data.add("id", signed.get("id"));
        data.addProperty("json", new String(raw, UTF_8));
        data.addProperty("signature", java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(site.resolve("manifest.json.sig"))));
        envelope.addProperty("type", "YanyugeServer");
        envelope.add("manifest", data);
        envelope.add("name", signed.get("name"));
        envelope.add("version", signed.get("version"));
        Files.writeString(root.resolve("modpack.cfg"), envelope.toString());
        marker.addProperty("format", 1);
        marker.addProperty("directory", url);
        marker.add("id", signed.get("id"));
        marker.addProperty("publicKeySha256", hex.formatHex(sha.digest(cn.qwaecd.publisher.core.snapshot.PackKeys.trusted(publicKey).getEncoded())));
        marker.addProperty("manifestSha256", hex.formatHex(sha.digest(raw)));
        Files.writeString(state.resolve("authoring.json"), marker.toString());
        return state;
    }

    /// 用实际 init 建立模板。
    Path template() {
        Path file = dir.resolve("中文.toml");
        invoke(0, "init", "--config", file.toString());
        return file;
    }

    /// 验证 stdout 只有一个 JSON 文档，错误与进程返回码一致。
    JsonObject invoke(int exit, String @Unmodifiable ... args) {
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

    /// 合成模板所需输入，包含中文目录、普通配置和可选 Mod。
    void client(Path project) throws IOException {
        Files.createDirectories(project.resolve("client/mods"));
        Files.createDirectories(project.resolve("client/kubejs"));
        Files.createDirectories(project.resolve("client/config/中文"));
        Files.writeString(project.resolve("client/config/中文/test.toml"), "example = 1");
        try (var zip = new ZipOutputStream(Files.newOutputStream(project.resolve("client/mods/test.jar")))) {
            zip.putNextEntry(new ZipEntry("fabric.mod.json"));
            zip.write("{\"id\":\"example_optional\"}".getBytes(UTF_8));
        }
    }

    /// 独立进程只从临时环境读取随机口令，成功和失败的调试输出都不得包含秘密。
    JsonObject transfer(Path cwd, int exit, String password, String @Unmodifiable ... args) throws Exception {
        Path bundled = cwd.resolve("pack-publisher.jar");
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", Files.exists(bundled) ? bundled.toString() : System.getProperty("publisher.jar"), "handoff", "--debug", "--json"));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(cwd.toFile());
        builder.environment().put(command.contains("--password-env") ? "TEST_ARCHIVE_PASSWORD" : "PACK_HANDOFF_PASSWORD", password);
        if (args[0].equals("export")) {
            builder.environment().put("TEST_HANDOFF_KEY", "sender/private-key.pem");
            for (String key : List.of("ID", "KEY", "TOKEN"))
                builder.environment().put("TEST_COS_" + key, "PRIVATE_SENTINEL_" + key);
        }
        Process child = builder.start();
        try {
            assertTrue(child.waitFor(30, TimeUnit.SECONDS));
            String out = new String(child.getInputStream().readAllBytes(), UTF_8);
            String err = new String(child.getErrorStream().readAllBytes(), UTF_8);
            assertFalse((out + err).contains(password));
            assertFalse((out + err).contains("PRIVATE KEY"));
            assertFalse((out + err).contains("PRIVATE_SENTINEL"));
            assertFalse((out + err).contains(Files.readAllLines(dir.resolve("sender/private-key.pem")).get(1)));
            assertEquals(exit, child.exitValue(), err);
            var result = JsonParser.parseString(out).getAsJsonObject();
            assertEquals("handoff " + args[0], result.get("command").getAsString());
            assertEquals(exit != 0, result.get("data").isJsonNull());
            return result;
        } finally {
            child.destroyForcibly();
        }
    }

    /// 子进程输出分流到临时文件以免阻塞。
    String launch(Path cwd, String @Unmodifiable ... args) throws Exception {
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
