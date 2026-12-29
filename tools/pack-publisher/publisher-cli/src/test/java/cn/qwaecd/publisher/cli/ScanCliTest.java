package cn.qwaecd.publisher.cli;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import static org.junit.jupiter.api.Assertions.*;

/// 扫描报告、轮转、工作锁和签名构建。
@NotNullByDefault
class ScanCliTest extends PublisherFixture {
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
}
