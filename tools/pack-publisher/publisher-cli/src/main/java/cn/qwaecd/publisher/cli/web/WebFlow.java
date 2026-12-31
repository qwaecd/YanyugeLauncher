package cn.qwaecd.publisher.cli.web;

import cn.qwaecd.publisher.cli.project.HandoffCommand;
import cn.qwaecd.publisher.cli.project.InstanceBinding;
import cn.qwaecd.publisher.cli.project.ReleaseTarget;
import cn.qwaecd.publisher.cli.project.ScanInputs;
import cn.qwaecd.publisher.cli.project.SyncRequest;
import cn.qwaecd.publisher.core.AuthoringInstance;
import cn.qwaecd.publisher.core.RemoteFailure;
import cn.qwaecd.publisher.core.handoff.HandoffArchive;
import cn.qwaecd.publisher.core.publish.Publication;
import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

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
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// 单工作线程的整合包向导。磁盘永远是产物和历史的依据，浏览器只持有检查结果和本次操作选项。
@NotNullByDefault
final class WebFlow {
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
    /// 本次冲突中可定位的本地文件，按组号和组内序号索引。网页不能提供路径。
    private final Map<String, String> conflictFiles = new HashMap<>();
    /// 已打开的目标名。切换目标时重新加载全部与其相关的状态。
    private @Nullable String selected;
    /// 用于识别页面打开后发生的配置变化，存储凭据已由校验器分离。
    private @Nullable JsonObject opened;
    /// 打开时对应的工作副本。独立 CLI 同步后，即使配置文本没有修改也不能继续使用旧的文件选择。
    private @Nullable String openedReceipt;
    /// 当前页面决定允许的导航，与返回给浏览器的 JSON 相互独立。
    private String page = "home";
    /// 当前动作完成导入后，即使打开项目失败也不能再次覆盖目标。
    private boolean imported;
    /// 每个操作只访问自己负责的会话状态。
    private final WebBuild build = new WebBuild();
    /// 比较与备份状态。
    private final WebSync sync;
    /// 已核验候选和一次性确认。
    private final WebRelease release;
    /// 唯一可从请求线程取消的任务，仅在等待本机文件选择时可见。
    private volatile WebDesktop.@Nullable Picker picker;
    /// 只含可下发的页面数据，不保存提交的交接口令或原始配置。
    private final JsonObject model = new JsonObject();

    /// 默认识别工具所在工作目录的交接包、配置，或上次已导入的项目。
    WebFlow(Map<String, String> flags, @Nullable InetSocketAddress proxy) {
        this.proxy = proxy;
        sync = new WebSync(proxy);
        release = new WebRelease(proxy);
        instanceDirectory = flags.containsKey("--instance") ? Path.of(flags.get("--instance")).toAbsolutePath().normalize() : null;
        selected = flags.get("--target");
        archive = Path.of(flags.getOrDefault("--input", HandoffArchive.PROJECT)).toAbsolutePath().normalize();
        importDirectory = flags.containsKey("--output") ? Path.of(flags.get("--output")).toAbsolutePath().normalize() : null;
        file = Path.of(flags.getOrDefault("--config", "publisher.toml")).toAbsolutePath().normalize();
        discover = !flags.containsKey("--config");
        home();
        if (flags.containsKey("--input") && !flags.containsKey("--config") && Files.isRegularFile(archive, NOFOLLOW_LINKS)
                && !Files.exists(output(), NOFOLLOW_LINKS))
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
        resetReview();
        sync.reset();
        model.asMap().clear();
        page("home");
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
        return model.deepCopy();
    }

    /// 从上次页面状态发起一个动作。预演许可随下一次操作消耗，包括失败和其他只读检查。
    void perform(String action, JsonObject request, WebProgress progress) {
        imported = false;
        model.remove("plan");
        if (page.equals("preview"))
            page("built");
        if (!action.equals("reveal-mod") && !(action.equals("reveal-file") && !conflictFiles.isEmpty())) {
            model.remove("error");
            conflictFiles.clear();
        }
        model.remove("notice");
        if (!action.equals("bind-instance")) {
            instances.clear();
            model.remove("instances");
        }
        try {
            Publication.@Nullable Plan previous = release.consume(action, request);
            switch (action) {
                case "home" -> home();
                case "choose-project", "choose-archive", "choose-output" -> choose(action);
                case "import" -> accept(request, progress);
                case "open" -> open(request.has("target") ? WebProblem.text(request, "target") : selected, progress);
                case "choose-instance", "bind-instance", "unbind-instance" -> instance(action, request, progress);
                case "sync", "sync-detail", "apply-sync", "restore-sync", "cancel-sync" ->
                        synchronize(action, request, progress);
                case "review", "built" -> {
                    if (!release.ready() || page.equals("result"))
                        throw WebProblem.invalid();
                    if (action.equals("review"))
                        model.remove("releaseError");
                    page(action);
                }
                case "scan" -> scan(current(), progress);
                case "folder" -> build.folder(file, current());
                case "reveal-mod" -> revealMod(request);
                case "reveal-file" -> {
                    if (!page.equals("review") || !build.ready())
                        throw WebProblem.invalid();
                    build.reveal(file, current(), request, model.getAsJsonObject("scan"));
                }
                case "build" -> {
                    var project = current();
                    var warnings = new ArrayList<String>();
                    var built = build.build(file, project, proxy, request, progress, warnings);
                    model.add("warnings", JSON.toJsonTree(warnings));
                    candidate(project, built);
                }
                case "candidate" -> candidate(current(), null);
                case "status", "verify", "preview", "publish" -> showRelease(action, previous, progress);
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

    /// 保留原冲突列表，便于成员逐个核对文件。定位前重读绑定、项目配置和扫描边界。
    private void revealMod(JsonObject request) throws IOException, GeneralSecurityException {
        @Nullable String relative = conflictFiles.get(WebProblem.text(request, "id"));
        if (relative == null || request.size() != 1)
            throw WebProblem.invalid();
        var input = new ScanInputs(file, current().config).request();
        var error = model.getAsJsonObject("error");
        error.remove("revealMessage");
        @Nullable String message = WebDesktop.reveal(input, relative, false);
        if (message != null)
            error.addProperty("revealMessage", message);
    }

    /// 只投影同步服务返回的安全字段。令牌与备份由会话单独校验。
    private void synchronize(String action, JsonObject request, WebProgress progress)
            throws IOException, GeneralSecurityException, InterruptedException {
        switch (action) {
            case "sync" -> {
                var result = sync.inspect(file, current(), progress);
                var status = result.deepCopy();
                for (var key : List.of("plan", "entries", "conflicts"))
                    status.remove(key);
                model.add("syncStatus", status);
                model.add("sync", result);
                page("sync");
            }
            case "sync-detail" -> {
                requireComparison();
                var comparison = sync.compare(file, current(), request, progress);
                model.getAsJsonObject("sync").getAsJsonArray("entries").get(comparison.index() - 1)
                        .getAsJsonObject().add("differences", comparison.differences());
            }
            case "apply-sync", "restore-sync" -> {
                boolean restore = action.equals("restore-sync");
                if (!restore)
                    requireComparison();
                var project = current();
                model.addProperty("notice", sync.change(file, project, restore, request, progress));
                model.remove("sync");
                open(selected, progress);
                if (!restore && project.canBuild() && !build.ready())
                    scan(current(), progress);
            }
            case "cancel-sync" -> {
                if (!page.equals("sync"))
                    throw WebProblem.invalid();
                sync.cancel();
                model.remove("sync");
                page("review");
            }
            default -> throw WebProblem.invalid();
        }
    }

    /// 处理已有候选的只读结果、预演和提交后的页面状态。
    private void showRelease(String action, Publication.@Nullable Plan previous, WebProgress progress)
            throws IOException, GeneralSecurityException, InterruptedException {
        model.remove("verified");
        model.remove("status");
        if (action.equals("publish")) {
            model.remove("result");
            page("result");
        }
        var project = current();
        switch (action) {
            case "status" -> model.add("status", release.status(project));
            case "verify" -> model.addProperty("verified", release.verify(project));
            case "preview" -> {
                var result = release.preview(project, progress);
                model.remove("releaseError");
                model.remove("result");
                model.add("plan", result);
                page("preview");
            }
            case "publish" -> {
                model.add("result", release.publish(project, Objects.requireNonNull(previous), progress));
                rememberProject(new WebProject(file, selected));
                model.getAsJsonObject("project").add("history", WebProject.history(project.target.history()));
            }
            default -> throw WebProblem.invalid();
        }
    }

    /// 不向客户端传递任意异常文本或堆栈。
    private void failure(String action, Exception cause) {
        switch (action) {
            case "import" -> {
                if (imported)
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
            if (!conflict.modConflicts().isEmpty()) {
                model.getAsJsonObject("error").add("modConflicts", JSON.toJsonTree(conflict.modConflicts()));
                for (int group = 0; group < conflict.modConflicts().size(); group++) {
                    @Unmodifiable List<String> local = conflict.modConflicts().get(group).local();
                    for (int index = 0; index < local.size(); index++)
                        conflictFiles.put(group + ":" + index, local.get(index));
                }
                // 确认或查看配置时也会重新比较。失效的计划不能继续提交。
                sync.cancel();
                model.remove("sync");
                if (page.equals("sync"))
                    page("review");
            }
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
        conflictFiles.clear();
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
        if (!page.equals("home"))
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
    private void instance(String action, JsonObject request, WebProgress progress)
            throws IOException, GeneralSecurityException, InterruptedException {
        if (!page.equals("review"))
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
        } else if (!project.connections.settings.bound()) {
            throw WebProblem.invalid();
        }
        project.target.bind(new InstanceBinding(file, project.config), root);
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
    private void accept(JsonObject request, WebProgress progress) throws IOException, GeneralSecurityException, InterruptedException {
        if (!page.equals("home") || !Files.isRegularFile(archive, NOFOLLOW_LINKS))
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
        imported = true;
        selected = receipt.get("target").getAsString();
        model.addProperty("notice", "交接项目已导入。请保护整个项目目录，尤其是明文密钥和存储凭据。");
        model.addProperty("fingerprint", receipt.get("fingerprint").getAsString());
        open(selected, progress);
    }

    /// 打开时只额外读取目标元数据。无法联网仍允许本地编辑及原包恢复。
    private void open(@Nullable String name, WebProgress progress) throws IOException, GeneralSecurityException, InterruptedException {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !ScanPaths.check(file).isRegularFile())
            throw new WebProblem("NO_PROJECT", "找不到项目配置，请选择已有的 publisher.toml。");
        var project = new WebProject(file, name);
        var info = project.describe();
        selected = project.target.name;
        instances.clear();
        model.remove("instances");
        rememberProject(project);
        model.add("project", info.view());
        resetReview();
        sync.reset();
        model.remove("syncStatus");
        if (info.error() != null)
            return;
        @Nullable var status = sync.summary(file, project, progress);
        if (status != null)
            model.add("syncStatus", status);
        if (project.canBuild() && !info.hasOutput() && !info.pending() && sync.canScan(info.editing()))
            scan(project, progress);
    }

    /// 页面只投影当前步骤，不能作为操作许可。
    private void page(String next) {
        page = next;
        model.addProperty("page", next);
    }

    /// 离开比较页面后旧计划不再有效。
    private void requireComparison() throws WebProblem {
        if (!page.equals("sync"))
            throw new WebProblem("SYNC_CHANGED", SyncRequest.message("SYNC_CHANGED"));
    }

    /// 打开项目和本次发布成功后才确认新的配置及工作副本。
    private void rememberProject(WebProject project) {
        opened = project.config.deepCopy();
        openedReceipt = project.connections.settings.receiptDigest();
    }

    /// 原配置、目标或已采用版本发生变化时，要求重新展示项目后才能继续。
    private WebProject current() throws IOException, GeneralSecurityException {
        if (opened == null || !ScanPaths.check(file).isRegularFile())
            throw WebProblem.invalid();
        var project = new WebProject(file, selected);
        if (!opened.equals(project.config) || !Objects.equals(openedReceipt, project.connections.settings.receiptDigest()))
            throw new WebProblem("PROJECT_CHANGED", "项目配置或本机采用的版本已变化。请重新打开项目，核对文件和目标。");
        return project;
    }

    /// 重新扫描或切换目标时移除先前候选的展示数据，不删除磁盘上的任何内容。
    private void resetReview() {
        build.reset();
        release.reset();
        sync.cancel();
        page("review");
        for (String key : List.of("scan", "candidate", "status", "verified", "result", "warnings", "releaseError", "sync"))
            model.remove(key);
    }

    /// 先对项目已声明范围离线只读扫描，不扩大目录或访问外部平台。
    private void scan(WebProject project, WebProgress progress) throws IOException, GeneralSecurityException {
        resetReview();
        var info = project.describe();
        model.add("project", info.view());
        if (info.error() != null)
            throw new WebProblem("SYNC_INSTANCE_INVALID", info.error());
        if (info.pending())
            throw new WebProblem("TRANSACTION_PENDING", "存在未完成的发布，请先检查已有候选。");
        model.add("scan", build.scan(file, project, progress));
        info.view().addProperty("hasOutput", build.hasOutput());
    }

    /// 仅在独立复验成功后更新候选展示和构建替换条件。
    private void candidate(WebProject project, @Nullable JsonObject built)
            throws IOException, GeneralSecurityException, InterruptedException {
        var data = release.candidate(project, built);
        if (built == null)
            model.remove("warnings");
        for (String key : List.of("status", "verified", "result", "releaseError"))
            model.remove(key);
        model.add("candidate", data);
        build.reviewed(release.digest());
        model.getAsJsonObject("project").addProperty("hasOutput", true);
        page("built");
    }
}
