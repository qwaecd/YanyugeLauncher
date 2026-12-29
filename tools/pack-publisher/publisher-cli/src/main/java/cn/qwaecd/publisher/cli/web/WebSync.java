package cn.qwaecd.publisher.cli.web;

import cn.qwaecd.publisher.cli.project.ReleaseTarget;
import cn.qwaecd.publisher.cli.project.ScanInputs;
import cn.qwaecd.publisher.cli.project.SyncRequest;
import cn.qwaecd.publisher.core.RemoteFailure;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;
import cn.qwaecd.publisher.core.sync.ProjectSync;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// 在服务端绑定本次同步计划和最近可恢复的备份。请求只能引用已签发的编号。
@NotNullByDefault
final class WebSync {
    /// 命令行确定的网络设置。
    private final @Nullable InetSocketAddress proxy;
    /// 当前目标最近一次比较返回的计划摘要。
    private @Nullable String plan;
    /// 仅接受当前目标的备份编号。
    private @Nullable String backup;
    /// 打开项目时读到的同步状态。
    private @Nullable String state;

    /// 每个 Web 会话独立使用。
    WebSync(@Nullable InetSocketAddress proxy) {
        this.proxy = proxy;
    }

    /// 目标或输入已改变，不允许使用上一项目的计划和备份。
    void reset() {
        state = null;
        plan = null;
        backup = null;
    }

    /// 取消比较时保留当前项目备份的恢复入口。
    void cancel() {
        plan = null;
    }

    /// 组包实例须先确认本机基线与团队一致，普通项目也不能跳过首次接手。
    boolean canScan(boolean editing) {
        return (!editing || "CURRENT".equals(state)) && !"UNTRACKED".equals(state);
    }

    /// 只从服务结果接收编号，不从可变页面模型读回。
    private JsonObject remember(JsonObject result) {
        state = result.get("state").getAsString();
        backup = result.has("backup") ? result.get("backup").getAsString() : null;
        plan = result.has("plan") ? result.get("plan").getAsString() : null;
        return result;
    }

    /// 无法连接站点时仍允许检查本机备份。
    @Nullable JsonObject summary(Path file, WebProject project, WebProgress progress)
            throws IOException, InterruptedException {
        try {
            return remember(sync(file, project, SyncRequest.SUMMARY, progress));
        } catch (VersionConflict e) {
            if ("TRANSACTION_PENDING".equals(e.getMessage()))
                return null;
            return unavailable(file, project, Objects.requireNonNull(e.getMessage()).startsWith("SYNC_") ? SyncRequest.message(e)
                        : "团队发布记录与项目不符，请检查更新并核对订阅目标。");
        } catch (ReleaseTarget.Failure | RemoteFailure.Unavailable e) {
            return unavailable(file, project, "暂时无法检查团队版本。请检查存储连接，发布前重新确认。");
        } catch (GeneralSecurityException e) {
            return unavailable(file, project, "团队版本未通过签名校验。请核对订阅地址与可信公钥。");
        }
    }

    /// 保留离线可用的项目详情，明确区分未检查和已经是最新。
    private JsonObject unavailable(Path file, WebProject project, String message) {
        var status = new Gson().toJsonTree(Map.of("state", "UNAVAILABLE", "message", message)).getAsJsonObject();
        try {
            var local = ProjectSync.local(file.resolveSibling(".publisher"), project.target.url, project.input);
            if (local.has("backup"))
                status.add("backup", local.get("backup"));
        } catch (IOException | GeneralSecurityException e) {
            status.addProperty("message", "无法核对本机备份。请保留整个项目，检查工作目录与权限。");
        }
        return remember(status);
    }

    /// 发布目标和输入由当前配置决定，页面没有文件路径参数。
    private JsonObject sync(Path file, WebProject project, SyncRequest request, WebProgress progress)
            throws IOException, GeneralSecurityException, InterruptedException {
        String phase = request.backup() != null ? "restore-sync" : request.detail() != null ? "sync-detail"
                : request.plan() != null ? "apply-sync" : "sync";
        progress.update(phase, "", 0, 0);
        var input = new ScanInputs(file, project.config).request();
        return project.target.sync(project.connections, input, project.target.options(proxy),
                path -> progress.update(phase, path, 0, 0), request);
    }

    /// 获取新计划，旧计划立即失效。
    JsonObject inspect(Path file, WebProject project, WebProgress progress)
            throws IOException, GeneralSecurityException, InterruptedException {
        cancel();
        return remember(sync(file, project, SyncRequest.INSPECT, progress));
    }

    /// 仅允许操作最近一次比较返回的计划。
    private String currentPlan(JsonObject request) throws WebProblem {
        String token = WebProblem.text(request, "plan");
        if (!token.equals(plan))
            throw new WebProblem("SYNC_CHANGED", SyncRequest.message("SYNC_CHANGED"));
        return token;
    }

    /// 将服务端确认的配置差异与对应行一起交给显示层。
    @NotNullByDefault
    record Comparison(int index, JsonElement differences) {
    }

    /// 只读比较单个文件，不接受任意本机路径。
    Comparison compare(Path file, WebProject project, JsonObject request, WebProgress progress)
            throws IOException, GeneralSecurityException, InterruptedException {
        String plan = currentPlan(request);
        String number = WebProblem.text(request, "index");
        if (!number.matches("[1-9][0-9]{0,8}"))
            throw WebProblem.invalid();
        int index = Integer.parseInt(number);
        var compared = sync(file, project, new SyncRequest(false, plan, Map.of(), null, index), progress);
        return new Comparison(index, compared.get("differences"));
    }

    /// 应用前由核心重算计划，恢复前再次核验本机记录。
    String change(Path file, WebProject project, boolean restore, JsonObject request, WebProgress progress)
            throws IOException, GeneralSecurityException, InterruptedException {
        SyncRequest operation;
        if (restore) {
            String backup = WebProblem.text(request, "backup");
            if (!backup.equals(this.backup))
                throw new WebProblem("SYNC_BACKUP_CHANGED", SyncRequest.message("SYNC_BACKUP_CHANGED"));
            operation = new SyncRequest(false, null, Map.of(), backup, null);
        } else {
            String plan = currentPlan(request);
            if (!request.has("choices") || !request.get("choices").isJsonObject())
                throw WebProblem.invalid();
            var choices = new HashMap<Integer, String>();
            var submitted = request.getAsJsonObject("choices");
            for (String key : submitted.keySet()) {
                String choice = WebProblem.text(submitted, key);
                if (!key.matches("[1-9][0-9]{0,8}") || !Set.of("local", "remote").contains(choice))
                    throw WebProblem.invalid();
                choices.put(Integer.parseInt(key), choice);
            }
            operation = new SyncRequest(false, plan, choices, null, null);
        }
        var result = sync(file, project, operation, progress);
        reset();
        return restore ? "已恢复同步前的工作文件。团队发布的版本保持不变。"
                : "已同步到团队版本 " + result.get("remoteVersion").getAsString()
                + (project.canBuild() ? "。请核对文件并填写下一版的版本名称。" : "。本机可以核对文件，打包需要签名权限。");
    }
}
