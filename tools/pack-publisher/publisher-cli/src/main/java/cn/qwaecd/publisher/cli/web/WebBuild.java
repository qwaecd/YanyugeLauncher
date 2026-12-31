package cn.qwaecd.publisher.cli.web;

import cn.qwaecd.publisher.cli.project.ScanCommand;
import cn.qwaecd.publisher.cli.project.ScanInputs;
import cn.qwaecd.publisher.cli.project.ScanReport;
import cn.qwaecd.publisher.core.SnapshotChecks;
import cn.qwaecd.publisher.core.scan.PackScanner;
import cn.qwaecd.publisher.core.scan.ScanResult;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/// 本机扫描和签名构建操作。持锁复核以服务器保存的扫描结果和原始候选摘要为准。
@NotNullByDefault
final class WebBuild {
    /// 浏览器只能按索引选择本次文件。
    private @Nullable ScanResult scanned;
    /// 与原始整表索引配对，防止重扫后相同序号指向其他文件。
    private @Nullable String scanId;
    /// 打包前核对输出是否已被其他进程替换。
    private @Nullable String outputDigest;

    /// 项目更换或重新扫描后废弃旧的索引。
    void reset() {
        scanned = null;
        scanId = null;
        outputDigest = null;
    }

    /// 进入本项目其他页面后仍可返回已扫描的文件。
    boolean ready() {
        return scanned != null;
    }

    /// 读取候选后使用刚刚验证的摘要作为下次构建的替换条件。
    void reviewed(String digest) {
        outputDigest = digest;
    }

    /// 发布已有包时不要求私钥。扫描和构建须有声明的签名设置以保护相应路径。
    private ScanInputs source(Path file, WebProject project) throws WebProblem {
        if (!project.canBuild())
            throw new WebProblem("NO_SIGNING", "本项目只配置了验签公钥，可使用已签名的候选包。");
        var config = project.config.deepCopy();
        project.connections.settings.selectFiles(file, config, true);
        return new ScanInputs(file, config);
    }

    /// 不接受页面提交的路径。
    void folder(Path file, WebProject project) throws IOException, InterruptedException {
        WebDesktop.openInput(source(file, project).request().root());
    }

    /// 只接受当前扫描的编号和整表索引。定位不触发重扫，也不提交打包选择。
    void reveal(Path file, WebProject project, JsonObject request, JsonObject view) throws WebProblem {
        @Nullable var value = request.get("index");
        if (scanned == null || request.size() != 2 || !WebProblem.text(request, "scanId").equals(scanId)
                || value == null || !value.toString().matches("0|[1-9][0-9]{0,8}"))
            throw WebProblem.invalid();
        int index = value.getAsInt();
        if (index >= scanned.files().size())
            throw WebProblem.invalid();
        var entry = scanned.files().get(index);
        if (!project.canReveal(entry))
            throw WebProblem.invalid();
        var input = source(file, project).request();
        @Nullable String message = WebDesktop.reveal(input, entry.path(), entry.reason().equals("EXCLUDED"));
        view.remove("reveal");
        if (message != null) {
            var feedback = new JsonObject();
            feedback.addProperty("index", index);
            feedback.addProperty("message", message);
            view.add("reveal", feedback);
        }
    }

    /// 以本次扫描前核对过的产物为准。
    boolean hasOutput() {
        return outputDigest != null;
    }

    /// 只返回可展示的文件和诊断。
    JsonObject scan(Path file, WebProject project, WebProgress progress)
            throws IOException, GeneralSecurityException {
        outputDigest = SnapshotChecks.localDigest(project.target.output);
        progress.update("scan", "", 0, 0);
        ScanResult result = PackScanner.scan(source(file, project).request(), path -> progress.update("scan", path, 0, 0));
        scanned = result;
        var json = new Gson();
        var data = new JsonObject();
        scanId = UUID.randomUUID().toString();
        data.addProperty("id", scanId);
        data.add("files", project.entries(result));
        data.add("warnings", json.toJsonTree(result.warnings().stream().map(ScanReport::message).toList()));
        data.add("errors", json.toJsonTree(result.errors().stream().map(ScanReport::message).toList()));
        return data;
    }

    /// 构建后仍须由候选检查复验磁盘上的实际输出。
    JsonObject build(Path file, WebProject project, @Nullable InetSocketAddress proxy, JsonObject request,
                     WebProgress progress, List<String> warnings)
            throws IOException, GeneralSecurityException, InterruptedException {
        if (scanned == null || !project.canBuild())
            throw new WebProblem("SCAN_REQUIRED", "请先扫描游戏文件，再选择打包内容。");
        var choice = new WebSelection(request, scanned, project, outputDigest, progress);
        var command = new ScanCommand(file, project.config, true, choice.flags, proxy, project.connections.settings,
                new ScanInputs(file, project.config));
        var errors = new ArrayList<String>();
        @Nullable var built = command.run(choice, warnings, errors, false, false);
        if (built == null)
            throw new WebProblem("WORK_LOCKED", "项目正在执行其他任务，稍后再试。");
        if (!errors.isEmpty())
            throw new WebProblem("SCAN_FAILED", String.join("\n", errors));
        return built;
    }
}
