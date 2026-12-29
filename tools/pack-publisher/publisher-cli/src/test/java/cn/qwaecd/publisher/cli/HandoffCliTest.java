package cn.qwaecd.publisher.cli;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/// 通过独立 JAR 交接临时项目并验证导入保护。
@NotNullByDefault
class HandoffCliTest extends PublisherFixture {
    /// 发行 JAR 在两个独立目录中交接，保留可编辑输入、更新说明和发布序号，生产数据不参与测试。
    @Test
    void projectHandoff() throws Exception {
        Path file = template();
        client(dir);
        Path keys = dir.resolve("sender");
        String fingerprint = invoke(0, "keygen", "--output", keys.toString()).getAsJsonObject("data").get("fingerprint").getAsString();
        Files.writeString(file, Files.readString(file).replace("private_key_env = \"PACK_PRIVATE_KEY_PATH\"",
                "private_key_file = 'sender/private-key.pem'").replace("./keys/", "./sender/")
                .replace("[game]", "changelog_file = '更新说明.txt'\n[game]"));
        Files.writeString(dir.resolve("更新说明.txt"), "测试第一版");
        Files.writeString(dir.resolve("client/config/skip.bak"), "ignored");
        Files.writeString(Files.createDirectories(dir.resolve("client/config/saves")).resolve("player"), "ignored");
        invoke(0, "build", "--config", file.toString(), "--no-external");
        invoke(0, "publish", "--config", file.toString());
        String password = java.util.UUID.randomUUID().toString();
        String config = file.getFileName().toString();
        Path bundle = dir.resolve("team.zip");
        transfer(dir, 2, password.substring(0, 15), "export", "--config", config, "--output", "team.zip");
        transfer(dir, 6, password, "export", "--config", config, "--output", "client/config/team.zip");
        assertFalse(Files.exists(dir.resolve("client/config/team.zip")));
        assertFalse(Files.exists(bundle));
        var sent = transfer(dir, 0, password, "export", "--config", config, "--output", "team.zip",
                "--password-env", "TEST_ARCHIVE_PASSWORD").getAsJsonObject("data");
        assertEquals(fingerprint, sent.get("fingerprint").getAsString());
        assertEquals(1, sent.get("revision").getAsLong());
        assertEquals(2, sent.get("fileCount").getAsInt());
        assertEquals(64, sent.get("archiveSha256").getAsString().length());
        transfer(dir, 6, password, "export", "--config", config, "--output", "team.zip");

        Path unpacked = Files.createDirectory(dir.resolve("接手人"));
        try (var zip = new java.util.zip.ZipFile(bundle.toFile())) {
            for (String name : List.of("README.md", "pack-publisher.jar", "project.zip")) {
                try (var input = zip.getInputStream(zip.getEntry(name))) {
                    Files.copy(input, unpacked.resolve(name));
                }
            }
        }
        assertTrue(Files.readString(unpacked.resolve("README.md")).contains("handoff import"));
        Path project = unpacked.resolve("project");
        transfer(unpacked, 6, java.util.UUID.randomUUID().toString(), "import");
        var wrong = transfer(unpacked, 6, password, "import", "--fingerprint", "0".repeat(64));
        assertEquals("HANDOFF_FINGERPRINT_MISMATCH", wrong.getAsJsonArray("errors").get(0).getAsJsonObject().get("code").getAsString());
        try (var entries = Files.list(unpacked)) {
            assertEquals(3, entries.count());
        }
        var received = transfer(unpacked, 0, password, "import", "--fingerprint", fingerprint).getAsJsonObject("data");
        sent.remove("archiveSha256");
        assertEquals(sent, received);
        transfer(unpacked, 6, password, "import");
        assertEquals(-1, Files.mismatch(unpacked.resolve("pack-publisher.jar"), project.resolve("pack-publisher.jar")));
        assertEquals(-1, Files.mismatch(dir.resolve("client/mods/test.jar"), project.resolve("client/mods/test.jar")));
        assertEquals("测试第一版", Files.readString(project.resolve("changelog.txt")));
        assertTrue(Files.isDirectory(project.resolve("client/kubejs")));
        for (String ignored : List.of("client/config/skip.bak", "client/config/saves", "dist", ".publisher/reports",
                ".publisher/cache", ".publisher/logs", ".publisher/candidates", ".publisher/transactions", "staging"))
            assertFalse(Files.exists(project.resolve(ignored)), ignored);
        String migrated = project.resolve("publisher.toml").toString();
        invoke(0, "config", "validate", "--config", migrated);
        Files.writeString(project.resolve("client/config/中文/test.toml"), "example = 2");
        var built = invoke(0, "build", "--config", migrated, "--no-external").getAsJsonObject("data");
        assertEquals(2, built.get("revision").getAsInt());
        invoke(0, "inspect", project.resolve("dist/staging").toString(), "--public-key", keys.resolve("public-key.pem").toString(),
                "--public-url", "https://packs.example.com/main/");
        invoke(0, "verify", "--config", migrated);
        invoke(0, "publish", "--dry-run", "--config", migrated);
        invoke(0, "publish", "--config", migrated);
        assertTrue(Files.isRegularFile(project.resolve("staging/main/manifest.json")));
        assertNotEquals(-1, Files.mismatch(dir.resolve("staging/main/manifest.json"), project.resolve("staging/main/manifest.json")));
    }

    /// 扫描、锁及恢复保护同样适用于交接，失败不创建可传递的归档。
    @Test
    void blockedHandoff() throws Exception {
        Path file = template();
        client(dir);
        invoke(0, "keygen", "--output", dir.resolve("sender").toString());
        Files.writeString(file, Files.readString(file).replace("./keys/", "./sender/")
                .replace("PACK_PRIVATE_KEY_PATH", "TEST_HANDOFF_KEY"));
        String password = java.util.UUID.randomUUID().toString();
        String @Unmodifiable [] export = {"export", "--config", file.getFileName().toString(), "--output", "team.zip"};
        Path work = Files.createDirectory(dir.resolve(".publisher"));
        try (var channel = FileChannel.open(work.resolve("work.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            transfer(dir, 12, password, export);
        }
        Path sensitive = Files.writeString(dir.resolve("client/config/secret.der"), "synthetic");
        transfer(dir, 4, password, export);
        Files.delete(sensitive);
        Path pending = Files.createDirectories(work.resolve("transactions/unfinished"));
        transfer(dir, 11, password, export);
        assertTrue(Files.isDirectory(pending));
        assertFalse(Files.exists(dir.resolve("team.zip")));
    }

    /// 用临时环境模拟带令牌的 COS 项目。所选凭据随包交接，未选目标、环境引用和本机路径不随包传递。
    @Test
    void cosHandoff() throws Exception {
        Path file = template();
        client(dir);
        invoke(0, "keygen", "--output", dir.resolve("sender").toString());
        Files.writeString(file, Files.readString(file).replace("./keys/", "./sender/")
                .replace("PACK_PRIVATE_KEY_PATH", "TEST_HANDOFF_KEY")
                .replace("[publish]", "[publish]\nstorage_config = 'shared.toml'") + """

                [targets.production]
                storage = "remote"
                prefix = "group/"
                public_url = "https://packs.example.com/group/"
                """);
        Files.writeString(dir.resolve("shared.toml"), """
                [storage.remote]
                type = "cos"
                region = "ap-shanghai"
                bucket = "example-1234567890"
                [storage.remote.credentials]
                secret_id_env = "TEST_COS_ID"
                secret_key_env = "TEST_COS_KEY"
                session_token_env = "TEST_COS_TOKEN"
                [storage.unused]
                type = "cos"
                region = "ap-shanghai"
                bucket = "unused-1234567890"
                [storage.unused.credentials]
                secret_id = "unused"
                secret_key = "PRIVATE_SENTINEL_UNUSED"
                """);
        String password = java.util.UUID.randomUUID().toString();
        String config = file.getFileName().toString();
        Path shared = dir.resolve("shared.toml");
        String text = Files.readString(shared);
        Files.writeString(shared, text.replace("TEST_COS_TOKEN", "UNSET_TOKEN_" + System.nanoTime()));
        transfer(dir, 9, password, "export", "--config", config, "--target", "production", "--output", "team.zip");
        assertFalse(Files.exists(dir.resolve("team.zip")));
        Files.writeString(shared, text);
        transfer(dir, 0, password, "export", "--config", config, "--target", "production", "--output", "team.zip");
        transfer(dir, 0, password, "import", "--input", "team.zip", "--output", "next");
        Path project = dir.resolve("next");
        Path migrated = project.resolve("publisher.toml");
        String main = Files.readString(migrated);
        String storage = Files.readString(project.resolve("secrets/storage.toml"));
        assertFalse(main.contains("PRIVATE_SENTINEL") || main.contains("staging") || main.contains("TEST_HANDOFF_KEY"));
        assertFalse(storage.contains("TEST_COS_") || storage.contains("unused") || storage.contains("PRIVATE_SENTINEL_UNUSED"));
        for (String key : List.of("ID", "KEY", "TOKEN"))
            assertTrue(storage.contains("PRIVATE_SENTINEL_" + key));
        invoke(0, "config", "show", "--config", migrated.toString());
        invoke(0, "build", "--config", migrated.toString(), "--no-external");
        invoke(0, "verify", "--config", migrated.toString());
    }

    /// 旧命令已移除。自动化模式不等待终端输入，也不接收裸口令。
    @Test
    void handoffArguments() {
        invoke(2, "key", "export", "--input", "keys", "--output", "x.zip");
        invoke(2, "key", "import", "--input", "x.zip", "--output", "keys");
        invoke(2, "handoff");
        invoke(2, "handoff", "export", "--output", "x.zip", "--password", "PRIVATE_SENTINEL");
        invoke(2, "handoff", "export", "--output", "x.zip", "--prompt");
        invoke(2, "handoff", "import", "--fingerprint", "invalid");
        invoke(2, "handoff", "import", "--password-env", "MISSING_" + System.nanoTime());
        invoke(2, "docs", "commands/key");
        assertTrue(invoke(0, "docs", "commands/handoff").toString().contains("--fingerprint"));
        assertTrue(invoke(0, "docs", "commands/instance").toString().contains("--unbind"));
    }
}
