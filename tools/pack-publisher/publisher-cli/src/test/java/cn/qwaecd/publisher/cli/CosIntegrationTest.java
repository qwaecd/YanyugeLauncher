package cn.qwaecd.publisher.cli;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// 仅由显式集成任务选择的授权开发桶验收。
@NotNullByDefault
class CosIntegrationTest extends PublisherFixture {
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
}
