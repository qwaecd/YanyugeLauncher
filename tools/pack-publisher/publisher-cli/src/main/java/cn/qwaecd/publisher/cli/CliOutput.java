package cn.qwaecd.publisher.cli;

import cn.qwaecd.publisher.cli.project.SyncReport;
import cn.qwaecd.publisher.cli.project.SyncRequest;
import cn.qwaecd.publisher.core.RemoteFailure;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// 每次调用独立的机器输出、中文诊断和退出码映射。
@NotNullByDefault
final class CliOutput {
    /// 业务结果保留失败时的空 data。
    private static final Gson JSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    /// 人类可读的配置及字段说明。
    static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /// 计时起点。
    private final long start = System.nanoTime();

    /// 正常输出。
    final PrintWriter out;

    /// 诊断输出。
    final PrintWriter err;

    /// 命令名仅来自已识别的命令。
    String command = "publisher";

    /// 参数解析失败时仍可请求机器输出。
    boolean json;

    /// 汇总本次配置警告。
    final List<String> warnings = new ArrayList<>();

    /// 构造可重定向的命令会话。
    CliOutput(PrintWriter out, PrintWriter err) {
        this.out = out;
        this.err = err;
    }

    /// 明确区分未完成事务和序号冲突。
    int conflict(cn.qwaecd.publisher.core.snapshot.VersionConflict e) {
        if ("TRANSACTION_PENDING".equals(e.getMessage()))
            return finish(11, "TRANSACTION_PENDING", null, List.of("存在未完成事务，不能替换候选"));
        String code = Objects.requireNonNull(e.getMessage());
        if (code.startsWith("SYNC_"))
            return finish(7, code, null, List.of(SyncRequest.message(e) + " 使用 sync 检查本机项目。"));
        if (code.equals("REVISION_CONFLICT"))
            return finish(7, code, null, List.of("序号已用或落后。请运行 sync 核对团队版本，合入更新后重新打包。"));
        return finish(7, java.util.Objects.requireNonNull(e.getMessage()), null, List.of("订阅身份、组件或已用序号冲突"));
    }

    /// 不回显未识别的参数及值。
    int invalid() {
        return finish(2, "INVALID_ARGUMENT", null, List.of("参数缺失、冲突或无法识别，请使用 --help"));
    }

    /// 无错误结果。
    int success(Object data) {
        return finish(0, "OK", data, List.of());
    }

    /// 所有正常和失败路径统一输出，诊断不会混入 stdout。
    int finish(int exit, String code, @Nullable Object data, List<String> messages) {
        return finish(exit, code, data, messages, null);
    }

    /// 保持既有退出码和错误类型，远端校验错误额外标明受影响的相对路径和原因。
    int finish(int exit, String code, @Nullable Object data, List<String> messages, @Nullable RemoteFailure failure) {
        warnings.forEach(w -> err.println("警告：" + w));
        messages.forEach(m -> err.println(code + "：" + m));
        boolean unchanged = data instanceof JsonObject obj && command.equals("build")
                && obj.has("unchanged") && obj.get("unchanged").getAsBoolean();
        if (json) {
            JsonObject result = new JsonObject();
            result.addProperty("schemaVersion", 1);
            result.addProperty("command", command);
            result.addProperty("success", exit == 0);
            result.addProperty("status", exit != 0 ? "FAILED" : unchanged ? "NO_CHANGES" : "SUCCESS");
            result.addProperty("exitCode", exit);
            result.addProperty("durationMs", (System.nanoTime() - start) / 1_000_000);
            result.add("data", JSON.toJsonTree(data));
            result.add("warnings", JSON.toJsonTree(warnings));
            result.add("errors", JSON.toJsonTree(messages.stream()
                    .map(m -> Map.of("code", code, "message", m, "retryable", exit == 10 || code.equals("STORAGE_IO"))).toList()));
            if (failure != null) {
                var error = result.getAsJsonArray("errors").get(0).getAsJsonObject();
                error.addProperty("path", failure.path());
                error.addProperty("reason", failure.reason());
            }
            out.println(JSON.toJson(result));
        } else if (command.equals("instance") && data instanceof JsonObject result) {
            if (result.has("name"))
                out.printf("组包实例 %s · 安装版本 %s · %s%n", result.get("name").getAsString(), result.get("version").getAsString(),
                        result.get("bound").getAsBoolean() ? "已绑定，请用 sync 核对团队版本" : "来自项目输入目录");
            else
                out.println("未绑定组包实例，使用项目原输入。");
        } else if (command.equals("sync") && data instanceof JsonObject result) {
            if (result.has("instance"))
                out.println("组包实例 " + result.getAsJsonObject("instance").get("name").getAsString());
            SyncReport.print(out, result);
        } else if (data != null) {
            if (unchanged)
                out.println("NO_CHANGES 业务内容无变化，已复用原签名快照。");
            out.println(command.equals("config validate") && data instanceof Map<?, ?> ? "配置校验通过" :
                    data instanceof String text ? text : PRETTY.toJson(data));
        }
        return exit;
    }
}
