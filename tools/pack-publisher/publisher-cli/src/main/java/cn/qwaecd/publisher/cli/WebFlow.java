package cn.qwaecd.publisher.cli;

import cn.qwaecd.publisher.core.AuthoringInstance;
import cn.qwaecd.publisher.core.HandoffArchive;
import cn.qwaecd.publisher.core.PackScanner;
import cn.qwaecd.publisher.core.ProjectSync;
import cn.qwaecd.publisher.core.Publication;
import cn.qwaecd.publisher.core.RemoteFailure;
import cn.qwaecd.publisher.core.ScanPaths;
import cn.qwaecd.publisher.core.ScanResult;
import cn.qwaecd.publisher.core.SnapshotChecks;
import cn.qwaecd.publisher.core.VersionConflict;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// 单工作线程的整合包向导。磁盘永远是产物和历史的依据，浏览器只持有检查结果和本次操作选项。
@NotNullByDefault
final class WebFlow {
    /// 轻量进度通知，无总量时只显示阶段及正在处理的相对路径。
    @NotNullByDefault
    @FunctionalInterface
    interface Progress {
        /// 不向监听方提供文件内容、密钥路径或连接参数。
        void update(String phase, String detail, int completed, int total);
    }

    /// 仅用于已筛选的视图、诊断与扫描记录。
    private static final Gson JSON = new Gson();
    /// 仅由启动命令设置的代理，不能由页面更改。
    private final @Nullable InetSocketAddress proxy;
    /// 启动时或桌面上选定的导入目标优先于交接包旁的默认 project 目录。
    private @Nullable Path importDirectory;
    /// 经终端或本机文件选择器授权的项目配置。
    private Path file;
    /// 尚未指定或手选配置时，允许重新发现工作目录内新导入的项目。
    private boolean discover;
    /// 经终端或本机文件选择器授权的交接包。
    private Path archive;
    /// 由启动者指定的游戏目录，可在无桌面的机器上代替原生选择器。
    private final @Nullable Path instanceDirectory;
    /// 仅允许绑定本次从授权目录中发现的实例。网页只收到随机编号。
    private final Map<String, Path> instances = new HashMap<>();
    /// 已打开的目标名。切换目标时重新加载全部与其相关的状态。
    private @Nullable String selected;
    /// 用于识别页面打开后发生的配置变化，存储凭据已由校验器分离。
    private @Nullable JsonObject opened;
    /// 打开时对应的工作副本。独立 CLI 同步后，即使配置文本没有修改也不能继续使用旧的文件选择。
    private @Nullable String openedReceipt;
    /// 最近一次成功读取的文件集合，禁止浏览器提供任意包含路径。
    private @Nullable ScanResult scanned;
    /// 扫描或验签时的目标清单。持锁复核后才能替换，避免覆盖其他入口刚构建的新结果。
    private @Nullable String outputDigest;
    /// 仅限内存中的一次性发布许可，实际执行时在工作锁内复核。
    private Publication.@Nullable Plan plan;
    /// 唯一可从请求线程取消的任务，仅在等待本机文件选择时可见。
    private volatile WebDesktop.@Nullable Picker picker;
    /// 只含可下发的页面数据，不保存提交的交接口令或原始配置。
    private final JsonObject model = new JsonObject();

    /// 默认识别工具所在工作目录的交接包、配置，或上次已导入的项目。
    WebFlow(Map<String, String> flags, @Nullable InetSocketAddress proxy) {
        this.proxy = proxy;
        instanceDirectory = flags.containsKey("--instance") ? Path.of(flags.get("--instance")).toAbsolutePath().normalize() : null;
        selected = flags.get("--target");
        archive = Path.of(flags.getOrDefault("--input", HandoffArchive.PROJECT)).toAbsolutePath().normalize();
        importDirectory = flags.containsKey("--output") ? Path.of(flags.get("--output")).toAbsolutePath().normalize() : null;
        file = Path.of(flags.getOrDefault("--config", "publisher.toml")).toAbsolutePath().normalize();
        discover = !flags.containsKey("--config");
        home();
        if (flags.containsKey("--input") && !flags.containsKey("--config") && model.has("archive")
                && !model.get("occupied").getAsBoolean())
            model.addProperty("preferArchive", true);
    }

    /// 仅导入新项目，不覆盖现有文件或原项目。
    private Path output() {
        return importDirectory == null ? archive.resolveSibling("project") : importDirectory;
    }

    /// 区分同名配置和项目目录，避免将绝对路径和上层目录发送到页面。
    private static String label(Path path) {
        return path.getNameCount() < 2 ? Objects.toString(path.getFileName(), "project")
                : path.subpath(path.getNameCount() - 2, path.getNameCount()).toString().replace('\\', '/');
    }

    /// 仅展示所选文件和导入位置的短名称。
    private void home() {
        instances.clear();
        opened = null;
        openedReceipt = null;
        scanned = null;
        outputDigest = null;
        model.asMap().clear();
        model.addProperty("page", "home");
        model.addProperty("desktop", WebDesktop.available());
        model.addProperty("instanceDirectory", instanceDirectory != null);
        model.addProperty("proxy", proxy != null);
        if (discover) {
            file = Path.of("publisher.toml").toAbsolutePath().normalize();
            if (Files.notExists(file, NOFOLLOW_LINKS) && Files.isRegularFile(output().resolve("publisher.toml"), NOFOLLOW_LINKS))
                file = output().resolve("publisher.toml");
        }
        if (Files.isRegularFile(file, NOFOLLOW_LINKS))
            model.addProperty("config", label(file));
        if (Files.isRegularFile(archive, NOFOLLOW_LINKS))
            model.addProperty("archive", archive.getFileName().toString());
        model.addProperty("output", label(output()));
        model.addProperty("occupied", Files.exists(output(), NOFOLLOW_LINKS));
    }

    /// 仅由服务在初始化或本次任务结束后序列化。
    JsonObject view() {
        return model;
    }

    /// 从上次页面状态发起一个动作。预演许可随下一次操作消耗，包括失败和其他只读检查。
    void perform(String action, JsonObject request, Progress progress) {
        Publication.@Nullable Plan previous = plan;
        plan = null;
        @Nullable var preview = model.remove("plan");
        if (model.get("page").getAsString().equals("preview"))
            model.addProperty("page", "built");
        model.remove("error");
        model.remove("notice");
        if (!action.equals("bind-instance")) {
            instances.clear();
            model.remove("instances");
        }
        try {
            switch (action) {
                case "home" -> home();
                case "choose-project", "choose-archive", "choose-output" -> choose(action);
                case "import" -> accept(request, progress);
                case "open" -> open(request.has("target") ? WebProblem.text(request, "target") : selected, progress);
                case "choose-instance", "bind-instance", "unbind-instance" -> instance(action, request, progress);
                case "sync" -> inspectSync(progress);
                case "sync-detail" -> compareSync(request, progress);
                case "apply-sync", "restore-sync" -> changeInput(action, request, progress);
                case "cancel-sync" -> {
                    if (!model.has("sync") || !model.get("page").getAsString().equals("sync"))
                        throw WebProblem.invalid();
                    model.remove("sync");
                    model.addProperty("page", "review");
                }
                case "review", "built" -> {
                    if (!model.has("candidate") || model.get("page").getAsString().equals("result"))
                        throw WebProblem.invalid();
                    if (action.equals("review"))
                        model.remove("releaseError");
                    model.addProperty("page", action);
                }
                case "scan" -> scan(current(), progress);
                case "folder" -> WebDesktop.openInput(source(current()).request().root());
                case "build" -> build(request, progress);
                case "candidate" -> candidate(current(), null);
                case "preview", "status", "verify" -> check(action, null, progress);
                case "publish" -> {
                    if (previous == null || preview == null || !request.has("confirm")
                            || !WebProblem.text(request, "confirm").equals(preview.getAsJsonObject().get("confirm").getAsString()))
                        throw new WebProblem("PREVIEW_REQUIRED", "请先重新预演，核对上传计划后再确认发布。");
                    model.remove("result");
                    model.addProperty("page", "result");
                    check(action, previous, progress);
                }
                default -> throw WebProblem.invalid();
            }
        } catch (WebProblem e) {
            error(e.code, Objects.requireNonNull(e.getMessage()));
        } catch (ReleaseTarget.Failure e) {
            error(e.code, Objects.requireNonNull(e.getMessage()));
        } catch (VersionConflict e) {
            conflict(e);
        } catch (HandoffCommand.FingerprintMismatch e) {
            error("HANDOFF_FINGERPRINT_MISMATCH", "签名公钥与预期指纹不符，已停止导入。请向交接人核实。");
        } catch (HandoffCommand.ScanFailed e) {
            error("SCAN_FAILED", "交接包内的文件未通过安全检查，请联系交接人核对原始项目。");
        } catch (FileAlreadyExistsException e) {
            if (action.equals("import")) {
                home();
                error("EXISTS", "目标已存在，已停止操作。可以直接打开已有项目，或选择新的导入目录。");
            } else {
                failure(action, e);
            }
        } catch (RemoteFailure.Unavailable e) {
            error(e.failure.reason(), e.failure.message());
        } catch (RemoteFailure.Mismatch e) {
            error(e.failure.reason(), e.failure.message());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error("INTERRUPTED", "操作已中断。请保留项目、候选和发布记录，重新检查状态。");
        } catch (IOException | GeneralSecurityException | SecurityException e) {
            failure(action, e);
        } catch (RuntimeException e) {
            error("OPERATION_FAILED", "操作未完成，请检查项目配置和文件权限。若正在发布，请先查看状态。");
        } finally {
            // 只读检查可以帮助诊断，但不会解决或撤销上次发布失败。
            if ((action.equals("preview") || action.equals("publish")) && model.has("error"))
                model.add("releaseError", model.get("error"));
            request.asMap().clear();
        }
    }

    /// 不向客户端传递任意异常文本或堆栈。
    private void failure(String action, Exception cause) {
        switch (action) {
            case "import" -> {
                if (model.has("notice"))
                    error("OPEN_FAILED", "导入已完成，但项目读取失败。请检查文件权限，在「已有项目」中重新打开。");
                else
                    error("HANDOFF_IMPORT_FAILED", "导入未完成。请核对口令、交接包完整性和新目录的写入权限。");
            }
            case "open" -> error("OPEN_FAILED", "项目读取失败。请确认选中了正确的配置，检查公钥、发布记录及游戏目录是否完整可读。");
            case "choose-project", "choose-archive", "choose-output", "choose-instance", "folder" -> error("DESKTOP_UNAVAILABLE",
                    "无法打开本机文件窗口。请检查桌面环境和文件权限，也可以从项目目录重新启动工具。");
            case "build" -> error("BUILD_FAILED", cause instanceof GeneralSecurityException
                    ? "签名或验签失败，请核对签名密钥、可信公钥和订阅地址。"
                    : "打包未完成，请检查输入、密钥和输出目录权限，核对旧产物是否完整后重试。");
            case "scan" -> error("SCAN_FAILED", "请检查项目输入目录及访问权限，然后重新扫描。");
            default -> error("VERIFICATION_FAILED", "无法核验当前项目。请检查可信公钥、清单、签名、版本记录和文件完整性。");
        }
    }

    /// 区分有恢复材料的中断和无法安全覆盖的冲突。
    private void conflict(VersionConflict conflict) {
        String code = Objects.requireNonNull(conflict.getMessage());
        if (code.startsWith("SYNC_")) {
            error(code, SyncRequest.message(conflict));
            return;
        }
        error(code, switch (code) {
            case "TRANSACTION_PENDING" -> "发现未完成或无法确认归属的发布。保留原项目和候选，用原目标重新预演。若仍冲突，请与发布人核对。";
            case "REMOTE_CHANGED" -> "发布期间目标发生变化，已停止操作。请联系其他发布人核对远端状态。";
            case "REMOTE_METADATA_LOST" -> "该目标曾发布成功，但远端清单已丢失。请先核对存储位置和可信备份。";
            case "REVISION_CONFLICT" -> "这个签名包与团队当前版本冲突。请先检查项目更新，同步后重新打包。";
            default -> "整合包身份、游戏版本或加载器与现有订阅不符。请核对目标，保留原产物。";
        });
    }

    /// 错误靠近当前操作显示，失败的预演不能遗留可提交按钮。
    private void error(String code, String message) {
        model.add("error", JSON.toJsonTree(Map.of("code", code, "message", message)));
    }

    /// 供服务端决定是否在进度视图中提供取消选择按钮。
    boolean choosing() {
        return picker != null;
    }

    /// 请求线程只能放弃当前选择，不能借此提交路径或中断发布。
    boolean cancelPicker() {
        WebDesktop.@Nullable Picker current = picker;
        return current != null && current.cancel();
    }

    /// 文件只能由桌面文件选择器或启动参数授权。取消时保持之前的选择。
    private void choose(String action) throws IOException, InterruptedException {
        if (!model.get("page").getAsString().equals("home"))
            throw WebProblem.invalid();
        boolean zip = !action.equals("choose-project");
        var dialog = new WebDesktop.Picker();
        @Nullable Path chosen;
        picker = dialog;
        try {
            chosen = dialog.choose(action, action.equals("choose-output") ? output() : zip ? archive : file);
        } finally {
            picker = null;
        }
        if (chosen == null)
            return;
        if (action.equals("choose-output"))
            importDirectory = chosen.resolve("project");
        else if (zip)
            archive = chosen;
        else {
            file = chosen;
            discover = false;
            selected = null;
        }
        home();
        model.addProperty("preferArchive", zip);
    }

    /// 只在项目页切换工作目录。经过扫描的候选和待确认的发布计划不能沿用到另一个实例。
    private void instance(String action, JsonObject request, Progress progress)
            throws IOException, GeneralSecurityException, InterruptedException {
        if (!model.get("page").getAsString().equals("review"))
            throw WebProblem.invalid();
        var project = current();
        if (action.equals("choose-instance")) {
            @Nullable Path chosen = instanceDirectory;
            if (chosen == null) {
                var dialog = new WebDesktop.Picker();
                picker = dialog;
                try {
                    chosen = dialog.choose(action, project.input);
                } finally {
                    picker = null;
                }
            }
            if (chosen != null)
                discoverInstances(project, chosen);
            return;
        }
        @Nullable Path root = null;
        if (action.equals("bind-instance")) {
            root = instances.get(WebProblem.text(request, "id"));
            if (root == null)
                throw WebProblem.invalid();
        } else if (!project.connections.settings.bound) {
            throw WebProblem.invalid();
        }
        new InstanceBinding(file, project.config).change(project.target, root);
        model.addProperty("notice", root == null ? "已恢复项目原输入，游戏文件保持不变。" : "已绑定组包实例。请核对团队版本后再打包。");
        open(selected, progress);
    }

    /// 仅检查明确选中的实例或游戏目录下一层版本，不递归搜索，也不向页面展示其他玩家实例。
    private void discoverInstances(WebProject project, Path chosen) throws IOException {
        instances.clear();
        model.remove("instances");
        var options = new com.google.gson.JsonArray();
        if (!ScanPaths.check(chosen).isDirectory())
            throw WebProblem.invalid();
        if (AuthoringInstance.marked(chosen) || Files.exists(chosen.resolve("modpack.cfg"), NOFOLLOW_LINKS)) {
            addInstance(project, chosen, options);
        } else {
            Path versions = Files.isDirectory(chosen.resolve("versions"), NOFOLLOW_LINKS) ? chosen.resolve("versions") : chosen;
            ScanPaths.check(versions);
            try (var children = Files.newDirectoryStream(versions)) {
                for (var child : children) {
                    if (!Files.isDirectory(child, NOFOLLOW_LINKS) || !AuthoringInstance.marked(child))
                        continue;
                    try {
                        addInstance(project, child, options);
                    } catch (VersionConflict ignored) {
                        // 共享游戏目录可能同时包含其他团队或其他公钥的实例。
                    }
                }
            }
        }
        if (options.isEmpty())
            throw new WebProblem("NO_INSTANCE", "未找到匹配的组包实例。请核对测试目标，在开发版启动器的实例设置中开启组包模式，再选择实例文件夹。");
        model.add("instances", options);
    }

    /// 随机编号只在当前项目和当前选择有效。实际绑定还会重新读取并验签。
    private void addInstance(WebProject project, Path root, com.google.gson.JsonArray options) throws VersionConflict {
        var editor = Objects.requireNonNull(project.target.instance(root, true));
        String id = UUID.randomUUID().toString();
        var info = editor.describe();
        info.addProperty("id", id);
        options.add(info);
        instances.put(id, root);
    }

    /// 使用与终端完全相同的解包、权限、指纹和历史校验。口令不进入快照和日志。
    private void accept(JsonObject request, Progress progress) throws IOException, GeneralSecurityException, InterruptedException {
        if (!model.get("page").getAsString().equals("home") || !Files.isRegularFile(archive, NOFOLLOW_LINKS))
            throw WebProblem.invalid();
        @Nullable String fingerprint = request.has("fingerprint") ? WebProblem.text(request, "fingerprint") : null;
        if (fingerprint != null && !fingerprint.matches("[0-9a-fA-F]{64}"))
            throw new WebProblem("FINGERPRINT_INVALID", "签名公钥指纹应为 64 位十六进制字符。");
        var warnings = new ArrayList<String>();
        Path directory = output();
        char[] password = WebProblem.text(request, "password").toCharArray();
        request.remove("password");
        JsonObject receipt;
        try {
            if (!HandoffArchive.validPassword(password))
                throw new WebProblem("PASSWORD_INVALID", "交接口令至少需要 " + HandoffArchive.MIN_PASSWORD_LENGTH + " 个字符，不能全为空白。");
            receipt = HandoffCommand.importProject(archive, directory, password, fingerprint, false, warnings);
        } finally {
            Arrays.fill(password, '\0');
        }
        file = directory.resolve("publisher.toml");
        discover = false;
        home();
        selected = receipt.get("target").getAsString();
        model.addProperty("notice", "交接项目已导入。请保护整个项目目录，尤其是明文密钥和存储凭据。");
        model.addProperty("fingerprint", receipt.get("fingerprint").getAsString());
        open(selected, progress);
    }

    /// 打开时只额外读取目标元数据。无法联网仍允许本地编辑及原包恢复。
    private void open(@Nullable String name, Progress progress) throws IOException, GeneralSecurityException, InterruptedException {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !ScanPaths.check(file).isRegularFile())
            throw new WebProblem("NO_PROJECT", "找不到项目配置，请选择已有的 publisher.toml。");
        var project = new WebProject(file, name);
        var info = project.describe();
        selected = project.target.name;
        instances.clear();
        model.remove("instances");
        rememberProject(project);
        model.add("project", info);
        resetReview();
        model.remove("syncStatus");
        if (info.has("instanceError"))
            return;
        try {
            model.add("syncStatus", sync(project, SyncRequest.SUMMARY, progress));
        } catch (VersionConflict e) {
            if (!"TRANSACTION_PENDING".equals(e.getMessage()))
                syncUnavailable(project, Objects.requireNonNull(e.getMessage()).startsWith("SYNC_") ? SyncRequest.message(e)
                        : "团队发布记录与项目不符，请检查更新并核对订阅目标。");
        } catch (ReleaseTarget.Failure | RemoteFailure.Unavailable e) {
            syncUnavailable(project, "暂时无法检查团队版本。请检查存储连接，发布前重新确认。");
        } catch (GeneralSecurityException e) {
            syncUnavailable(project, "团队版本未通过签名校验。请核对订阅地址与可信公钥。");
        }
        if (project.canBuild() && !info.get("hasOutput").getAsBoolean()
                && (!info.has("instance") || model.has("syncStatus")
                && "CURRENT".equals(model.getAsJsonObject("syncStatus").get("state").getAsString()))
                && (!model.has("syncStatus") || !"UNTRACKED".equals(model.getAsJsonObject("syncStatus").get("state").getAsString()))
                && !info.getAsJsonObject("history").get("pending").getAsBoolean())
            scan(project, progress);
    }

    /// 保留离线可用的项目详情，明确区分未检查和已经是最新。
    private void syncUnavailable(WebProject project, String message) {
        var status = JSON.toJsonTree(Map.of("state", "UNAVAILABLE", "message", message)).getAsJsonObject();
        try {
            var input = new ScanCommand(file, project.config, false, Set.of(), null).request();
            var local = ProjectSync.local(file.resolveSibling(".publisher"), project.target.url, input.root());
            if (local.has("backup"))
                status.add("backup", local.get("backup"));
        } catch (IOException | GeneralSecurityException e) {
            status.addProperty("message", "无法核对本机备份。请保留整个项目，检查工作目录与权限。");
        }
        model.add("syncStatus", status);
    }

    /// 发布目标和输入由当前配置决定，页面没有文件路径参数。
    private JsonObject sync(WebProject project, SyncRequest request, Progress progress)
            throws IOException, GeneralSecurityException, InterruptedException {
        String phase = request.backup() != null ? "restore-sync" : request.detail() != null ? "sync-detail"
                : request.plan() != null ? "apply-sync" : "sync";
        progress.update(phase, "", 0, 0);
        var input = new ScanCommand(file, project.config, false, Set.of(), null).request();
        return project.target.sync(project.connections, input, project.target.options(proxy),
                path -> progress.update(phase, path, 0, 0), request);
    }

    /// 查看或刷新不改变扫描选择，只有成功写入才丢弃旧的扫描与候选视图。
    private void inspectSync(Progress progress) throws IOException, GeneralSecurityException, InterruptedException {
        var result = sync(current(), SyncRequest.INSPECT, progress);
        var status = result.deepCopy();
        for (var key : List.of("plan", "entries", "conflicts"))
            status.remove(key);
        model.add("syncStatus", status);
        model.add("sync", result);
        model.addProperty("page", "sync");
    }

    /// 查看差异与应用同步都只认服务端当前展示的计划。
    private String currentPlan(JsonObject request) throws WebProblem {
        String plan = WebProblem.text(request, "plan");
        if (!model.get("page").getAsString().equals("sync") || !model.has("sync")
                || !model.getAsJsonObject("sync").has("plan")
                || !plan.equals(model.getAsJsonObject("sync").get("plan").getAsString()))
            throw new WebProblem("SYNC_CHANGED", SyncRequest.message("SYNC_CHANGED"));
        return plan;
    }

    /// 将白名单内的差异附在已有条目上，保留用户已做的选择。
    private void compareSync(JsonObject request, Progress progress)
            throws IOException, GeneralSecurityException, InterruptedException {
        String plan = currentPlan(request);
        String number = WebProblem.text(request, "index");
        if (!number.matches("[1-9][0-9]{0,8}"))
            throw WebProblem.invalid();
        int index = Integer.parseInt(number);
        var compared = sync(current(), new SyncRequest(false, plan, Map.of(), null, index), progress);
        model.getAsJsonObject("sync").getAsJsonArray("entries").get(index - 1).getAsJsonObject()
                .add("differences", compared.get("differences"));
    }

    /// 撤销只认当前项目展示的备份，冲突只认本次比较给出的编号。核心持锁重算计划并复核每个选择。
    private void changeInput(String action, JsonObject request, Progress progress)
            throws IOException, GeneralSecurityException, InterruptedException {
        var project = current();
        boolean restore = action.equals("restore-sync");
        SyncRequest operation;
        if (restore) {
            String backup = WebProblem.text(request, "backup");
            if (!model.has("syncStatus") || !model.getAsJsonObject("syncStatus").has("backup")
                    || !backup.equals(model.getAsJsonObject("syncStatus").get("backup").getAsString()))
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
        var result = sync(project, operation, progress);
        model.remove("sync");
        model.addProperty("notice", restore ? "已恢复同步前的工作文件。团队发布的版本保持不变。"
                : "已同步到团队版本 " + result.get("remoteVersion").getAsString()
                + (project.canBuild() ? "。请核对文件并填写下一版的版本名称。" : "。本机可以核对文件，打包需要签名权限。"));
        open(selected, progress);
        if (!restore && project.canBuild() && !model.has("scan"))
            scan(current(), progress);
    }

    /// 打开项目和本次发布成功后才确认新的配置及工作副本。
    private void rememberProject(WebProject project) {
        opened = project.config.deepCopy();
        openedReceipt = project.connections.settings.receiptDigest;
    }

    /// 原配置、目标或已采用版本发生变化时，要求重新展示项目后才能继续。
    private WebProject current() throws IOException, GeneralSecurityException {
        if (opened == null || !ScanPaths.check(file).isRegularFile())
            throw WebProblem.invalid();
        var project = new WebProject(file, selected);
        if (!opened.equals(project.config) || !Objects.equals(openedReceipt, project.connections.settings.receiptDigest))
            throw new WebProblem("PROJECT_CHANGED", "项目配置或本机采用的版本已变化。请重新打开项目，核对文件和目标。");
        return project;
    }

    /// 重新扫描或切换目标时移除先前候选的展示数据，不删除磁盘上的任何内容。
    private void resetReview() {
        scanned = null;
        outputDigest = null;
        model.addProperty("page", "review");
        for (String key : List.of("scan", "candidate", "status", "verified", "result", "warnings", "releaseError", "sync"))
            model.remove(key);
    }

    /// 发布已有包时不要求私钥。扫描和构建须有声明的签名设置以保护相应路径。
    private ScanCommand source(WebProject project) throws WebProblem {
        if (!project.canBuild())
            throw new WebProblem("NO_SIGNING", "本项目只配置了验签公钥，可使用已签名的候选包。");
        var config = project.config.deepCopy();
        project.connections.settings.selectFiles(file, config, true);
        return new ScanCommand(file, config, false, Set.of(), null);
    }

    /// 先对项目已声明范围离线只读扫描，不扩大目录或访问外部平台。
    private void scan(WebProject project, Progress progress) throws IOException, GeneralSecurityException {
        resetReview();
        var info = project.describe();
        model.add("project", info);
        if (info.has("instanceError"))
            throw new WebProblem("SYNC_INSTANCE_INVALID", info.get("instanceError").getAsString());
        if (info.getAsJsonObject("history").get("pending").getAsBoolean())
            throw new WebProblem("TRANSACTION_PENDING", "存在未完成的发布，请先检查已有候选。");
        outputDigest = SnapshotChecks.localDigest(project.target.output);
        info.addProperty("hasOutput", outputDigest != null);
        progress.update("scan", "", 0, 0);
        ScanResult result = PackScanner.scan(source(project).request(), path -> progress.update("scan", path, 0, 0));
        scanned = result;
        var data = new JsonObject();
        data.addProperty("id", UUID.randomUUID().toString());
        data.add("files", project.entries(result));
        data.add("warnings", JSON.toJsonTree(result.warnings().stream().map(ScanCommand::message).toList()));
        data.add("errors", JSON.toJsonTree(result.errors().stream().map(ScanCommand::message).toList()));
        model.add("scan", data);
    }

    /// 使用原构建服务和工作锁，界面修改只在这里的配置副本中生效。
    private void build(JsonObject request, Progress progress) throws IOException, GeneralSecurityException, InterruptedException {
        var project = current();
        if (scanned == null || !project.canBuild())
            throw new WebProblem("SCAN_REQUIRED", "请先扫描游戏文件，再选择打包内容。");
        var choice = new WebSelection(request, scanned, project, outputDigest, progress);
        var command = new ScanCommand(file, project.config, true, choice.flags, proxy, project.connections.settings);
        var warnings = new ArrayList<String>();
        var errors = new ArrayList<String>();
        @Nullable var built = command.run(choice, warnings, errors, false, false);
        model.add("warnings", JSON.toJsonTree(warnings));
        if (built == null)
            throw new WebProblem("WORK_LOCKED", "项目正在执行其他任务，稍后再试。");
        if (!errors.isEmpty())
            throw new WebProblem("SCAN_FAILED", String.join("\n", errors));
        candidate(project, built);
    }

    /// 仅使用已复验的产物。重启后也能不经扫描或构建直接预演同一候选。
    private void candidate(WebProject project, @Nullable JsonObject built)
            throws IOException, GeneralSecurityException, InterruptedException {
        var checks = project.target.checks();
        var data = project.candidate(checks, built != null && built.get("unchanged").getAsBoolean());
        if (built != null && !built.get("manifestSha256").equals(data.get("manifestSha256")))
            throw changed();
        if (built == null)
            model.remove("warnings");
        for (String key : List.of("status", "verified", "result", "releaseError"))
            model.remove(key);
        model.add("candidate", data);
        outputDigest = data.get("manifestSha256").getAsString();
        model.getAsJsonObject("project").addProperty("hasOutput", true);
        model.addProperty("page", "built");
    }

    /// 每次操作重新验签和检查完整性。已有候选被替换时必须返回差异页，不能复用原来的确认。
    private static WebProblem changed() {
        return new WebProblem("CANDIDATE_CHANGED", "本地产物已变化，请重新读取候选，核对文件差异后再预演。");
    }

    /// 预演和正式发布使用相同的复验与连接创建路径。状态查询和完整远端复验只读。
    private void check(String action, Publication.@Nullable Plan expected, Progress progress)
            throws IOException, GeneralSecurityException, InterruptedException {
        model.remove("verified");
        model.remove("status");
        var project = current();
        var target = project.target;
        var options = target.options(proxy);
        if (!model.has("candidate"))
            throw new WebProblem("NO_CANDIDATE", "请先读取或生成已签名的本地包。");
        SnapshotChecks checks = target.checks();
        if (!checks.verify(false).manifestSha256().equals(model.getAsJsonObject("candidate").get("manifestSha256").getAsString()))
            throw changed();
        if (action.equals("verify")) {
            var verified = checks.verify(true, options);
            model.addProperty("verified", verified.remoteSourcesChecked());
            return;
        }
        if (action.equals("status")) {
            model.add("status", WebProject.publication(target.publish(project.connections, checks, true, false, options, null)));
            return;
        }
        boolean dry = action.equals("preview");
        if (!dry && expected == null)
            throw new WebProblem("PREVIEW_REQUIRED", "需要重新预演。");
        var observer = new PublicationProgress(expected, progress);
        var result = WebProject.publication(target.publish(project.connections, checks, false, dry, options, observer));
        if (dry) {
            model.remove("releaseError");
            model.remove("result");
            plan = Objects.requireNonNull(observer.actual);
            result.addProperty("confirm", UUID.randomUUID().toString());
            result.add("uploads", JSON.toJsonTree(plan.uploads()));
            model.add("plan", result);
            model.addProperty("page", "preview");
        } else {
            model.add("result", result);
            rememberProject(new WebProject(file, selected));
            model.getAsJsonObject("project").add("history", project.history());
        }
    }

    /// 在核心发布流程的第一次写入之前比对预演依据，包含实际存储位置、候选、远端状态和上传对象。
    @NotNullByDefault
    private static final class PublicationProgress implements Publication.Listener {
        /// 正式发布时由上一轮预演提供；预演本身不要求已有计划。
        private final Publication.@Nullable Plan expected;
        /// 转发已核对过的阶段和计数。
        private final Progress receiver;
        /// 只有计划计算完成时才存在。
        private Publication.@Nullable Plan actual;

        /// 每次连接独立记录一次预演或正式发布。
        PublicationProgress(Publication.@Nullable Plan expected, Progress receiver) {
            this.expected = expected;
            this.receiver = receiver;
        }

        /// 计划过期必须重新获得授权，不允许以重新计算的计划继续写入。
        @Override
        public void planned(Publication.Plan plan) throws IOException {
            if (expected != null && !plan.equals(expected))
                throw new ReleaseTarget.Failure(7, "PLAN_CHANGED", "目标、远端版本或待上传文件已变化。请重新预演并核对差异。");
            actual = plan;
        }

        /// 只汇报已完成对象数，不推算未知的上传时长。
        @Override
        public void progress(String phase, int completed, int total) {
            receiver.update(phase, "", completed, total);
        }
    }
}
