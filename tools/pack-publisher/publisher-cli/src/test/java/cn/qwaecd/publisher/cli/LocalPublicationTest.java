package cn.qwaecd.publisher.cli;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/// 本地增量发布、历史与候选验证。
@NotNullByDefault
class LocalPublicationTest extends PublisherFixture {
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

    /// 与团队交替发布时，提前打好且手工跳号的旧项目不能覆盖同事刚提交的版本。
    @Test
    void staleParentBlocksPublication() throws Exception {
        Path file = shareProject();
        Files.writeString(file, Files.readString(file).replace("revision = \"auto\"", "revision = 9"));
        Files.writeString(dir.resolve("client/config/mine.toml"), "mine = true");
        invoke(0, "build", "--no-external", "--version", "1.0.2", "--config", file.toString());
        invoke(0, "publish", "--dry-run", "--config", file.toString());
        Path other = dir.resolve("colleague/publisher.toml");
        Files.writeString(other.resolveSibling("client/config/team.toml"), "team = true");
        invoke(0, "build", "--no-external", "--version", "1.0.1", "--config", other.toString());
        invoke(0, "publish", "--config", other.toString());
        Path site = dir.resolve("staging/main/manifest.json");
        String newer = Files.readString(site);
        assertTrue(newer.contains("config/team.toml"));
        for (boolean dry : List.of(true, false)) {
            var response = dry ? invoke(7, "publish", "--dry-run", "--config", file.toString())
                    : invoke(7, "publish", "--config", file.toString());
            assertEquals("SYNC_REQUIRED", response.getAsJsonArray("errors").get(0).getAsJsonObject().get("code").getAsString());
            assertEquals(newer, Files.readString(site));
        }
    }

    /// 交接在发布后又被编辑的输入时，历史只能提供序号，不能证明接手人已经采用最新文件。
    @Test
    void historyAloneCannotAuthorizeOverwrite() throws Exception {
        Path file = shareProject();
        Files.writeString(dir.resolve("client/config/中文/test.toml"), "unsaved = true");
        String password = java.util.UUID.randomUUID().toString();
        transfer(dir, 0, password, "export", "--config", file.toString(), "--output", "unsaved.zip");
        transfer(dir, 0, password, "import", "--input", "unsaved.zip", "--output", "another");
        Path storage = dir.resolve("another/secrets/storage.toml");
        Files.writeString(storage, Files.readString(storage).replace("../staging", "../../staging"));
        String project = dir.resolve("another/publisher.toml").toString();
        invoke(0, "build", "--no-external", "--version", "1.0.1", "--config", project);
        assertEquals("SYNC_REQUIRED", invoke(7, "publish", "--dry-run", "--config", project)
                .getAsJsonArray("errors").get(0).getAsJsonObject().get("code").getAsString());
    }

    /// 有效候选配合私钥环境引用时，只读命令和未知分派均不查询该变量或创建发布记录。
    @Test
    void signatureEnvironmentIsScanOnly() throws Exception {
        Path file = template();
        client(dir);
        invoke(0, "keygen", "--output", dir.resolve("keys").toString());
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        java.util.function.Function<String, @Nullable String> environment = key -> {
            assertEquals("PACK_PRIVATE_KEY_PATH", key);
            reads.incrementAndGet();
            return "keys/private-key.pem";
        };
        var sink = new PrintWriter(new StringWriter());
        assertEquals(0, new Publisher(sink, sink, environment).run("build", "--config", file.toString(), "--no-external"));
        assertEquals(1, reads.getAndSet(0));
        for (String action : List.of("diff", "verify", "status", "publish")) {
            var args = new ArrayList<>(List.of(action, "--config", file.toString()));
            if (action.equals("publish"))
                args.add("--dry-run");
            if (action.equals("status"))
                args.addAll(List.of("--proxy", "http://127.0.0.1:1"));
            assertEquals(0, new Publisher(sink, sink, environment).run(args.toArray(String[]::new)), action);
        }
        var commands = new ProjectCommands(new CliOutput(sink, sink), environment);
        var root = CliOptions.spec("publisher", "test");
        commands.register(root);
        assertEquals(2, commands.run(CliOptions.spec("future", "test"), file, java.util.Map.of(), null));
        assertEquals(0, reads.get());
        assertFalse(Files.exists(dir.resolve("staging/main")));
        assertFalse(Files.exists(dir.resolve(".publisher/transactions")));
        assertFalse(Files.exists(dir.resolve(".publisher/history")));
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
}
