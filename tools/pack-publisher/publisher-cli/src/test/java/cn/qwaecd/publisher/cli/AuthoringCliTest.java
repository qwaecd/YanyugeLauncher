package cn.qwaecd.publisher.cli;

import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/// 组包模式下实例绑定、工作副本与身份约束。
@NotNullByDefault
class AuthoringCliTest extends PublisherFixture {
    /// 测试工作副本首次使用已安装的签名作为共同版本，保护运行中的游戏、个人目录和原项目。
    @Test
    void authoringInstance() throws Exception {
        String project = teamUpdate().toString();
        Path root = dir.resolve("game/versions/测试组包");
        Files.createDirectories(root);
        try (var files = Files.walk(dir.resolve("client"))) {
            for (var file : files.skip(1).toList())
                Files.copy(file, root.resolve(dir.resolve("client").relativize(file)));
        }
        var state = editor(root, dir.resolve("dist/staging"), dir.resolve("sender/public-key.pem"), "https://packs.example.com/main/");
        String original = Files.readString(root.resolve("modpack.cfg"));
        Files.writeString(root.resolve("config/mine.toml"), "mine = true");
        invoke(0, "instance", "--config", project, "--input", root.toString());
        assertEquals("测试组包", invoke(0, "instance", "--config", project).getAsJsonObject("data").get("name").getAsString());
        invoke(7, "build", "--no-external", "--config", project);
        var plan = invoke(0, "sync", "--config", project).getAsJsonObject("data");
        assertEquals("1.0.0", plan.get("baseVersion").getAsString());
        assertEquals(0, plan.get("conflicts").getAsInt());
        String token = plan.get("plan").getAsString();
        var running = Files.createFile(state.resolve("game-" + ProcessHandle.current().pid() + "-0"));
        invoke(7, "sync", "--apply", "--plan", token, "--config", project);
        Files.delete(running);
        try (var channel = FileChannel.open(state.resolve("instance.lock"), StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            invoke(7, "sync", "--apply", "--plan", token, "--config", project);
        }
        invoke(0, "sync", "--apply", "--plan", token, "--config", project);
        assertEquals("example = 2", Files.readString(root.resolve("config/中文/test.toml")));
        assertEquals("example = 1", Files.readString(dir.resolve("client/config/中文/test.toml")));
        assertEquals(original, Files.readString(root.resolve("modpack.cfg")));
        assertFalse(Files.exists(state.resolve("publisher.pending")));
        invoke(0, "build", "--config", project, "--no-external", "--version", "1.0.2");
        String candidate = Files.readString(dir.resolve("dist/staging/manifest.json"));
        assertTrue(candidate.contains("mine.toml") && candidate.contains("team.toml"));
        assertFalse(candidate.contains(".hmcl") || candidate.contains("modpack.cfg"));
        Path sync = dir.resolve(".publisher/sync");
        String backup = invoke(0, "sync", "--config", project).getAsJsonObject("data").get("backup").getAsString();
        try (var list = Files.list(sync)) {
            Path last = list.filter(file -> file.toString().endsWith(".last.json")).findFirst().orElseThrow();
            Files.move(last, sync.resolve("pending.json"));
        }
        Files.writeString(state.resolve("publisher.pending"), backup);
        invoke(7, "instance", "--unbind", "--config", project);
        invoke(0, "sync", "--restore", backup, "--config", project);
        assertFalse(Files.exists(state.resolve("publisher.pending")));
        assertFalse(Files.exists(root.resolve("config/team.toml")));
        Files.delete(state.resolve("authoring.json"));
        invoke(7, "sync", "--config", project);
        invoke(0, "instance", "--unbind", "--config", project);
        invoke(7, "instance", "--input", root.toString(), "--config", project);
        invoke(0, "sync", "--config", project);
    }

    /// 重新开启组包模式后，以启动器已经升级过的安装为起点，不能复用旧打包回执或降级配置。
    @Test
    void authoringRejoin() throws Exception {
        Path project = shareProject();
        Path root = dir.resolve("game/versions/editor");
        Path site = dir.resolve("staging/main");
        Path key = dir.resolve("sender/public-key.pem");
        String url = "https://packs.example.com/main/";
        var state = editor(root, site, key, url);
        try (var files = Files.walk(dir.resolve("client"))) {
            for (var file : files.skip(1).toList())
                Files.copy(file, root.resolve(dir.resolve("client").relativize(file)));
        }
        var first = invoke(0, "sync", "--config", project.toString(), "--input", root.toString()).getAsJsonObject("data");
        invoke(0, "sync", "--config", project.toString(), "--input", root.toString(), "--apply", "--plan", first.get("plan").getAsString());
        Files.delete(state.resolve("authoring.json"));
        Path other = dir.resolve("colleague/publisher.toml");
        Files.writeString(other, Files.readString(other).replace("21.1.233", "21.1.234"));
        invoke(0, "build", "--config", other.toString(), "--version", "1.0.1", "--no-external");
        invoke(0, "publish", "--config", other.toString());
        editor(root, dir.resolve("dist/staging"), key, url);
        assertEquals("SYNC_INSTANCE_LOADER", invoke(7, "sync", "--config", project.toString(), "--input", root.toString())
                .getAsJsonArray("errors").get(0).getAsJsonObject().get("code").getAsString());
        editor(root, site, key, url);
        invoke(0, "instance", "--config", project.toString(), "--input", root.toString());
        var next = invoke(0, "sync", "--config", project.toString()).getAsJsonObject("data");
        assertEquals("UNTRACKED", next.get("state").getAsString());
        assertEquals("2", next.get("baseRevision").getAsString());
        assertEquals(0, next.getAsJsonArray("entries").size());
        invoke(0, "sync", "--config", project.toString(), "--apply", "--plan", next.get("plan").getAsString());
        assertEquals("CURRENT", invoke(0, "sync", "--config", project.toString()).getAsJsonObject("data").get("state").getAsString());
    }

    /// 不能绑定普通玩家、伪造标记、错订阅或错公钥，也不能沿用目标切换前的本机绑定。
    @Test
    void authoringIdentity() throws Exception {
        Path project = shareProject();
        Path root = dir.resolve("game/versions/editor");
        Path key = dir.resolve("sender/public-key.pem");
        String url = "https://packs.example.com/main/";
        var state = editor(root, dir.resolve("staging/main"), key, url);
        String valid = Files.readString(project);
        String raw = Files.readString(state.resolve("authoring.json"));
        for (String wrong : List.of("https://packs.example.com/other/", "https://content.yanyuge.qwaecd.cn/packs/main/")) {
            Files.writeString(project, valid.replace(url, wrong));
            invoke(7, "instance", "--config", project.toString(), "--input", root.toString());
        }
        Files.writeString(project, valid);
        Files.writeString(state.resolve("authoring.json"), raw.replace("publicKeySha256", "badField"));
        invoke(7, "instance", "--config", project.toString(), "--input", root.toString());
        Files.writeString(state.resolve("authoring.json"), raw);
        invoke(0, "instance", "--config", project.toString(), "--input", root.toString());
        Files.writeString(project, valid.replace(url, "https://packs.example.com/other/"));
        assertFalse(invoke(0, "instance", "--config", project.toString()).getAsJsonObject("data").get("bound").getAsBoolean());
        Files.writeString(project, valid);
        Files.writeString(root.resolve("modpack.cfg"), "{}");
        invoke(7, "scan", "--offline", "--config", project.toString());
        invoke(7, "sync", "--config", project.toString());
        invoke(0, "instance", "--unbind", "--config", project.toString());
    }
}
