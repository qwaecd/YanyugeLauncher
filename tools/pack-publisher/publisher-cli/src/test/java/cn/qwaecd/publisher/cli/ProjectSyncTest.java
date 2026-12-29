package cn.qwaecd.publisher.cli;

import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/// 多成员项目比较、同步、恢复以及过期保护。
@NotNullByDefault
class ProjectSyncTest extends PublisherFixture {
    /// 检查更新只读目标和输入。已在本地修改的同名文件需要选择，单边新增各自保留。
    @Test
    void syncPreview() throws Exception {
        Path file = teamUpdate();
        Path both = dir.resolve("client/config/中文/test.toml");
        Files.writeString(both, "example = 3");
        Files.writeString(dir.resolve("client/config/mine.toml"), "mine = true");
        var plan = invoke(0, "sync", "--config", file.toString()).getAsJsonObject("data");
        assertEquals("UPDATE", plan.get("state").getAsString());
        assertEquals("1.0.0", plan.get("baseVersion").getAsString());
        assertEquals("1.0.1", plan.get("remoteVersion").getAsString());
        assertEquals(1, plan.get("conflicts").getAsInt());
        assertEquals(64, plan.get("plan").getAsString().length());
        var entries = plan.getAsJsonArray("entries");
        assertEquals(3, entries.size());
        assertEquals("LOCAL", entries.get(0).getAsJsonObject().get("action").getAsString());
        assertEquals("ADD", entries.get(1).getAsJsonObject().get("action").getAsString());
        assertEquals("CONFLICT", entries.get(2).getAsJsonObject().get("action").getAsString());
        assertEquals("example = 3", Files.readString(both));
        assertTrue(Files.notExists(dir.resolve("client/config/team.toml")));
        var out = new StringWriter();
        var cli = new Publisher(new PrintWriter(out, true), new PrintWriter(new StringWriter(), true));
        assertEquals(0, cli.run(new String[] { "sync", "--config", file.toString() }));
        String text = out.toString();
        assertTrue(text.contains("1.0.0") && text.contains("1.0.1") && text.contains("[3] 需要选择"));
        assertTrue(text.contains("config/中文/test.toml") && text.contains("--resolve") && text.contains("--apply --plan "));
        assertFalse(text.contains("example = 3") || text.contains(dir.toString()));
        assertEquals(2, invoke(0, "build", "--config", file.toString(), "--no-external")
                .getAsJsonObject("data").get("revision").getAsInt());
    }

    /// 同步后团队的两个修改与自己的新增文件共同进入下一个版本。同步本身不写站点。
    @Test
    void syncAndContinue() throws Exception {
        String project = teamUpdate().toString();
        Path mine = dir.resolve("client/config/mine.toml");
        Files.writeString(mine, "mine = true");
        Path site = dir.resolve("staging/main/manifest.json");
        String original = Files.readString(site);
        var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
        var applied = invoke(0, "sync", "--apply", "--plan", plan.get("plan").getAsString(),
                "--config", project).getAsJsonObject("data");
        assertEquals("SYNCED", applied.get("state").getAsString());
        assertEquals(original, Files.readString(site));
        assertEquals("example = 2", Files.readString(dir.resolve("client/config/中文/test.toml")));
        assertEquals("team = true", Files.readString(mine.resolveSibling("team.toml")));
        assertEquals("mine = true", Files.readString(mine));
        assertEquals("CURRENT", invoke(0, "sync", "--config", project).getAsJsonObject("data").get("state").getAsString());
        assertEquals(3, invoke(0, "build", "--config", project, "--no-external", "--version", "1.0.2")
                .getAsJsonObject("data").get("revision").getAsInt());
        var diff = invoke(0, "diff", "--config", project).getAsJsonObject("data");
        assertEquals(2, diff.get("previousRevision").getAsInt());
        assertEquals(1, diff.getAsJsonArray("added").size());
        assertEquals(0, diff.getAsJsonArray("changed").size());
        invoke(0, "publish", "--dry-run", "--config", project);
        invoke(0, "publish", "--config", project);
        assertTrue(Files.readString(site).contains("config/team.toml"));
        assertTrue(Files.readString(site).contains("config/mine.toml"));
    }

    /// 拒绝缺失选择、错误编号、已过时的检查结果。保留本地和采用团队版本均可撤销。
    @Test
    void syncChoicesAndUndo() throws Exception {
        String project = teamUpdate().toString();
        Path shared = dir.resolve("client/config/中文/test.toml");
        Path added = dir.resolve("client/config/team.toml");
        Files.writeString(shared, "mine");
        String token = invoke(0, "sync", "--config", project).getAsJsonObject("data").get("plan").getAsString();
        invoke(7, "sync", "--apply", "--plan", token, "--config", project);
        invoke(7, "sync", "--apply", "--plan", token, "--resolve", "1=local,2=remote", "--config", project);
        assertTrue(Files.notExists(added));
        Files.writeString(shared, "mine again");
        invoke(7, "sync", "--apply", "--plan", token, "--resolve", "2=remote", "--config", project);
        assertEquals("mine again", Files.readString(shared));
        for (String choice : List.of("local", "remote")) {
            var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
            var made = invoke(0, "sync", "--apply", "--plan", plan.get("plan").getAsString(),
                    "--resolve", "2=" + choice, "--config", project).getAsJsonObject("data");
            assertEquals(choice.equals("local") ? "mine again" : "example = 2", Files.readString(shared));
            assertEquals("team = true", Files.readString(added));
            String backup = made.get("backup").getAsString();
            Files.writeString(added, "next edit");
            invoke(7, "sync", "--restore", backup, "--config", project);
            assertEquals("next edit", Files.readString(added));
            Files.writeString(added, "team = true");
            assertEquals("RESTORED", invoke(0, "sync", "--restore", backup, "--config", project)
                    .getAsJsonObject("data").get("state").getAsString());
            assertEquals("mine again", Files.readString(shared));
            assertTrue(Files.notExists(added));
        }
    }

    /// 采用签名版本时同时接收有效发布设置。保留原始 TOML，之后显式编辑仍优先。
    @Test
    void syncEffectiveSettings() throws Exception {
        Path file = shareProject();
        String original = Files.readString(file);
        Path other = dir.resolve("colleague/publisher.toml");
        Files.writeString(other, Files.readString(other).replace("21.1.233", "21.1.234")
                .replace("optional = [\"example_optional\"]", "optional = []")
                .replace("config/example.toml", "config/中文/test.toml"));
        invoke(0, "build", "--no-external", "--version", "1.0.1", "--config", other.toString());
        invoke(0, "publish", "--config", other.toString());
        var remote = JsonParser.parseString(Files.readString(dir.resolve("staging/main/manifest.json"))).getAsJsonObject();
        assertEquals("21.1.234", remote.getAsJsonObject("game").getAsJsonObject("loader").get("version").getAsString());
        assertEquals("managed", remote.getAsJsonArray("files").get(0).getAsJsonObject().get("policy").getAsString());
        assertTrue(remote.getAsJsonArray("files").get(1).getAsJsonObject().get("required").getAsBoolean());
        String project = file.toString();
        var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
        invoke(0, "sync", "--apply", "--plan", plan.get("plan").getAsString(), "--config", project);
        assertEquals(original, Files.readString(file));
        var built = invoke(0, "build", "--config", project, "--no-external").getAsJsonObject("data");
        assertTrue(built.get("unchanged").getAsBoolean());
        assertEquals(2, built.get("revision").getAsInt());
        Files.writeString(file, original.replace("21.1.233", "21.1.235"));
        invoke(0, "build", "--config", project, "--no-external", "--version", "1.0.2");
        var diff = invoke(0, "diff", "--config", project).getAsJsonObject("data");
        assertEquals("21.1.235", diff.get("loaderVersion").getAsString());
        assertEquals("1.0.2", diff.get("version").getAsString());
        assertEquals(0, diff.getAsJsonArray("changed").size());
    }

    /// 仅有发布配置和可信公钥也能从空目录接手。检查只读，应用后恢复缺失的默认输入目录。
    @Test
    void syncFreshInput() throws Exception {
        Path file = shareProject();
        Path client = dir.resolve("fresh/client");
        Path receiver = dir.resolve("receiver.toml");
        Files.writeString(receiver, Files.readString(file).replace("./client", "./fresh/client")
                .replace("private_key_file = 'sender/private-key.pem'", ""));
        String project = receiver.toString();
        var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
        assertEquals("UNTRACKED", plan.get("state").getAsString());
        assertEquals(0, plan.get("conflicts").getAsInt());
        assertTrue(Files.notExists(client));
        invoke(0, "sync", "--apply", "--plan", plan.get("plan").getAsString(), "--config", project);
        assertEquals(-1, Files.mismatch(dir.resolve("client/mods/test.jar"), client.resolve("mods/test.jar")));
        assertTrue(Files.isDirectory(client.resolve("kubejs")));
        assertEquals("CURRENT", invoke(0, "sync", "--config", project).getAsJsonObject("data").get("state").getAsString());
        assertEquals("example = 1", Files.readString(client.resolve("config/中文/test.toml")));
        Files.move(client.resolve("config"), client.resolve("misplaced"));
        assertEquals("SYNC_SCAN", invoke(7, "sync", "--config", project).getAsJsonArray("errors")
                .get(0).getAsJsonObject().get("code").getAsString());
    }

    /// 接手人的模组目录配置不同，不能将团队模组降格为普通文件。已有相同字节时也必须核对身份。
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void syncWrongModScope(boolean present) throws Exception {
        Path file = shareProject();
        Path receiver = dir.resolve("receiver.toml");
        Files.writeString(receiver, Files.readString(file).replace("./client", "./fresh/client")
                .replace("directories = [\"mods\"]", "directories = [\"other\"]"));
        Path input = dir.resolve("fresh/client");
        Path mod = input.resolve("mods/test.jar");
        if (present) {
            Files.createDirectories(input.resolve("mods"));
            Files.copy(dir.resolve("client/mods/test.jar"), mod);
        }
        String project = receiver.toString();
        var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
        String token = plan.get("plan").getAsString();
        var result = present
                ? invoke(7, "sync", "--apply", "--plan", token, "--resolve", "2=remote", "--config", project)
                : invoke(7, "sync", "--apply", "--plan", token, "--config", project);
        var error = result.getAsJsonArray("errors").get(0).getAsJsonObject();
        assertEquals("SYNC_MOD_METADATA", error.get("code").getAsString());
        assertTrue(error.get("message").getAsString().contains("mods/test.jar"));
        assertEquals(present, Files.exists(mod));
        assertTrue(Files.notExists(input.resolve("config/中文/test.toml")));
        assertTrue(Files.notExists(dir.resolve(".publisher/sync/pending.json")));
    }

    /// 远端签名和实际对象分别复核。内容失败发生在任何本地替换或历史推进之前。
    @Test
    void syncInvalidRemote() throws Exception {
        String project = teamUpdate().toString();
        Path site = dir.resolve("staging/main");
        Path signature = site.resolve("manifest.json.sig");
        byte @Unmodifiable [] signed = Files.readAllBytes(signature);
        Files.write(signature, new byte[64]);
        invoke(6, "sync", "--config", project);
        Files.write(signature, signed);
        var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
        var remote = JsonParser.parseString(Files.readString(site.resolve("manifest.json"))).getAsJsonObject();
        var item = remote.getAsJsonArray("files").get(1).getAsJsonObject();
        Path object = site.resolve(item.getAsJsonArray("sources").get(0).getAsJsonObject().get("url").getAsString());
        Files.write(object, new byte[item.get("size").getAsInt()]);
        invoke(6, "sync", "--apply", "--plan", plan.get("plan").getAsString(), "--config", project);
        Files.delete(object);
        var error = invoke(8, "sync", "--apply", "--plan", plan.get("plan").getAsString(), "--config", project)
                .getAsJsonArray("errors").get(0).getAsJsonObject();
        assertEquals("REMOTE_UNAVAILABLE", error.get("code").getAsString());
        assertEquals(item.get("path"), error.get("path"));
        assertEquals("example = 1", Files.readString(dir.resolve("client/config/中文/test.toml")));
        assertTrue(Files.notExists(dir.resolve("client/config/team.toml")));
        assertTrue(Files.notExists(dir.resolve(".publisher/sync/pending.json")));
        assertEquals("UPDATE", invoke(0, "sync", "--config", project).getAsJsonObject("data").get("state").getAsString());
    }

    /// 模拟已经替换文件但完成标记尚未切换即退出。必须能断开站点恢复，期间拒绝打包与发布。
    @Test
    void syncInterrupted() throws Exception {
        String project = teamUpdate().toString();
        var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
        var done = invoke(0, "sync", "--apply", "--plan", plan.get("plan").getAsString(), "--config", project)
                .getAsJsonObject("data");
        Path sync = dir.resolve(".publisher/sync");
        try (var list = Files.list(sync)) {
            Path last = list.filter(file -> file.toString().endsWith(".last.json")).findFirst().orElseThrow();
            Files.move(last, sync.resolve("pending.json"));
        }
        Files.move(dir.resolve("staging"), dir.resolve("offline"));
        var status = invoke(0, "sync", "--config", project).getAsJsonObject("data");
        assertEquals("RECOVERY", status.get("state").getAsString());
        assertEquals(done.get("backup"), status.get("backup"));
        invoke(7, "build", "--config", project, "--no-external");
        invoke(7, "publish", "--config", project);
        invoke(0, "sync", "--restore", status.get("backup").getAsString(), "--config", project);
        assertEquals("example = 1", Files.readString(dir.resolve("client/config/中文/test.toml")));
        assertTrue(Files.notExists(dir.resolve("client/config/team.toml")));
        assertTrue(Files.notExists(sync.resolve("pending.json")));
        assertTrue(Files.notExists(dir.resolve("staging")));
    }

    /// 同一个模组的两个更新往往使用不同文件名。必须选择其中一个，不能混装两个版本。
    @Test
    void syncRenamedMod() throws Exception {
        Path file = shareProject();
        Path other = dir.resolve("colleague/publisher.toml");
        Path old = dir.resolve("client/mods/test.jar");
        Path local = old.resolveSibling("mine-v3.jar");
        Path remote = old.resolveSibling("team-v2.jar");
        Files.move(other.resolveSibling("client/mods/test.jar"), other.resolveSibling("client/mods/team-v2.jar"));
        invoke(0, "build", "--config", other.toString(), "--no-external", "--version", "1.0.1");
        invoke(0, "publish", "--config", other.toString());
        String project = file.toString();
        var automatic = invoke(0, "sync", "--config", project).getAsJsonObject("data");
        assertEquals(0, automatic.get("conflicts").getAsInt());
        assertEquals(1, automatic.getAsJsonArray("entries").size());
        Files.move(old, local);
        for (String choice : List.of("local", "remote")) {
            var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
            assertEquals(1, plan.get("conflicts").getAsInt());
            var row = plan.getAsJsonArray("entries").get(0).getAsJsonObject();
            assertEquals("mods/mine-v3.jar", row.getAsJsonObject("local").get("path").getAsString());
            assertEquals("mods/team-v2.jar", row.getAsJsonObject("remote").get("path").getAsString());
            var done = invoke(0, "sync", "--apply", "--plan", plan.get("plan").getAsString(),
                    "--resolve", "1=" + choice, "--config", project).getAsJsonObject("data");
            assertEquals(choice.equals("local"), Files.exists(local));
            assertEquals(choice.equals("remote"), Files.exists(remote));
            assertTrue(Files.notExists(old));
            invoke(0, "sync", "--restore", done.get("backup").getAsString(), "--config", project);
            assertTrue(Files.exists(local));
            assertTrue(Files.notExists(remote));
        }
    }

    /// 双方改动加载器版本时明确选择，未冲突的本地整合包名继续保留。不会重写配置。
    @Test
    void syncLocalSettings() throws Exception {
        Path file = shareProject();
        Path other = dir.resolve("colleague/publisher.toml");
        Files.writeString(other, Files.readString(other).replace("21.1.233", "21.1.234"));
        invoke(0, "build", "--config", other.toString(), "--no-external", "--version", "1.0.1");
        invoke(0, "publish", "--config", other.toString());
        String original = Files.readString(file).replace("21.1.233", "21.1.235").replace("示例整合包", "本地新名称");
        Files.writeString(file, original);
        String project = file.toString();
        for (String choice : List.of("local", "remote")) {
            var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
            assertEquals(1, plan.get("conflicts").getAsInt());
            var setting = plan.getAsJsonArray("entries").asList().stream().map(value -> value.getAsJsonObject())
                    .filter(item -> item.get("field").getAsString().equals("loader")).findFirst().orElseThrow();
            assertEquals("加载器版本", setting.get("path").getAsString());
            var again = invoke(0, "sync", "--config", project).getAsJsonObject("data");
            assertEquals(plan.get("entries"), again.get("entries"));
            assertEquals(plan.get("plan"), again.get("plan"));
            assertEquals("21.1.235", setting.get("localValue").getAsString());
            assertEquals("21.1.234", setting.get("remoteValue").getAsString());
            var done = invoke(0, "sync", "--apply", "--plan", plan.get("plan").getAsString(),
                    "--resolve", setting.get("index").getAsString() + "=" + choice, "--config", project).getAsJsonObject("data");
            assertEquals(0, done.get("updated").getAsInt());
            assertEquals(original, Files.readString(file));
            invoke(0, "build", "--config", project, "--no-external");
            var made = JsonParser.parseString(Files.readString(dir.resolve("dist/staging/manifest.json"))).getAsJsonObject();
            assertEquals("本地新名称", made.get("name").getAsString());
            assertEquals(choice.equals("local") ? "21.1.235" : "21.1.234",
                    made.getAsJsonObject("game").getAsJsonObject("loader").get("version").getAsString());
            assertEquals("1.0.1", made.get("version").getAsString());
            invoke(0, "sync", "--restore", done.get("backup").getAsString(), "--config", project);
        }
    }

    /// 只允许按计划内的编号比较已签名的小配置，不暴露原文或任意键，预览过期后须重新检查。
    @Test
    void syncComparison() throws Exception {
        Path file = shareProject();
        Path other = dir.resolve("colleague/publisher.toml");
        Path local = dir.resolve("client/config/balance.json");
        String project = file.toString();
        Files.writeString(other.resolveSibling("client/config/balance.json"), "{\"limit\":20,\"custom\":50}");
        invoke(0, "build", "--config", other.toString(), "--no-external", "--version", "1.0.1");
        invoke(0, "publish", "--config", other.toString());
        Files.writeString(local, "{\"limit\":8,\"custom\":40}");
        var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
        String token = plan.get("plan").getAsString();
        invoke(2, "sync", "--detail", "1", "--config", project);
        invoke(2, "sync", "--apply", "--detail", "1", "--plan", token, "--config", project);
        invoke(7, "sync", "--plan", token, "--detail", "88", "--config", project);
        var detail = invoke(0, "sync", "--plan", token, "--detail", "1", "--config", project).getAsJsonObject("data");
        assertEquals(1, detail.getAsJsonArray("differences").size());
        var limit = detail.getAsJsonArray("differences").get(0).getAsJsonObject();
        assertEquals("8", limit.get("local").getAsString());
        assertEquals("20", limit.get("remote").getAsString());
        assertFalse(detail.toString().contains("custom"));
        Files.writeString(local, "{\"limit\":11}");
        invoke(7, "sync", "--plan", token, "--detail", "1", "--config", project);
    }

    /// 参数不能省略确认、混用恢复与应用或重复选择。离线帮助随同一个 JAR 分发。
    @Test
    void syncArguments() throws Exception {
        String project = template().toString();
        String digest = "a".repeat(64);
        invoke(0, "keygen", "--output", dir.resolve("keys").toString());
        invoke(2, "sync", "--apply", "--config", project);
        invoke(2, "sync", "--plan", digest, "--config", project);
        invoke(2, "sync", "--apply", "--plan", digest, "--restore", java.util.UUID.randomUUID().toString(), "--config", project);
        for (String value : List.of("1=remote,1=local", "1=skip", "0=local", "1=remote,", "2", "all=local"))
            invoke(2, "sync", "--apply", "--plan", digest, "--resolve", value, "--config", project);
        assertEquals("EMPTY", invoke(0, "sync", "--config", project).getAsJsonObject("data").get("state").getAsString());
        assertTrue(invoke(0, "docs", "commands/sync").toString().contains("--resolve"));
    }

    /// 目标位置被本地目录占用或已明确排除时，不能写入、更不能遗留一个无法恢复的事务。
    @Test
    void syncOccupiedDestination() throws Exception {
        Path file = teamUpdate();
        String project = file.toString();
        Path directory = Files.createDirectory(dir.resolve("client/config/team.toml"));
        Path nested = Files.writeString(directory.resolve("own.toml"), "mine");
        for (boolean exclude : List.of(false, true)) {
            if (exclude)
                Files.writeString(file, Files.readString(file).replace("**/*.bak", "config/team.toml"));
            var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
            var response = invoke(7, "sync", "--apply", "--plan", plan.get("plan").getAsString(), "--config", project);
            var error = response.getAsJsonArray("errors").get(0).getAsJsonObject();
            assertEquals("SYNC_PATH", error.get("code").getAsString());
            assertTrue(error.get("message").getAsString().contains("config/team.toml"));
            assertTrue(Files.notExists(dir.resolve(".publisher/sync/pending.json")));
            assertEquals("mine", Files.readString(nested));
            assertEquals("example = 1", Files.readString(dir.resolve("client/config/中文/test.toml")));
        }
    }

    /// 预览后另一位成员又提交了更新，必须重新预览，不可能使用旧计划开始写文件。
    @Test
    void syncRemoteChanged() throws Exception {
        String project = teamUpdate().toString();
        var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
        Path other = dir.resolve("colleague/publisher.toml");
        Files.writeString(other.resolveSibling("client/config/team.toml"), "team = 3");
        invoke(0, "build", "--no-external", "--version", "1.0.2", "--config", other.toString());
        invoke(0, "publish", "--config", other.toString());
        var response = invoke(7, "sync", "--apply", "--plan", plan.get("plan").getAsString(), "--config", project);
        assertEquals("SYNC_CHANGED", response.getAsJsonArray("errors").get(0).getAsJsonObject().get("code").getAsString());
        assertTrue(Files.notExists(dir.resolve("client/config/team.toml")));
        assertEquals("1.0.2", invoke(0, "sync", "--config", project).getAsJsonObject("data").get("remoteVersion").getAsString());
    }

    /// 再次接手同一路径时，即使原始配置不同，选择保留本地也应保留上一次实际采用的策略。
    @Test
    void syncKeepsAdoptedPolicy() throws Exception {
        String project = shareProject().toString();
        Path other = dir.resolve("colleague/publisher.toml");
        Files.writeString(other, Files.readString(other).replace("config/example.toml", "config/中文/test.toml"));
        invoke(0, "build", "--config", other.toString(), "--version", "1.0.1", "--no-external");
        invoke(0, "publish", "--config", other.toString());
        var first = invoke(0, "sync", "--config", project).getAsJsonObject("data");
        invoke(0, "sync", "--apply", "--plan", first.get("plan").getAsString(), "--config", project);
        Files.writeString(other, Files.readString(other).replace("policy = \"managed\"", "policy = \"once\""));
        Files.writeString(other.resolveSibling("client/config/中文/test.toml"), "example = 2");
        invoke(0, "build", "--config", other.toString(), "--version", "1.0.2", "--no-external");
        invoke(0, "publish", "--config", other.toString());
        Files.writeString(dir.resolve("client/config/中文/test.toml"), "example = 3");
        var second = invoke(0, "sync", "--config", project).getAsJsonObject("data");
        invoke(0, "sync", "--apply", "--plan", second.get("plan").getAsString(), "--resolve", "1=local", "--config", project);
        invoke(0, "build", "--no-external", "--version", "1.0.3", "--config", project);
        var files = JsonParser.parseString(Files.readString(dir.resolve("dist/staging/manifest.json"))).getAsJsonObject()
                .getAsJsonArray("files");
        assertEquals("managed", files.get(0).getAsJsonObject().get("policy").getAsString());
    }

    /// 显式包含的单文件被团队移除后，后续构建仍可继续，重新加入时仍在原允许范围内。
    @Test
    void syncExplicitFileRemoval() throws Exception {
        Path file = template();
        client(dir);
        invoke(0, "keygen", "--output", dir.resolve("keys").toString());
        String initial = Files.readString(file).replace("private_key_env = \"PACK_PRIVATE_KEY_PATH\"",
                "private_key_file = 'keys/private-key.pem'").replace("\"kubejs\"]", "\"kubejs\", \"options.txt\"]");
        Files.writeString(file, initial);
        Path options = Files.writeString(dir.resolve("client/options.txt"), "music:off");
        String project = file.toString();
        invoke(0, "build", "--config", project, "--no-external");
        invoke(0, "publish", "--config", project);
        Path second = dir.resolve("other/publisher.toml");
        Files.createDirectories(second.getParent());
        String config = initial.replace("./keys/", "../keys/").replace("'keys/", "'../keys/").replace("./staging", "../staging");
        Files.writeString(second, config);
        String team = second.toString();
        var first = invoke(0, "sync", "--config", team).getAsJsonObject("data");
        invoke(0, "sync", "--config", team, "--apply", "--plan", first.get("plan").getAsString());
        for (boolean restore : List.of(false, true)) {
            Files.writeString(second, restore ? config : config.replace(", \"options.txt\"", ""));
            invoke(0, "build", "--config", team, "--version", restore ? "1.0.2" : "1.0.1", "--no-external");
            invoke(0, "publish", "--config", team);
            var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
            invoke(0, "sync", "--config", project, "--apply", "--plan", plan.get("plan").getAsString());
            assertEquals(restore, Files.exists(options));
            assertTrue(invoke(0, "build", "--config", project, "--no-external")
                    .getAsJsonObject("data").get("unchanged").getAsBoolean());
            assertEquals(initial, Files.readString(file));
        }
    }
}
