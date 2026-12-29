package cn.qwaecd.publisher.cli;

import com.sun.net.httpserver.HttpServer;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/// 网络参数与回环代理错误诊断。
@NotNullByDefault
class NetworkCliTest extends PublisherFixture {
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
}
