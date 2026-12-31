package cn.qwaecd.publisher.cli;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// 从独立 JAR 驱动本机接口。所有密钥在临时目录即时生成，唯一的公开下载端也只监听回环地址。
@NotNullByDefault
@Timeout(90)
final class WebServerTest {
    /// 本次测试独占的项目与本地存储。
    @TempDir
    Path dir;

    /// 测试进程禁止打开桌面，明确验证无图形环境也可以配对、交接和发布。
    private static ProcessBuilder tool(Path cwd, String @Unmodifiable ... args) {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.awt.headless=true", "-jar", System.getProperty("publisher.jar")));
        command.addAll(List.of(args));
        return new ProcessBuilder(command).directory(cwd.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
    }

    /// 解析随包工具的标准 JSON 输出，用于核对命令行与浏览器之间的互操作。
    private static JsonObject cli(String @Unmodifiable ... args) {
        var output = new ByteArrayOutputStream();
        var command = new ArrayList<>(List.of(args));
        command.add("--json");
        int status = Publisher.execute(output, new ByteArrayOutputStream(), null, command.toArray(String[]::new));
        assertEquals(0, status, () -> output.toString(UTF_8));
        return JsonParser.parseString(output.toString(UTF_8)).getAsJsonObject();
    }

    /// 构造有排除文件和可选模组的输入。平台请求禁用，公开来源只允许使用测试端口。
    private Path project(int port, boolean storageOnly) throws IOException {
        Path file = dir.resolve("publisher.toml");
        cli("init", "--config", file.toString());
        cli("keygen", "--output", dir.resolve("keys").toString());
        Files.writeString(file, "development = true\n" + Files.readString(file)
                .replace("private_key_env = \"PACK_PRIVATE_KEY_PATH\"", "private_key_file = 'keys/private-key.pem'")
                .replace("enabled = true", "enabled = false")
                .replace("https://packs.example.com/main/", "http://127.0.0.1:" + port + "/main/")
                .replace("verification = \"storage\"", storageOnly ? "verification = 'storage'" : "verification = 'public'"));
        Files.createDirectories(dir.resolve("client/kubejs"));
        Path config = Files.createDirectories(dir.resolve("client/config"));
        Files.writeString(config.resolve("lake.toml"), "sample = true");
        Files.writeString(config.resolve("skip.bak"), "backup");
        Files.writeString(config.resolve("other.toml"), "another = true");
        Path mods = Files.createDirectories(dir.resolve("client/mods"));
        Files.writeString(mods.resolve("disabled.jar.disabled"), "disabled");
        try (var zip = new ZipOutputStream(Files.newOutputStream(mods.resolve("test.jar")))) {
            zip.putNextEntry(new ZipEntry("fabric.mod.json"));
            zip.write("{\"id\":\"example_optional\"}".getBytes(UTF_8));
        }
        return file;
    }

    /// 把临时命令行的配对凭证仅保留在内存中。请求失败、超时和断言退出均终止子进程。
    @NotNullByDefault
    private static final class Browser implements AutoCloseable {
        /// 独立的 JAR 实例。
        private final Process process;
        /// 只访问本次进程分配的本机地址。
        private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        /// 精确的 HTTP 来源，不含尾斜线。
        private final String origin;
        /// 每次测试进程重新随机生成，绝不输出到断言或日志。
        private final String pairing;
        /// 最近一次收到的页面序号。
        private long revision;

        /// 读取服务实际分配的端口和临时配对码。
        Browser(Path cwd, String @Unmodifiable ... flags) throws IOException {
            var args = new ArrayList<>(List.of("web", "--no-open"));
            args.addAll(List.of(flags));
            process = tool(cwd, args.toArray(String[]::new)).start();
            try {
                var reader = process.inputReader(UTF_8);
                String address = Objects.requireNonNull(reader.readLine());
                origin = address.substring(address.indexOf("http"), address.length() - 1);
                assertTrue(origin.matches("http://127\\.0\\.0\\.1:[0-9]+"));
                pairing = Objects.requireNonNull(reader.readLine()).split(" ")[1];
                assertTrue(pairing.length() == 36);
            } catch (IOException | RuntimeException | AssertionError failure) {
                process.destroyForcibly();
                throw failure;
            }
        }

        /// 返回未授权的 HTTP 请求，以便单独测试各层防护。
        private HttpRequest.Builder request(String path) {
            return HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(10));
        }

        /// 设置配对凭证。相互独立的测试请求不使用 Cookie。
        private HttpRequest.Builder authorized(String path) {
            return request(path).header("X-Publisher-Session", pairing);
        }

        /// 使用浏览器同源提交的媒体类型和来源。
        private HttpRequest.Builder post(String action, String body) {
            return authorized("/api/" + action).header("Origin", origin).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
        }

        /// 读取状态码与响应头。失败时只打印状态码，不回显凭证。
        private HttpResponse<String> send(HttpRequest.Builder builder, int expected) throws IOException, InterruptedException {
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
            assertEquals(expected, response.statusCode());
            assertTrue(response.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
            return response;
        }

        /// 等待后台任务实际结束。进行中只可见任务，完成后只返回脱敏视图。
        private JsonObject state() throws IOException, InterruptedException {
            long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
            while (System.nanoTime() < limit) {
                String body = send(authorized("/api/state"), 200).body();
                assertFalse(body.contains(pairing) || body.contains("private-key.pem") || body.contains("secrets/"));
                JsonObject state = JsonParser.parseString(body).getAsJsonObject();
                revision = state.get("revision").getAsLong();
                if (state.has("view")) {
                    assertFalse(state.has("task"));
                    return state.getAsJsonObject("view");
                }
                assertTrue(state.getAsJsonObject("task").has("phase"));
                Thread.sleep(25);
            }
            throw new AssertionError("本机任务未按时完成");
        }

        /// 按页面协议提交。成功受理后版本号必须恰好推进一次。
        private JsonObject act(String action, JsonObject body) throws IOException, InterruptedException {
            long before = revision;
            body.addProperty("revision", before);
            send(post(action, body.toString()), 202);
            JsonObject view = state();
            assertEquals(before + 1, revision);
            return view;
        }

        /// 不含额外字段的操作必须成功。
        private JsonObject act(String action) throws IOException, InterruptedException {
            var view = act(action, new JsonObject());
            assertFalse(view.has("error"), () -> action + " " + view.get("error"));
            return view;
        }

        /// 确认必须来自一次有效的预演。
        private JsonObject publish(JsonObject preview) throws IOException, InterruptedException {
            var fields = new JsonObject();
            fields.add("confirm", preview.getAsJsonObject("plan").get("confirm"));
            return act("publish", fields);
        }

        /// 验证页面退出可正常结束服务。异常时也不遗留测试实例。
        @Override
        public void close() throws Exception {
            try {
                if (process.isAlive()) {
                    state();
                    send(post("stop", "{\"revision\":" + revision + "}"), 202);
                    assertTrue(process.waitFor(8, TimeUnit.SECONDS));
                }
                assertEquals(0, process.exitValue());
            } finally {
                process.destroyForcibly();
            }
        }
    }

    /// 根据扫描路径获得 WebUI 使用的整表索引。
    private static int index(JsonObject view, String path) {
        var entries = view.getAsJsonObject("scan").getAsJsonArray("files");
        for (int i = 0; i < entries.size(); i++)
            if (entries.get(i).getAsJsonObject().get("path").getAsString().equals(path))
                return i;
        throw new AssertionError(path);
    }

    /// 选择一份配置并将默认可选的模组改为必需，遗漏另一份可用配置以验证选择范围。
    private static JsonObject selection(JsonObject view) {
        var body = new JsonObject();
        var files = new JsonArray();
        for (String path : List.of("config/lake.toml", "mods/test.jar")) {
            var choice = new JsonObject();
            choice.addProperty("index", index(view, path));
            if (path.startsWith("mods/"))
                choice.addProperty("required", true);
            files.add(choice);
        }
        body.add("files", files);
        body.addProperty("version", "2.1");
        body.addProperty("notes", "版本说明\n第二行");
        body.addProperty("mode", "local");
        return body;
    }

    /// 预期错误不得携带任何可再次提交的预演许可。
    private static void failed(JsonObject view, String code) {
        assertTrue(view.has("error"), code);
        assertEquals(code, view.getAsJsonObject("error").get("code").getAsString());
        assertFalse(view.has("plan"));
    }

    /// 交互命令不改变单文档输出约定。无效的脚本调用必须直接退出，不能启动服务或输出配对码。
    @Test
    void commandContract() throws Exception {
        assertTrue(cli("docs", "commands/web").get("data").getAsString().contains("--no-open"));
        for (String flag : List.of("--json", "--strict", "--quiet")) {
            var process = tool(dir, "web", "--no-open", flag).start();
            try {
                assertTrue(process.waitFor(10, TimeUnit.SECONDS));
                assertEquals(2, process.exitValue());
                String response = new String(process.getInputStream().readAllBytes(), UTF_8);
                assertFalse(response.contains("127.0.0.1:") || response.contains("配对码"));
                if (flag.equals("--json")) {
                    var result = JsonParser.parseString(response).getAsJsonObject();
                    assertEquals("web", result.get("command").getAsString());
                    assertEquals(2, result.get("exitCode").getAsInt());
                    assertEquals("INVALID_ARGUMENT", result.getAsJsonArray("errors").get(0).getAsJsonObject().get("code").getAsString());
                }
            } finally {
                process.destroyForcibly();
            }
        }
    }

    /// 验证打包的静态资源、精确主机和来源、请求上限、操作白名单及旧页面保护。
    @Test
    void httpBoundary() throws Exception {
        try (var web = new Browser(dir)) {
            String empty = "{\"revision\":0}";
            var html = web.send(web.request("/"), 200);
            assertTrue(html.body().contains("整合包发布工具"));
            assertTrue(html.headers().firstValue("Content-Security-Policy").orElseThrow().contains("frame-ancestors 'none'"));
            assertEquals("no-store", html.headers().firstValue("Cache-Control").orElseThrow());
            var assets = java.util.regex.Pattern.compile("/assets/[A-Za-z0-9_-]+\\.(css|js)").matcher(html.body());
            int found = 0;
            while (assets.find()) {
                assertFalse(web.send(web.request(assets.group()), 200).body().isBlank());
                found++;
            }
            assertEquals(2, found);
            for (String path : List.of("/lake.webp", "/curious-fox.svg", "/yanyuge-horizontal.svg", "/yanyuge-mark.svg"))
                web.send(web.request(path), 200);
            web.send(web.request("/publisher.toml"), 404);
            web.send(web.request("/META-INF/MANIFEST.MF"), 404);
            web.send(web.request("/assets/../publisher.toml"), 404);
            web.send(web.request("/%2E%2E/publisher.toml"), 404);
            web.send(web.request("/api/state"), 403);
            web.send(web.authorized("/api/state?value=x"), 403);
            web.send(web.authorized("/api/open"), 404);
            web.send(web.post("cancel-picker", empty), 409);
            web.send(web.post("anything", empty), 404);
            // 连续拒绝仍在传输正文的请求，下一次合法状态查询也必须能得到完整响应。
            for (int i = 0; i < 5; i++) {
                web.send(web.post("home", empty).setHeader("Origin", "https://other.invalid"), 403);
                web.send(web.post("home", empty).setHeader("Content-Type", "text/plain"), 415);
                web.send(web.authorized("/api/home").POST(HttpRequest.BodyPublishers.ofString(empty)), 403);
                assertEquals("home", web.state().get("page").getAsString());
            }
            web.send(web.post("home", "{revision:0}"), 400);
            web.send(web.post("home", "x".repeat(8 * 1024 * 1024 + 1)), 413);
            try (var socket = new Socket("127.0.0.1", URI.create(web.origin).getPort())) {
                socket.setSoTimeout(3000);
                socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: other.invalid\r\nConnection: close\r\n\r\n".getBytes(UTF_8));
                assertTrue(new String(socket.getInputStream().readAllBytes(), UTF_8).startsWith("HTTP/1.1 403"));
            }
            assertEquals("home", web.state().get("page").getAsString());
            assertFalse(web.act("home").has("config"));
            web.send(web.post("home", empty), 409);
            Path imported = Files.createDirectory(dir.resolve("project"));
            Files.createFile(imported.resolve("publisher.toml"));
            assertEquals("project/publisher.toml", web.act("home").get("config").getAsString());
            failed(web.act("choose-archive", new JsonObject()), "DESKTOP_UNAVAILABLE");
        }
    }

    /// 外层与 project.zip 均由正式交接逻辑校验，任何失败都不得占用最终目录或保留口令。
    @Test
    void importAndBuild() throws Exception {
        project(1, true);
        String password = UUID.randomUUID().toString();
        var command = tool(dir, "handoff", "export", "--output", "team.zip", "--json");
        command.environment().put("PACK_HANDOFF_PASSWORD", password);
        var export = command.start();
        String fingerprint;
        try {
            assertTrue(export.waitFor(20, TimeUnit.SECONDS));
            String response = new String(export.getInputStream().readAllBytes(), UTF_8);
            assertFalse(response.contains(password));
            assertEquals(0, export.exitValue(), response);
            fingerprint = JsonParser.parseString(response).getAsJsonObject().getAsJsonObject("data").get("fingerprint").getAsString();
        } finally {
            export.destroyForcibly();
        }
        Path recipient = Files.createDirectory(dir.resolve("接手人"));
        try (var outer = new java.util.zip.ZipFile(dir.resolve("team.zip").toFile());
             var payload = outer.getInputStream(outer.getEntry("project.zip"))) {
            Files.copy(payload, recipient.resolve("project.zip"));
        }
        Path project = recipient.resolve("project");
        try (var web = new Browser(recipient)) {
            assertEquals("project.zip", web.state().get("archive").getAsString());
            var args = new JsonObject();
            args.addProperty("password", UUID.randomUUID().toString());
            failed(web.act("import", args), "HANDOFF_IMPORT_FAILED");
            args.addProperty("password", password);
            args.addProperty("fingerprint", "0".repeat(64));
            failed(web.act("import", args), "HANDOFF_FINGERPRINT_MISMATCH");
            assertFalse(Files.exists(project));
            args.addProperty("fingerprint", fingerprint);
            JsonObject view = web.act("import", args);
            assertFalse(view.toString().contains(password));
            assertFalse(view.has("error"), () -> String.valueOf(view.get("error")));
            assertEquals(fingerprint, view.get("fingerprint").getAsString());
            assertEquals("review", view.get("page").getAsString());
            assertFalse(view.getAsJsonObject("scan").toString().contains("sha256"));
            assertFalse(Files.exists(project.resolve("staging")));
            assertFalse(Files.exists(project.resolve("dist")));
            String original = Files.readString(project.resolve("publisher.toml"));
            JsonObject built = web.act("build", selection(view));
            assertFalse(built.has("error"), () -> String.valueOf(built.get("error")));
            assertEquals("built", built.get("page").getAsString());
            var candidate = built.getAsJsonObject("candidate");
            assertEquals("2.1", candidate.get("version").getAsString());
            assertEquals("版本说明\n第二行", candidate.get("notes").getAsString());
            assertEquals(2, candidate.getAsJsonArray("files").size());
            assertTrue(candidate.getAsJsonArray("files").get(1).getAsJsonObject().get("required").getAsBoolean());
            assertEquals(original, Files.readString(project.resolve("publisher.toml")));
            var verified = cli("verify", "--config", project.resolve("publisher.toml").toString()).getAsJsonObject("data");
            assertEquals(verified.get("manifestSha256"), candidate.get("manifestSha256"));
            assertTrue(web.act("home").get("occupied").getAsBoolean());
            failed(web.act("import", args), "EXISTS");
            assertEquals(original, Files.readString(project.resolve("publisher.toml")));
        }
        try (var web = new Browser(recipient)) {
            assertTrue(web.state().has("config"));
            assertFalse(web.act("open").has("scan"));
            web.act("candidate");
            var dry = web.act("preview");
            assertFalse(Files.exists(project.resolve("staging")));
            var result = web.publish(dry);
            assertEquals("STORED", result.getAsJsonObject("result").get("state").getAsString());
            assertTrue(Files.exists(project.resolve("staging/main/manifest.json")));
        }
    }

    /// 文件定位只使用当前整表的原始索引，普通排除文件也可定位，受保护条目与目录不可定位。
    @Test
    void revealScanFile() throws Exception {
        project(1, true);
        Files.createDirectory(dir.resolve("client/config/folder.bak"));
        Files.createDirectory(dir.resolve("client/config/saves"));
        try (var web = new Browser(dir)) {
            web.state();
            var view = web.act("open");
            var scan = view.getAsJsonObject("scan");
            var entries = scan.getAsJsonArray("files");
            var request = new JsonObject();
            request.add("scanId", scan.get("id"));
            for (String path : List.of("config/lake.toml", "mods/test.jar", "mods/disabled.jar.disabled", "config/skip.bak")) {
                int index = index(view, path);
                assertTrue(entries.get(index).getAsJsonObject().get("canReveal").getAsBoolean());
                request.addProperty("index", index);
                var result = web.act("reveal-file", request).getAsJsonObject("scan");
                assertEquals(scan.get("id"), result.get("id"));
                assertEquals(entries, result.get("files"));
                assertEquals(index, result.getAsJsonObject("reveal").get("index").getAsInt());
                assertTrue(result.getAsJsonObject("reveal").get("message").getAsString().contains("文件管理器"));
            }
            for (String path : List.of("<protected>", "config/folder.bak")) {
                int index = index(view, path);
                assertFalse(entries.get(index).getAsJsonObject().has("canReveal"));
                request.addProperty("index", index);
                failed(web.act("reveal-file", request), "INVALID_ARGUMENT");
            }
            request.addProperty("index", entries.size());
            failed(web.act("reveal-file", request), "INVALID_ARGUMENT");
            request.addProperty("index", index(view, "config/lake.toml"));
            request.addProperty("path", "config/other.toml");
            failed(web.act("reveal-file", request), "INVALID_ARGUMENT");
            request.remove("path");
            Files.move(dir.resolve("client/config/lake.toml"), dir.resolve("moved.toml"));
            var moved = web.act("reveal-file", request).getAsJsonObject("scan").getAsJsonObject("reveal");
            assertTrue(moved.get("message").getAsString().contains("移走"));
            web.act("scan");
            failed(web.act("reveal-file", request), "INVALID_ARGUMENT");
        }
    }

    /// 变化后的输入、越界选择、旧预演和并发写入都必须在产生新结果前停止。
    @Test
    void confirmationAndRecovery() throws Exception {
        Path config = project(1, true);
        Path output = dir.resolve("dist/staging");
        Path remote = dir.resolve("staging/main");
        try (var web = new Browser(dir, "--config", config.toString(), "--target", "staging")) {
            JsonObject view = web.act("open");
            for (int invalid : List.of(-1, index(view, "config/skip.bak"), 10000)) {
                var bad = selection(view);
                bad.getAsJsonArray("files").get(0).getAsJsonObject().addProperty("index", invalid);
                failed(web.act("build", bad), "INVALID_ARGUMENT");
            }
            var duplicate = selection(view);
            duplicate.getAsJsonArray("files").add(duplicate.getAsJsonArray("files").get(0));
            failed(web.act("build", duplicate), "INVALID_ARGUMENT");
            var policy = selection(view);
            policy.getAsJsonArray("files").get(0).getAsJsonObject().addProperty("required", true);
            failed(web.act("build", policy), "INVALID_ARGUMENT");
            Files.writeString(dir.resolve("client/config/lake.toml"), "sample = false");
            failed(web.act("build", selection(view)), "INPUT_CHANGED");
            assertFalse(Files.exists(output));
            var next = web.act("scan");
            var built = web.act("build", selection(next));
            assertTrue(built.has("candidate"), () -> String.valueOf(built.get("error")));
            assertEquals("review", web.act("review").get("page").getAsString());
            web.act("built");
            failed(web.act("publish", new JsonObject()), "PREVIEW_REQUIRED");
            var dry = web.act("preview");
            assertEquals(2, dry.getAsJsonObject("plan").get("uploadObjects").getAsInt());
            assertFalse(Files.exists(remote));
            web.act("built");
            failed(web.publish(dry), "PREVIEW_REQUIRED");
            var readOnly = web.act("preview");
            assertFalse(web.act("status").has("plan"));
            failed(web.publish(readOnly), "PREVIEW_REQUIRED");
            assertFalse(Files.exists(remote));
            var valid = web.act("preview");
            web.send(web.post("cancel-picker", "{\"revision\":" + web.revision + "}"), 409);
            assertEquals(valid.get("plan"), web.state().get("plan"));
            try (var channel = FileChannel.open(dir.resolve(".publisher/work.lock"), StandardOpenOption.WRITE);
                 var lock = channel.lock()) {
                assertTrue(lock.isValid());
                failed(web.publish(valid), "WORK_LOCKED");
            }
            failed(web.publish(valid), "PREVIEW_REQUIRED");
            var stale = web.act("preview");
            String original = Files.readString(config);
            Files.writeString(config, original.replace("./staging", "./other"));
            failed(web.publish(stale), "PROJECT_CHANGED");
            assertFalse(Files.exists(dir.resolve("other")));
            assertFalse(Files.exists(remote));
            Files.writeString(config, original);

            // 模拟另一客户端补齐一个对象。旧确认必须在写入其余文件之前失效。
            var old = web.act("preview");
            String hash = old.getAsJsonObject("plan").getAsJsonArray("uploads").get(0).getAsString();
            String object = "files/sha256/" + hash.substring(0, 2) + "/" + hash;
            Files.createDirectories(Objects.requireNonNull(remote.resolve(object).getParent()));
            Files.copy(output.resolve(object), remote.resolve(object));
            failed(web.publish(old), "PLAN_CHANGED");
            assertFalse(Files.exists(remote.resolve("manifest.json")));
            try (var files = Files.walk(remote)) {
                assertEquals(1, files.filter(Files::isRegularFile).count());
            }
            var retry = web.act("preview");
            assertEquals(1, retry.getAsJsonObject("plan").get("skipObjects").getAsInt());
            var published = web.publish(retry);
            assertEquals("STORED", published.getAsJsonObject("result").get("state").getAsString());
            failed(web.publish(retry), "PREVIEW_REQUIRED");

            // 还原刚提交签名、尚未提交清单的本机事务现场。重启后只能选择原包恢复。
            Path history = dir.resolve(".publisher/reports/publish");
            try (var reports = Files.list(history)) {
                Path journal = reports.filter(Files::isDirectory).findFirst().orElseThrow();
                Files.move(journal, dir.resolve(".publisher/transactions").resolve(journal.getFileName()));
            }
            Files.move(remote.resolve("manifest.json"), dir.resolve("saved-manifest"));
        }
        try (var web = new Browser(dir)) {
            var opened = web.act("open");
            assertTrue(opened.getAsJsonObject("project").getAsJsonObject("history").get("pending").getAsBoolean());
            failed(web.act("scan", new JsonObject()), "TRANSACTION_PENDING");
            web.act("candidate");
            var resume = web.act("preview");
            assertTrue(resume.getAsJsonObject("plan").get("recovering").getAsBoolean());
            assertEquals(0, resume.getAsJsonObject("plan").get("uploadObjects").getAsInt());
            assertEquals("STORED", web.publish(resume).getAsJsonObject("result").get("state").getAsString());
            assertEquals(-1, Files.mismatch(dir.resolve("saved-manifest"), remote.resolve("manifest.json")));
            assertFalse(web.act("open").getAsJsonObject("project").getAsJsonObject("history").get("pending").getAsBoolean());
            web.act("candidate");
            var before = web.act("preview");
            cli("build", "--config", config.toString(), "--version", "2.2", "--no-external");
            failed(web.publish(before), "CANDIDATE_CHANGED");
            assertEquals(-1, Files.mismatch(dir.resolve("saved-manifest"), remote.resolve("manifest.json")));
            JsonObject changed = web.act("candidate").getAsJsonObject("candidate");
            assertEquals("2.1", changed.get("previousVersion").getAsString());
            assertEquals("2", changed.get("revision").getAsString());
        }
    }

    /// 编辑期间另一终端打包时，旧页面不能覆盖新产物。无产物变为有产物和已有产物被更新均须处理。
    @Test
    void parallelCliBuild() throws Exception {
        Path config = project(1, true);
        try (var web = new Browser(dir)) {
            JsonObject view = web.act("open");
            for (String version : List.of("2.0", "2.2")) {
                var external = cli("build", "--config", config.toString(), "--version", version, "--no-external");
                failed(web.act("build", selection(view)), "OUTPUT_CHANGED");
                var actual = cli("verify", "--config", config.toString()).getAsJsonObject("data");
                assertEquals(external.getAsJsonObject("data").get("manifestSha256"), actual.get("manifestSha256"));
                view = web.act("scan");
            }
        }
    }

    /// 切换目标不能携带前一目标的许可。另一份项目先发布了同序号的不同包时停止，保留原始长整型序号。
    @Test
    void conflictingRelease() throws Exception {
        Path config = project(1, true);
        String revision = "9007199254740993";
        String toml = Files.readString(config).replace("revision = \"auto\"", "revision = " + revision) + """

                [targets.test]
                storage = "local"
                prefix = "test/"
                public_url = "http://127.0.0.1:1/test/"
                verification = "storage"
                """;
        Files.writeString(config, toml);
        try (var web = new Browser(dir, "--target", "test")) {
            var test = web.act("open");
            assertEquals("test", test.getAsJsonObject("project").get("target").getAsString());
            web.act("build", selection(test));
            var plan = web.act("preview");
            var change = new JsonObject();
            change.addProperty("target", "staging");
            var stage = web.act("open", change);
            assertFalse(stage.has("plan") || stage.has("candidate"));
            assertEquals("staging", stage.getAsJsonObject("project").get("target").getAsString());
            failed(web.publish(plan), "PREVIEW_REQUIRED");
            assertFalse(Files.exists(dir.resolve("staging/test/manifest.json")));
            assertFalse(Files.exists(dir.resolve("staging/main/manifest.json")));
            var built = web.act("build", selection(stage));
            assertEquals(revision, built.getAsJsonObject("candidate").get("revision").getAsString());
            var stagingPlan = web.act("preview");
            assertEquals(revision, stagingPlan.getAsJsonObject("plan").get("revision").getAsString());

            // 独立工作目录与本项目共用测试密钥、输入和存储，模拟另一名发布人。
            Path other = Files.createDirectory(dir.resolve("other")).resolve("publisher.toml");
            Files.writeString(other, toml.replace("./keys/", "../keys/").replace("'keys/", "'../keys/")
                    .replace("./staging", "../staging").replace("./client", "../client"));
            cli("build", "--config", other.toString(), "--version", "2.2", "--no-external");
            cli("publish", "--config", other.toString());
            failed(web.publish(stagingPlan), "REVISION_CONFLICT");
            failed(web.act("preview", new JsonObject()), "REVISION_CONFLICT");
            var checked = web.act("status");
            assertEquals("REVISION_CONFLICT", checked.getAsJsonObject("releaseError").get("code").getAsString());
            var status = checked.getAsJsonObject("status");
            assertEquals("DIFFERENT", status.get("storageState").getAsString());
            assertEquals("2.2", status.get("storageVersion").getAsString());
            assertEquals(revision, status.get("storageRevision").getAsString());
            assertFalse(Files.exists(dir.resolve("staging/test")));
        }
    }

    /// 页面只能选择已经授权且通过验证的实例，首次接手同版也要确认，解绑不改动任何游戏文件。
    @Test
    void webAuthoringInstance() throws Exception {
        Path config = project(1, true);
        cli("build", "--config", config.toString(), "--no-external");
        cli("publish", "--config", config.toString());
        Path game = dir.resolve("private-game");
        Path root = game.resolve("versions/editor");
        Files.createDirectories(game.resolve("versions/player"));
        Files.createDirectories(root);
        try (var files = Files.walk(dir.resolve("client"))) {
            for (var file : files.skip(1).toList())
                Files.copy(file, root.resolve(dir.resolve("client").relativize(file)));
        }
        var state = PublisherFixture.editor(root, dir.resolve("staging/main"), dir.resolve("keys/public-key.pem"),
                "http://127.0.0.1:1/main/");
        try (var web = new Browser(dir, "--instance", game.toString())) {
            web.state();
            web.act("open");
            var fields = new JsonObject();
            fields.addProperty("id", root.toString());
            failed(web.act("bind-instance", fields), "INVALID_ARGUMENT");
            var choices = web.act("choose-instance").getAsJsonArray("instances");
            assertEquals(1, choices.size());
            assertFalse(choices.toString().contains("private-game"));
            fields.add("id", choices.get(0).getAsJsonObject().get("id"));
            var view = web.act("bind-instance", fields);
            assertFalse(view.has("error"), view::toString);
            assertTrue(view.getAsJsonObject("project").get("bound").getAsBoolean());
            assertEquals("UNTRACKED", view.getAsJsonObject("syncStatus").get("state").getAsString());
            var sync = web.act("sync").getAsJsonObject("sync");
            fields = new JsonObject();
            fields.add("plan", sync.get("plan"));
            fields.add("choices", new JsonObject());
            var synced = web.act("apply-sync", fields);
            assertEquals("CURRENT", synced.getAsJsonObject("syncStatus").get("state").getAsString(), synced::toString);
            assertTrue(synced.has("scan"));
            Files.delete(state.resolve("authoring.json"));
            assertTrue(web.act("open").getAsJsonObject("project").has("instanceError"));
            assertFalse(web.act("unbind-instance").getAsJsonObject("project").get("bound").getAsBoolean());
            assertTrue(Files.exists(root.resolve("modpack.cfg")));
        }
    }

    /// 比较和确认时都返回可定位的重复模组，移走副本后可重新检查，不复用上一次计划。
    @Test
    void syncModConflict() throws Exception {
        Path config = project(1, true);
        cli("build", "--config", config.toString(), "--no-external");
        cli("publish", "--config", config.toString());
        Path original = dir.resolve("client/mods/test.jar");
        Path copy = original.resolveSibling("旧版.jar");
        try (var web = new Browser(dir)) {
            web.state();
            web.act("open");
            var plan = web.act("sync").getAsJsonObject("sync");
            var fields = new JsonObject();
            fields.add("plan", plan.get("plan"));
            fields.add("choices", new JsonObject());
            Files.copy(original, copy);
            var rejected = web.act("apply-sync", fields);
            failed(rejected, "SYNC_MOD_CONFLICT");
            assertFalse(rejected.has("sync"));
            assertEquals("review", rejected.get("page").getAsString());
            var checked = web.act("sync", new JsonObject());
            failed(checked, "SYNC_MOD_CONFLICT");
            var error = checked.getAsJsonObject("error");
            assertEquals(error, rejected.getAsJsonObject("error"));
            assertEquals(JsonParser.parseString("""
                    [{"modIds":["example_optional"],"overlap":false,
                      "local":["mods/test.jar","mods/旧版.jar"],"remote":["mods/test.jar"],"base":["mods/test.jar"]}]
                    """), error.get("modConflicts"));
            // 无桌面时保留原列表。移动其中一份后，仅对应编号应报告文件已移走。
            var reveal = new JsonObject();
            reveal.addProperty("id", "0:1");
            var unavailable = web.act("reveal-mod", reveal).getAsJsonObject("error");
            assertEquals(error.get("modConflicts"), unavailable.get("modConflicts"));
            assertTrue(unavailable.get("revealMessage").getAsString().contains("文件管理器"));
            assertEquals(-1, Files.mismatch(original, copy));
            Files.move(copy, dir.resolve("backup.jar"));
            var missing = web.act("reveal-mod", reveal).getAsJsonObject("error");
            assertEquals(error.get("modConflicts"), missing.get("modConflicts"));
            assertTrue(missing.get("revealMessage").getAsString().contains("移走"));
            reveal.addProperty("id", "0:0");
            assertEquals(unavailable, web.act("reveal-mod", reveal).getAsJsonObject("error"));
            assertTrue(web.act("sync").has("sync"));
            failed(web.act("reveal-mod", reveal), "INVALID_ARGUMENT");
        }
    }

    /// 只接受本次比较的本地文件编号，拒绝页面路径、越界编号和变更后的项目。
    @Test
    void revealOnlyCurrentConflict() throws Exception {
        Path config = project(1, true);
        cli("build", "--config", config.toString(), "--no-external");
        cli("publish", "--config", config.toString());
        Files.copy(dir.resolve("client/mods/test.jar"), dir.resolve("client/mods/old.jar"));
        try (var web = new Browser(dir)) {
            web.state();
            web.act("open");
            var request = new JsonObject();
            for (String id : List.of("0:2", "1:0", "mods/test.jar")) {
                failed(web.act("sync", new JsonObject()), "SYNC_MOD_CONFLICT");
                request.addProperty("id", id);
                failed(web.act("reveal-mod", request), "INVALID_ARGUMENT");
            }
            failed(web.act("sync", new JsonObject()), "SYNC_MOD_CONFLICT");
            request.addProperty("id", "0:0");
            request.addProperty("path", "mods/test.jar");
            failed(web.act("reveal-mod", request), "INVALID_ARGUMENT");
            failed(web.act("sync", new JsonObject()), "SYNC_MOD_CONFLICT");
            request.remove("path");
            Files.writeString(config, Files.readString(config).replace("21.1.233", "21.1.234"));
            failed(web.act("reveal-mod", request), "PROJECT_CHANGED");
        }
    }

    /// 两名成员共用站点。网页查看差异、选择冲突、恢复备份，旧计划不能重放。
    @Test
    void syncTeamChanges() throws Exception {
        Path config = project(1, true);
        cli("build", "--config", config.toString(), "--no-external");
        cli("publish", "--config", config.toString());
        Path team = Files.createDirectory(dir.resolve("other"));
        for (String folder : List.of("mods", "kubejs", "config"))
            Files.createDirectories(team.resolve("client").resolve(folder));
        Path other = team.resolve("publisher.toml");
        Files.writeString(other, Files.readString(config).replace("./keys/", "../keys/").replace("'keys/", "'../keys/")
                .replace("./staging", "../staging"));
        var base = cli("sync", "--config", other.toString()).getAsJsonObject("data");
        cli("sync", "--config", other.toString(), "--apply", "--plan", base.get("plan").getAsString());
        String theirs = "lake = 2\nenabled = false\nlimit = 10\nnote = 'team-only-text'";
        Files.writeString(team.resolve("client/config/lake.toml"), theirs);
        Files.delete(team.resolve("client/config/other.toml"));
        cli("build", "--config", other.toString(), "--version", "1.0.1", "--no-external");
        cli("publish", "--config", other.toString());
        Path local = dir.resolve("client/config/lake.toml");
        String mine = "lake = 3\nenabled = true\nlimit = 20\nnote = 'local-only-text'";
        Files.writeString(local, mine);
        try (var web = new Browser(dir)) {
            web.state();
            var opened = web.act("open");
            assertEquals("UPDATE", opened.getAsJsonObject("syncStatus").get("state").getAsString());
            var view = web.act("sync");
            assertEquals("sync", view.get("page").getAsString());
            var plan = view.getAsJsonObject("sync");
            assertEquals(1, plan.get("conflicts").getAsInt());
            assertFalse(plan.toString().contains("lake =") || plan.toString().contains("http:"));
            var fields = new JsonObject();
            fields.add("plan", plan.get("plan"));
            fields.addProperty("index", "2");
            failed(web.act("sync-detail", fields), "SYNC_DETAIL");
            fields.addProperty("index", "1");
            var compared = web.act("sync-detail", fields).getAsJsonObject("sync");
            var values = compared.getAsJsonArray("entries").get(0).getAsJsonObject().getAsJsonArray("differences");
            assertEquals(2, values.size());
            assertEquals("enabled", values.get(0).getAsJsonObject().get("key").getAsString());
            assertFalse(compared.toString().contains("-only-text"));
            fields.remove("index");
            fields.add("choices", new JsonObject());
            failed(web.act("apply-sync", fields), "SYNC_CONFLICT");
            fields.getAsJsonObject("choices").addProperty("1", "remote");
            var synced = web.act("apply-sync", fields);
            assertFalse(synced.has("error"), () -> String.valueOf(synced.get("error")));
            assertEquals("review", synced.get("page").getAsString());
            assertTrue(synced.has("scan"));
            assertEquals(theirs, Files.readString(local));
            assertTrue(Files.notExists(local.resolveSibling("other.toml")));
            assertEquals("backup", Files.readString(local.resolveSibling("skip.bak")));
            failed(web.act("apply-sync", fields), "SYNC_CHANGED");
            var undo = new JsonObject();
            undo.add("backup", synced.getAsJsonObject("syncStatus").get("backup"));
            Files.move(dir.resolve("staging/main/manifest.json.sig"), dir.resolve("saved.sig"));
            var unavailable = web.act("open").getAsJsonObject("syncStatus");
            assertEquals("UNAVAILABLE", unavailable.get("state").getAsString());
            assertEquals(undo.get("backup"), unavailable.get("backup"));
            var restored = web.act("restore-sync", undo);
            assertFalse(restored.has("error"), () -> String.valueOf(restored.get("error")));
            assertEquals(mine, Files.readString(local));
            assertEquals("another = true", Files.readString(local.resolveSibling("other.toml")));
        }
    }

    /// 复用未发布的相同签名包时，仍须记住最后一次扫描明确未勾选的文件。
    @Test
    void syncReusedDraftKeepsLatestSelection() throws Exception {
        Path config = project(1, true);
        try (var web = new Browser(dir)) {
            web.state();
            var first = web.act("build", selection(web.act("open"))).getAsJsonObject("candidate");
            Files.writeString(dir.resolve("client/config/later.toml"), "later = true");
            web.act("open");
            var reused = web.act("build", selection(web.act("scan"))).getAsJsonObject("candidate");
            assertEquals(first.get("manifestSha256"), reused.get("manifestSha256"));
            assertFalse(web.publish(web.act("preview")).has("error"));
        }
        cli("build", "--config", config.toString(), "--no-external", "--version", "2.2");
        assertFalse(Files.readString(dir.resolve("dist/staging/manifest.json")).contains("config/later.toml"));
        assertTrue(Files.exists(dir.resolve("client/config/later.toml")));
    }

    /// 网页中未勾选的文件不能在交替发布时意外进入 CLI 产物。接收方也应沿用实际签名的模组策略。
    @Test
    void syncPreviouslyOmitted() throws Exception {
        Path config = project(1, true);
        try (var web = new Browser(dir)) {
            web.state();
            web.act("build", selection(web.act("open")));
            assertFalse(web.publish(web.act("preview")).has("error"));
            Path team = Files.createDirectory(dir.resolve("other"));
            Path other = team.resolve("publisher.toml");
            Files.writeString(other, Files.readString(config).replace("./keys/", "../keys/").replace("'keys/", "'../keys/")
                    .replace("./staging", "../staging"));
            var first = cli("sync", "--config", other.toString()).getAsJsonObject("data");
            cli("sync", "--config", other.toString(), "--apply", "--plan", first.get("plan").getAsString());
            Files.writeString(team.resolve("client/config/other.toml"), "another = false");
            cli("build", "--config", other.toString(), "--version", "2.2", "--no-external");
            cli("publish", "--config", other.toString());
            var plan = web.act("sync").getAsJsonObject("sync");
            assertEquals(1, plan.get("conflicts").getAsInt());
            var entry = plan.getAsJsonArray("entries").get(0).getAsJsonObject();
            assertEquals("config/other.toml", entry.get("path").getAsString());
            assertTrue(entry.has("localOmitted") && entry.get("localOmitted").getAsBoolean());
            var fields = new JsonObject();
            fields.add("plan", plan.get("plan"));
            var choices = new JsonObject();
            choices.addProperty("1", "local");
            fields.add("choices", choices);
            var synced = web.act("apply-sync", fields);
            var files = synced.getAsJsonObject("scan").getAsJsonArray("files");
            assertTrue(files.get(index(synced, "config/other.toml")).getAsJsonObject().get("omitted").getAsBoolean());
            assertTrue(files.get(index(synced, "mods/test.jar")).getAsJsonObject().get("required").getAsBoolean());
            cli("build", "--config", config.toString(), "--no-external", "--version", "2.3");
            String candidate = Files.readString(dir.resolve("dist/staging/manifest.json"));
            assertFalse(candidate.contains("config/other.toml"));
            assertEquals("another = true", Files.readString(dir.resolve("client/config/other.toml")));
        }
    }

    /// 在旧网页仍保留勾选时，终端合入了同名但更高序号的新版。旧勾选不能遗漏新加入的文件。
    @Test
    void syncFromTerminalInvalidatesOpenSelection() throws Exception {
        Path config = project(1, true);
        cli("build", "--config", config.toString(), "--no-external");
        cli("publish", "--config", config.toString());
        try (var web = new Browser(dir)) {
            web.state();
            web.act("open");
            var old = selection(web.act("scan"));
            Path team = Files.createDirectory(dir.resolve("team"));
            Path other = team.resolve("publisher.toml");
            Files.writeString(other, Files.readString(config).replace("./keys/", "../keys/").replace("'keys/", "'../keys/")
                    .replace("./staging", "../staging"));
            var baseline = cli("sync", "--config", other.toString()).getAsJsonObject("data");
            cli("sync", "--config", other.toString(), "--apply", "--plan", baseline.get("plan").getAsString());
            Files.writeString(team.resolve("client/config/new.toml"), "enabled = true");
            cli("build", "--config", other.toString(), "--no-external");
            cli("publish", "--config", other.toString());
            var update = cli("sync", "--config", config.toString()).getAsJsonObject("data");
            assertEquals(update.get("baseVersion"), update.get("remoteVersion"));
            cli("sync", "--config", config.toString(), "--apply", "--plan", update.get("plan").getAsString());
            failed(web.act("build", old), "PROJECT_CHANGED");
            assertTrue(Files.exists(dir.resolve("client/config/new.toml")));
        }
    }

    /// 公开验证失败不会误报成功。重启到仅有公钥的项目后，使用原候选恢复，不提高序号。
    @Test
    void publicRecovery() throws Exception {
        var serving = new AtomicBoolean();
        var publicSite = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        publicSite.createContext("/main/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if (!serving.get() || !path.matches("/main/(manifest\\.json(\\.sig)?|files/sha256/[a-f0-9]{2}/[a-f0-9]{64})")) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                Path file = dir.resolve("staging").resolve(path.substring(1));
                exchange.sendResponseHeaders(200, Files.size(file));
                Files.copy(file, exchange.getResponseBody());
            }
        });
        publicSite.start();
        try {
            Path config = project(publicSite.getAddress().getPort(), false);
            try (var web = new Browser(dir)) {
                var built = web.act("build", selection(web.act("open")));
                assertFalse(built.has("error"));
                var first = web.publish(web.act("preview")).getAsJsonObject("result");
                assertEquals("STORED", first.get("state").getAsString());
                assertTrue(first.get("publicPending").getAsBoolean());
                var status = web.act("status").getAsJsonObject("status");
                assertEquals("SYNCED", status.get("storageState").getAsString());
                assertEquals("UNAVAILABLE", status.get("publicState").getAsString());
            }
            Files.writeString(config, Files.readString(config).replace("private_key_file =", "# private_key_file ="));
            Files.move(dir.resolve("client"), dir.resolve("saved-input"));
            Files.move(dir.resolve("keys/private-key.pem"), dir.resolve("saved-key"));
            serving.set(true);
            try (var web = new Browser(dir)) {
                assertFalse(web.act("open").getAsJsonObject("project").get("canBuild").getAsBoolean());
                web.act("candidate");
                var dry = web.act("preview");
                assertTrue(dry.getAsJsonObject("plan").get("metadataUnchanged").getAsBoolean());
                assertEquals(0, dry.getAsJsonObject("plan").get("uploadObjects").getAsInt());
                var published = web.publish(dry).getAsJsonObject("result");
                assertEquals("PUBLISHED", published.get("state").getAsString());
                assertEquals("1", published.get("revision").getAsString());
                assertEquals("SYNCED", web.act("status").getAsJsonObject("status").get("publicState").getAsString());
                assertEquals(2, web.act("verify").get("verified").getAsInt());
            }
        } finally {
            publicSite.stop(0);
        }
    }
}
