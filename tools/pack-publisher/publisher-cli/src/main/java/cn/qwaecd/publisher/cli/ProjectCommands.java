package cn.qwaecd.publisher.cli;

import cn.qwaecd.publisher.cli.project.Configuration;
import cn.qwaecd.publisher.cli.project.InstanceBinding;
import cn.qwaecd.publisher.cli.project.ProjectSettings;
import cn.qwaecd.publisher.cli.project.ReleaseTarget;
import cn.qwaecd.publisher.cli.project.ScanCommand;
import cn.qwaecd.publisher.cli.project.ScanInputs;
import cn.qwaecd.publisher.cli.project.SyncRequest;
import cn.qwaecd.publisher.core.RemoteFailure;
import cn.qwaecd.publisher.core.publish.Publication;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import static cn.qwaecd.publisher.cli.CliOptions.*;

/// 项目命令的参数与分派。先识别操作，再决定是否检查输入或访问存储。
@NotNullByDefault
final class ProjectCommands {

    /// 以实际注册的叶命令为索引，未注册的分派不能执行项目操作。
    private final Map<CommandSpec, Action> actions = new IdentityHashMap<>();
    /// 本次命令的输出。
    private final CliOutput output;
    /// 仅在扫描、构建和同步时解析私钥保护路径。
    private final Function<String, @Nullable String> environment;

    /// 共享调用级诊断和环境读取器。
    ProjectCommands(CliOutput output, Function<String, @Nullable String> environment) {
        this.output = output;
        this.environment = environment;
    }

    /// 穷举各个叶命令。只有 PUBLISH 可选择执行真实发布。
    @NotNullByDefault
    private enum Action {
        /// 读写测试实例绑定。
        INSTANCE,
        /// 扫描输入。
        SCAN,
        /// 构建签名候选。
        BUILD,
        /// 比较或同步工作副本。
        SYNC,
        /// 校验候选。
        VERIFY,
        /// 对比历史。
        DIFF,
        /// 只读检查存储。
        STATUS,
        /// 预演或发布。
        PUBLISH,
        /// 校验配置。
        VALIDATE,
        /// 输出脱敏配置。
        SHOW
    }

    /// 声明参数时必须同时指定对应动作。
    private void bind(CommandSpec root, CommandSpec spec, Action action) {
        root.addSubcommand(spec.name(), spec);
        actions.put(spec, action);
    }

    /// 实例命令不访问站点，扫描和构建允许来源代理。
    void register(CommandSpec root) {
        var instance = spec("instance", "查看或绑定测试组包实例。先在开发版启动器的实例设置中开启组包模式");
        instance.addOption(OptionSpec.builder("--target").type(String.class).paramLabel("<目标>").description("选择测试目标").build());
        instance.addOption(OptionSpec.builder("--input").type(String.class).paramLabel("<实例目录>").description("核验后绑定此实例供扫描、同步和打包使用").build());
        instance.addOption(OptionSpec.builder("--unbind").description("恢复项目原输入，保留实例和备份").build());
        bind(root, instance, Action.INSTANCE);
        CommandSpec scan = spec("scan", "扫描、按配置匹配平台来源并写入逐文件报告");
        scan.addOption(OptionSpec.builder("--input").type(String.class).paramLabel("<目录>").description("覆盖输入目录").build());
        scan.addOption(OptionSpec.builder("--target").type(String.class).paramLabel("<目标>").description("选择输入所属的目标").build());
        scan.addOption(OptionSpec.builder("--offline").description("禁止联网，允许复用来源缓存").build());
        scan.addOption(OptionSpec.builder("--no-external").description("全部自托管").build());
        scan.addOption(OptionSpec.builder("--details").description("展开逐文件记录").build());
        bind(root, scan, Action.SCAN);
        CommandSpec build = spec("build", "生成签名快照并从磁盘复验，不发布");
        OPTIONS.forEach((option, key) -> build.addOption(OptionSpec.builder(option).type(String.class)
                .paramLabel("<值>").description("临时覆盖 " + key).build()));
        build.addOption(OptionSpec.builder("--offline").description("禁止联网").build());
        build.addOption(OptionSpec.builder("--no-external").description("全部自托管").build());
        build.addOption(OptionSpec.builder("--details").description("展开逐文件记录").build());
        for (var command : List.of(scan, build)) {
            proxyOption(command);
            command.addOption(OptionSpec.builder("--refresh").description("忽略来源缓存，重新查询平台").build());
        }
        build.addOption(OptionSpec.builder("--allow-unchanged").description("即使业务内容相同也生成新候选").build());
        build.addOption(OptionSpec.builder("--fast").description("按路径、大小和修改时间复用摘要").build());
        bind(root, build, Action.BUILD);
        var sync = spec("sync", "检查团队发布的版本，列出本地修改和需要选择的文件");
        sync.addOption(OptionSpec.builder("--target").type(String.class).paramLabel("<目标>").description("选择项目目标").build());
        sync.addOption(OptionSpec.builder("--input").type(String.class).paramLabel("<目录>").description("指定本次同步的输入目录").build());
        sync.addOption(OptionSpec.builder("--apply").description("备份后应用已检查的同步计划").build());
        sync.addOption(OptionSpec.builder("--restore").type(String.class).paramLabel("<备份编号>").description("撤销最近的同步或恢复已中断的本地操作").build());
        sync.addOption(OptionSpec.builder("--plan").type(String.class).paramLabel("<摘要>").description("上一次 sync 返回的计划摘要").build());
        sync.addOption(OptionSpec.builder("--detail").type(String.class).paramLabel("<编号>").description("只读对比小型配置的常用开关和数值").build());
        sync.addOption(OptionSpec.builder("--resolve").type(String.class).paramLabel("<编号=选择,…>")
                .description("逐项选择 local 保留本地或 remote 采用团队版，例如 1=local,3=remote").build());
        proxyOption(sync);
        timeoutOptions(sync);
        bind(root, sync, Action.SYNC);
        release(root, Action.VERIFY, "verify", "独立复验目标签名和对象");
        release(root, Action.DIFF, "diff", "离线对比已验证发布历史");
        release(root, Action.STATUS, "status", "只读检查本地、存储和公开地址");
        release(root, Action.PUBLISH, "publish", "发布已有签名产物，或继续同一事务");
        CommandSpec config = spec("config", "只读检查项目配置");
        for (String name : List.of("validate", "show")) {
            CommandSpec leaf = spec(name, name.equals("show") ? "展示合并后的脱敏配置" : "校验 TOML 和配置规则");
            timeoutOptions(leaf);
            OPTIONS.forEach((option, key) -> leaf.addOption(OptionSpec.builder(option).type(String.class)
                    .paramLabel("<值>").description("临时覆盖 " + key).build()));
            bind(config, leaf, name.equals("show") ? Action.SHOW : Action.VALIDATE);
        }
        root.addSubcommand("config", config);
    }

    /// 发布开关只对正式发布命令可见，离线差异不接受网络参数。
    private void release(CommandSpec root, Action action, String name, String description) {
        var check = spec(name, description);
        check.addOption(OptionSpec.builder("--target").type(String.class).paramLabel("<目标>").description("选择项目目标").build());
        check.addOption(OptionSpec.builder("--output").type(String.class).paramLabel("<目录>").description("覆盖输出根目录").build());
        if (action == Action.PUBLISH)
            check.addOption(OptionSpec.builder("--dry-run").description("仅读取并计算上传计划").build());
        if (action == Action.VERIFY)
            check.addOption(OptionSpec.builder("--remote").description("额外下载并核对公开元数据和所有来源").build());
        if (action != Action.DIFF) {
            timeoutOptions(check);
            proxyOption(check);
        }
        bind(root, check, action);
    }

    /// 未绑定动作的命令即使配置和候选有效也只能返回参数错误。
    int run(CommandSpec spec, Path file, Map<String, String> flags, @Nullable InetSocketAddress proxy) {
        @Nullable Action action = actions.get(spec);
        if (action == null)
            return output.invalid();
        Map<String, String> overrides = new HashMap<>();
        for (var entry : TIMEOUTS.entrySet()) {
            @Nullable String value = flags.get(entry.getKey());
            if (value == null)
                continue;
            try {
                if (Integer.parseInt(value) < 1)
                    throw new NumberFormatException();
            } catch (NumberFormatException e) {
                return output.finish(2, "INVALID_ARGUMENT", null, List.of(entry.getKey() + " 需要 1 至 2147483647 之间的整数秒数"));
            }
            overrides.put(entry.getValue(), value);
        }
        OPTIONS.forEach((option, path) -> {
            if (flags.containsKey(option))
                overrides.put(path, flags.get(option));
        });
        Configuration config = new Configuration();
        boolean publicOnly = switch (action) {
            case INSTANCE, SYNC, VERIFY, DIFF, STATUS, PUBLISH -> true;
            case SCAN, BUILD, SHOW, VALIDATE -> false;
        };
        JsonObject result = config.load(file, overrides, publicOnly);
        if (flags.containsKey("--refresh") && (flags.containsKey("--offline") || flags.containsKey("--no-external")))
            return output.invalid();
        boolean configuration = action == Action.SHOW || action == Action.VALIDATE;
        if (configuration)
            output.warnings.addAll(config.warnings());
        var problems = config.errors(configuration && flags.containsKey("--strict"));
        if (!problems.isEmpty())
            return output.finish(3, "CONFIG_INVALID", null, problems);
        if (action == Action.INSTANCE)
            return instance(file, result, flags);
        if (action == Action.SHOW || action == Action.VALIDATE)
            return output.success(action == Action.SHOW ? Configuration.display(result) : Map.of("valid", true));
        boolean scan = action == Action.SCAN || action == Action.BUILD;
        try {
            config.settings.apply(file, result, overrides, scan || action == Action.SYNC);
        } catch (VersionConflict e) {
            return output.conflict(e);
        } catch (IOException | GeneralSecurityException e) {
            return output.finish(6, "VERIFICATION_FAILED", null, List.of("请核对项目的同步记录、可信公钥和历史清单。"));
        }
        if (scan)
            return scan(file, result, flags, proxy, config.settings, action == Action.BUILD);
        return check(action, file, result, config, flags, proxy);
    }

    /// 在本机配置测试输入。只读查询与绑定均不依赖存储凭据。
    private int instance(Path file, JsonObject config, Map<String, String> flags) {
        try {
            var binding = new InstanceBinding(file, config);
            var target = new ReleaseTarget(file, config);
            if (flags.containsKey("--unbind"))
                return flags.containsKey("--input") ? output.invalid() : output.success(target.bind(binding, null));
            if (flags.containsKey("--input"))
                return output.success(target.bind(binding, file.resolveSibling(flags.get("--input")).normalize()));
            @Nullable Path bound = binding.read();
            Path root = bound == null ? file.resolveSibling(config.getAsJsonObject("input").get("root").getAsString()).normalize() : bound;
            @Nullable var editor = target.instance(root, bound != null);
            var result = editor == null ? new JsonObject() : editor.describe();
            result.addProperty("bound", bound != null);
            return output.success(result);
        } catch (VersionConflict e) {
            return output.conflict(e);
        } catch (IOException | GeneralSecurityException e) {
            return output.finish(6, "INSTANCE_FAILED", null, List.of("无法读取组包实例或保存绑定。请检查项目公钥、目录和文件权限。"));
        }
    }

    /// 只在同步动作中解析计划摘要、逐项选择与备份编号。
    private int sync(ReleaseTarget target, Path file, JsonObject config, Configuration connections,
                     Map<String, String> flags, @Nullable InetSocketAddress proxy)
            throws IOException, GeneralSecurityException, InterruptedException {
        @Nullable String token = flags.get("--plan");
        @Nullable String restore = flags.get("--restore");
        @Nullable String detail = flags.get("--detail");
        boolean apply = flags.containsKey("--apply");
        if (restore != null && (token != null || !restore.matches("[a-f0-9-]{36}"))
                || detail != null && (apply || !detail.matches("[1-9][0-9]{0,8}"))
                || (apply || detail != null) != (token != null) || token != null && !token.matches("[a-f0-9]{64}")
                || flags.containsKey("--resolve") && !apply)
            return output.finish(2, "INVALID_ARGUMENT", null, List.of("先运行 sync。使用 --plan <摘要> 配合 --detail <编号> 只读对比或 --apply 确认同步。"));
        var choices = new HashMap<Integer, String>();
        if (flags.containsKey("--resolve")) {
            for (String entry : flags.get("--resolve").split(",", -1)) {
                if (!entry.matches("[1-9][0-9]{0,8}=(local|remote)"))
                    return output.invalid();
                String @Unmodifiable [] pair = entry.split("=");
                if (choices.put(Integer.parseInt(pair[0]), pair[1]) != null)
                    return output.invalid();
            }
        }
        var input = new ScanInputs(file, config, environment).request();
        return output.success(target.sync(connections, input, target.options(proxy), path -> {},
                new SyncRequest(false, token, choices, restore, detail == null ? null : Integer.valueOf(detail))));
    }

    /// 对已落盘的产物独立校验，完全绕过扫描、密钥环境变量和报告写入。
    private int check(Action action, Path file, JsonObject config, Configuration connections, Map<String, String> flags,
                      @Nullable InetSocketAddress proxy) {
        try {
            var target = new ReleaseTarget(file, config);
            if (action == Action.SYNC)
                return sync(target, file, config, connections, flags, proxy);
            var checks = target.checks();
            var options = target.options(proxy);
            Publication.Mode mode;
            switch (action) {
                case DIFF -> { return output.success(checks.diff(target.storageOnly)); }
                case VERIFY -> { return output.success(checks.verify(flags.containsKey("--remote"), options)); }
                case STATUS -> mode = Publication.Mode.STATUS;
                case PUBLISH -> mode = flags.containsKey("--dry-run") ? Publication.Mode.PREVIEW : Publication.Mode.PUBLISH;
                default -> { return output.invalid(); }
            }
            var data = target.publish(connections, checks, mode, options, null);
            if (data.has("publicPending")) {
                String detail = data.has("publicError") ? data.getAsJsonObject("publicError").get("message").getAsString()
                        : "公开复验未通过";
                return output.finish(10, "PUBLIC_PENDING", data, List.of("已存储。" + detail + "。检查公开目录后重试同一产物"));
            }
            return output.success(data);
        } catch (ReleaseTarget.Failure e) {
            return output.finish(e.exit, e.code, null, List.of(Objects.requireNonNull(e.getMessage())));
        } catch (RemoteFailure.Unavailable e) {
            return output.finish(8, "REMOTE_UNAVAILABLE", null, List.of(e.getMessage()), e.failure);
        } catch (RemoteFailure.Mismatch e) {
            return output.finish(6, "VERIFICATION_FAILED", null, List.of(e.getMessage()), e.failure);
        } catch (VersionConflict e) {
            return output.conflict(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return output.finish(130, "INTERRUPTED", null, List.of("检查已中断"));
        } catch (IOException | GeneralSecurityException | SecurityException e) {
            return output.finish(6, "VERIFICATION_FAILED", null, List.of("请核对签名、公钥、订阅目录、历史和文件完整性"));
        }
    }

    /// 扫描失败时也返回已写入的报告位置。
    private int scan(Path file, JsonObject config, Map<String, String> flags, @Nullable InetSocketAddress proxy,
                     ProjectSettings settings, boolean build) {
        try {
            if (flags.containsKey("--no-external"))
                config.getAsJsonObject("sources").getAsJsonArray("force_local").add("**");
            List<String> errors = new ArrayList<>();
            settings.selectFiles(file, config, false);
            @Nullable JsonObject result = new ScanCommand(file, config, build, flags.keySet(), proxy, settings,
                    new ScanInputs(file, config, environment)).run(path -> {
                if (flags.containsKey("--verbose"))
                    output.err.println("扫描 " + path);
            }, output.warnings, errors, flags.containsKey("--strict"), flags.containsKey("--details"));
            if (result == null)
                return output.finish(12, "WORK_LOCKED", null, List.of("工作目录已被占用"));
            if (build && errors.isEmpty())
                return output.success(result);
            if (!output.json && !flags.containsKey("--details"))
                output.out.printf("候选 %d 个，共 %d 字节，Mod %d 个，排除 %d 项。%n报告 %s%n",
                        result.get("fileCount").getAsLong(), result.get("totalBytes").getAsLong(),
                        result.get("modCount").getAsLong(), result.get("excludedCount").getAsLong(),
                        result.get("report").getAsString());
            return output.finish(errors.isEmpty() ? 0 : 4, "SCAN_FAILED",
                    output.json || flags.containsKey("--details") ? result : null, errors);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return output.finish(130, "INTERRUPTED", null, List.of("操作已中断"));
        } catch (VersionConflict e) {
            return output.conflict(e);
        } catch (GeneralSecurityException e) {
            return output.finish(6, "SIGNATURE_INVALID", null, List.of("检查签名密钥、可信公钥、订阅地址和落盘内容"));
        } catch (IOException | SecurityException | InvalidPathException e) {
            if (build)
                return output.finish(5, "BUILD_FAILED", null, List.of("构建失败，请检查文件变化、清单大小、目录归属及权限"));
            return output.finish(4, "SCAN_IO", null, List.of("请检查输入与工作目录隔离、路径安全及读写权限"));
        }
    }
}
