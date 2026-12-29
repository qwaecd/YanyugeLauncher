package cn.qwaecd.publisher.cli;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// 终端编码与独立发行 JAR 验收。
@NotNullByDefault
class PublisherTest extends PublisherFixture {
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
}
