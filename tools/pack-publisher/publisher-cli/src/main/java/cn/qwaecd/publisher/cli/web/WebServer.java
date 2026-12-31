package cn.qwaecd.publisher.cli.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;

/// 一个进程持有一个本地工作会话，只提供内置资源和显式的发布操作，不解析命令串或浏览磁盘。
@NotNullByDefault
public final class WebServer implements AutoCloseable {
    /// 终端只传入启动参数，进程内的会话与服务器一起释放。
    public static void serve(java.util.Map<String, String> flags, @Nullable InetSocketAddress proxy, PrintWriter out)
            throws IOException, InterruptedException {
        try (var server = new WebServer(new WebFlow(flags, proxy))) {
            server.serve(out, flags.containsKey("--no-open"));
        }
    }

    /// JSON 请求只包含选项、扫描结果索引、版本及更新说明，项目文件不经 HTTP 传递。
    private static final int MAX_BODY = 8 * 1024 * 1024;
    /// 不接受宽松 JSON 语法，操作参数还由工作流逐项检查。
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    /// 固定操作名，未列出的 URL 不会传递给任务执行器。
    private static final @Unmodifiable Set<String> ACTIONS = Set.of("choose-project", "choose-archive", "import",
            "choose-output", "choose-instance", "bind-instance", "unbind-instance", "open", "home", "review", "built",
            "scan", "folder", "reveal-mod", "reveal-file", "build", "candidate", "preview", "publish",
            "status", "verify", "sync", "sync-detail", "apply-sync", "cancel-sync", "restore-sync", "cancel-picker", "stop");
    /// 浏览器和请求处理线程都不能直接访问项目状态。
    private final WebFlow flow;
    /// 严格限定 IPv4 回环地址和系统分配的端口。
    private final HttpServer server;
    /// 浏览器请求线程与可能长时间占用的构建、发布线程分离。
    private final ExecutorService http = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32), new ThreadPoolExecutor.AbortPolicy());
    /// 只有一个任务持有可变的项目及预演上下文，忙时不排队。
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    /// 正常退出信号。关闭浏览器不会中断执行中的任务。
    private final CountDownLatch stopped = new CountDownLatch(1);
    /// 当前服务的精确主机和端口。
    private final String authority;
    /// 浏览器写请求必须来自本次绑定的源。
    private final String origin;
    /// 只在本次启动期间有效，不放入请求 URL、Cookie、日志或结果。
    private final String pairing = UUID.randomUUID().toString();
    /// 用于拒绝旧页面、重复确认和并发提交。
    private long revision;
    /// 已序列化的脱敏结果。长任务执行期间只提供进度。
    private String snapshot;
    /// 最近一次真实阶段及可用的进度计数。
    private @Nullable Progress progress;

    /// 计数没有可靠分母时 total 为零。
    @NotNullByDefault
    private record Progress(String phase, String detail, int completed, int total) {
    }

    /// 绑定前完成本地入口识别，服务不接受外部主机或端口参数。
    WebServer(WebFlow flow) throws IOException {
        this.flow = flow;
        snapshot = flow.view().toString();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        authority = "127.0.0.1:" + server.getAddress().getPort();
        origin = "http://" + authority;
        server.createContext("/", this::handle);
        server.setExecutor(http);
    }

    /// 浏览器不会向服务发送片段。允许在交互终端重开关闭的页面，自动打开成功时不向重定向输出附加配对码。
    void serve(PrintWriter out, boolean manual) throws InterruptedException {
        server.start();
        out.println("整合包发布工具 " + origin + "/");
        if (manual || !WebDesktop.browse(URI.create(origin + "/#" + pairing)) || System.console() != null)
            out.println("本机配对码 " + pairing);
        out.println("请保留终端，不要转发配对码。可在页面中退出，或按 Ctrl+C 停止服务。");
        out.flush();
        stopped.await();
    }

    /// 每个授权字段只能出现一次，避免不同 HTTP 解析器对重复值解释不一致。
    private static boolean header(Headers headers, String name, String expected) {
        @Nullable var values = headers.get(name);
        return values != null && values.size() == 1
                && MessageDigest.isEqual(expected.getBytes(UTF_8), values.get(0).getBytes(UTF_8));
    }

    /// 校验精确主机和来源，不开启 CORS。所有业务请求都必须由已配对页面携带自定义请求头。
    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var response = exchange.getResponseHeaders();
            response.set("Cache-Control", "no-store");
            response.set("Referrer-Policy", "no-referrer");
            response.set("X-Content-Type-Options", "nosniff");
            response.set("X-Frame-Options", "DENY");
            response.set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; "
                    + "img-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
            var headers = exchange.getRequestHeaders();
            var uri = exchange.getRequestURI();
            @Nullable var path = uri.getRawPath();
            boolean get = exchange.getRequestMethod().equals("GET");
            if (!header(headers, "Host", authority) || uri.isAbsolute() || uri.getRawAuthority() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null || path == null) {
                reject(exchange, 403);
            } else if (!path.startsWith("/api/")) {
                if (get)
                    resource(exchange, path);
                else
                    reject(exchange, 405);
            } else if (!header(headers, "X-Publisher-Session", pairing)
                    || ((!get || headers.containsKey("Origin")) && !header(headers, "Origin", origin))) {
                reject(exchange, 403);
            } else if (get && path.equals("/api/state")) {
                json(exchange, 200, state());
            } else if (exchange.getRequestMethod().equals("POST") && ACTIONS.contains(path.substring(5))) {
                submit(exchange, path.substring(5));
            } else {
                reject(exchange, 404);
            }
        }
    }

    /// 拒绝时请求体可能尚在发送。由 JDK 有界丢弃剩余内容，明确告知客户端不要为下一次提交复用此连接。
    private static void reject(HttpExchange exchange, int status) throws IOException {
        exchange.getResponseHeaders().set("Connection", "close");
        exchange.getRequestBody().close();
        exchange.sendResponseHeaders(status, -1);
    }

    /// 固定入口和 Vite 构建文件。路径不解码、不拼接文件系统目录，拒绝嵌套和父级访问。
    private static void resource(HttpExchange exchange, String path) throws IOException {
        String name = path.equals("/") ? "/index.html" : path;
        String mime;
        if (name.equals("/index.html"))
            mime = "text/html; charset=utf-8";
        else if (Set.of("/yanyuge-horizontal.svg", "/curious-fox.svg", "/yanyuge-mark.svg").contains(name))
            mime = "image/svg+xml";
        else if (name.equals("/lake.webp"))
            mime = "image/webp";
        else if (name.matches("/assets/[a-zA-Z0-9_-]+\\.(js|css)"))
            mime = name.endsWith(".js") ? "text/javascript; charset=utf-8" : "text/css; charset=utf-8";
        else {
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        try (@Nullable var stream = WebServer.class.getResourceAsStream("/webui" + name)) {
            if (stream == null) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", mime);
            exchange.sendResponseHeaders(200, 0);
            stream.transferTo(exchange.getResponseBody());
        }
    }

    /// 请求体只在内存中解析。失败不向浏览器或终端回显输入、解析器异常或秘密。
    private void submit(HttpExchange exchange, String action) throws IOException {
        if (!header(exchange.getRequestHeaders(), "Content-Type", "application/json")) {
            reject(exchange, 415);
            return;
        }
        byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        try {
            if (body.length > MAX_BODY) {
                reject(exchange, 413);
                return;
            }
            @Nullable JsonObject request = JSON.fromJson(UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString(), JsonObject.class);
            if (request == null || !request.has("revision")) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            int status = start(action, request);
            try {
                json(exchange, status, "{}");
            } finally {
                if (status == 202 && action.equals("stop"))
                    stopped.countDown();
            }
        } catch (JsonParseException | CharacterCodingException | IllegalArgumentException e) {
            exchange.sendResponseHeaders(400, -1);
        } finally {
            Arrays.fill(body, (byte) 0);
        }
    }

    /// 接受任务时即消耗版本号。旧标签页和网络重放都不能再次触发同一动作。
    private synchronized int start(String action, JsonObject request) {
        if (!Long.toString(revision).equals(request.remove("revision").toString()))
            return 409;
        if (action.equals("cancel-picker")) {
            if (progress == null || !flow.cancelPicker())
                return 409;
            revision++;
            return 202;
        }
        if (progress != null)
            return 409;
        revision++;
        progress = new Progress(action, "", 0, 0);
        if (!action.equals("stop"))
            worker.execute(() -> execute(action, request));
        return 202;
    }

    /// 完成后一次替换可读快照，避免页面读到一半更新的文件列表或确认信息。
    private void execute(String action, JsonObject request) {
        flow.perform(action, request, this::progress);
        String completed = flow.view().toString();
        synchronized (this) {
            snapshot = completed;
            progress = null;
        }
    }

    /// 工作线程只汇报安全的阶段、相对文件名和计数。
    private synchronized void progress(String phase, String detail, int completed, int total) {
        progress = new Progress(phase, detail, completed, total);
    }

    /// 不对长任务等待，不在轮询中重复发送文件清单。
    private synchronized String state() {
        String prefix = "{\"revision\":" + revision;
        if (progress == null)
            return prefix + ",\"view\":" + snapshot + "}";
        var task = JSON.toJsonTree(progress).getAsJsonObject();
        if (flow.choosing())
            task.addProperty("canCancel", true);
        return prefix + ",\"task\":" + task + "}";
    }

    /// 统一按 UTF-8 输出 JSON。
    private static void json(HttpExchange exchange, int status, String data) throws IOException {
        byte @Unmodifiable [] bytes = data.getBytes(UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    /// 关闭本次服务及其线程池。
    @Override
    public void close() {
        server.stop(1);
        worker.shutdownNow();
        http.shutdownNow();
    }
}
