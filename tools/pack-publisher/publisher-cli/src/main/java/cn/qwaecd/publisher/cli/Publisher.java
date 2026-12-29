package cn.qwaecd.publisher.cli;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import cn.qwaecd.publisher.core.HandoffArchive;
import cn.qwaecd.publisher.core.RemoteFailure;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.Model.PositionalParamSpec;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;

import static java.nio.charset.StandardCharsets.UTF_8;

/// 默认非交互命令入口。项目交接支持终端隐藏输入，web 显式启动本机界面。
@NotNullByDefault
public final class Publisher {
    /// 业务结果保留失败时的空 data。
    private static final Gson JSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    /// 人类可读的配置及字段说明。
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /// 可在配置命令临时覆盖的字段。
    private static final @Unmodifiable Map<String, String> OPTIONS = Map.of(
            "--version", "pack.version", "--target", "publish.target", "--input", "input.root",
            "--output", "output.directory", "--changelog-file", "pack.changelog_file");

    /// 只覆盖公开请求，不改变上传 SDK 的超时。
    private static final @Unmodifiable Map<String, String> TIMEOUTS = Map.of(
            "--connect-timeout-seconds", "verify.connect_timeout_seconds",
            "--request-timeout-seconds", "verify.request_timeout_seconds",
            "--read-timeout-seconds", "verify.read_timeout_seconds");

    /// 离线主题白名单，禁止按输入任意读取类路径。
    private static final @Unmodifiable List<String> TOPICS = List.of(
            "index", "quick-start", "config", "filters", "mods", "sources", "signing", "storage/local", "storage/cos",
            "publishing", "recovery", "commands/publish", "commands/status", "commands/inspect",
            "agent-guide", "commands/init", "commands/config", "commands/scan", "commands/build", "commands/keygen",
            "commands/handoff", "commands/instance", "commands/sync", "commands/verify", "commands/diff", "commands/web", "config-schema", "json");

    /// 计时起点。
    private final long start = System.nanoTime();

    /// 正常输出。
    private final PrintWriter out;

    /// 诊断输出。
    private final PrintWriter err;

    /// 命令名仅来自已识别的命令。
    private String command = "publisher";

    /// 参数解析失败时仍可请求机器输出。
    private boolean json;

    /// 汇总本次配置警告。
    private final List<String> warnings = new ArrayList<>();

    /// 构造可重定向的命令会话。
    Publisher(PrintWriter out, PrintWriter err) {
        this.out = out;
        this.err = err;
    }

    /// 从当前控制台获取字符集，不修改终端代码页或 JVM 默认编码。
    public static void main(String @Unmodifiable [] args) {
        @Nullable var console = System.console();
        System.exit(execute(System.out, System.err, console == null ? null : console.charset(), args));
    }

    /// 人工阅读的文本跟随控制台，重定向和 JSON 会话保持 UTF-8。
    static int execute(OutputStream out, OutputStream err, @Nullable Charset consoleCharset, String @Unmodifiable ... args) {
        Charset charset = consoleCharset == null || requestsJson(args) ? UTF_8 : consoleCharset;
        var cli = new Publisher(new PrintWriter(out, true, charset), new PrintWriter(err, true, charset));
        return cli.run(args);
    }

    /// 在解析参数前识别任意层级的 --json，保证参数错误也使用相同的输出格式和编码。
    private static boolean requestsJson(String @Unmodifiable [] args) {
        return Arrays.asList(args).contains("--json");
    }

    /// 公共选项允许放在命令路径任意层级。
    private static CommandSpec spec(String name, String description) {
        CommandSpec spec = CommandSpec.create().name(name);
        spec.usageMessage().description(description).synopsisHeading("用法：")
                .commandListHeading("命令：%n").optionListHeading("选项：%n")
                .parameterListHeading("参数：%n").synopsisSubcommandLabel("命令")
                .abbreviateSynopsis(true);
        spec.addOption(OptionSpec.builder("--help", "-h").usageHelp(true).description("显示帮助").build());
        boolean web = name.equals("web");
        spec.addOption(OptionSpec.builder("--json").hidden(web).description("输出单个 JSON 文档").build());
        spec.addOption(OptionSpec.builder("--strict").hidden(web).description("将业务警告升级为失败").build());
        spec.addOption(OptionSpec.builder("--quiet").hidden(web).description("隐藏普通进度").build());
        spec.addOption(OptionSpec.builder("--verbose").description("显示操作过程").build());
        spec.addOption(OptionSpec.builder("--debug").description("增加脱敏诊断").build());
        spec.addOption(OptionSpec.builder("--no-color").description("关闭颜色").build());
        if (!name.equals("import"))
            spec.addOption(OptionSpec.builder("--config").type(String.class).paramLabel("<文件>")
                    .description("项目配置，默认 publisher.toml").build());
        return spec;
    }

    /// 不支持代理认证和 URL 其他部分，避免秘密进入命令、配置和日志。
    private static InetSocketAddress proxyAddress(String value) {
        var uri = URI.create(value);
        if (!"http".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getPort() < 1 || uri.getPort() > 65535 || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/")))
            throw new IllegalArgumentException("INVALID_PROXY");
        return InetSocketAddress.createUnresolved(uri.getHost(), uri.getPort());
    }

    /// 单次命令的代理参数，避免全局 JVM 属性影响其他调用。
    private static void proxyOption(CommandSpec spec) {
        spec.addOption(OptionSpec.builder("--proxy").type(String.class).paramLabel("<http://主机:端口>")
                .description("本次命令使用的 HTTP 代理，不支持用户名、密码或路径").build());
    }

    /// 配置预览和公开校验共用秒数覆盖项。
    private static void timeoutOptions(CommandSpec spec) {
        TIMEOUTS.forEach((option, path) -> spec.addOption(OptionSpec.builder(option).type(String.class)
                .paramLabel("<正整数>").description("临时覆盖 " + path).build()));
    }

    /// 根版本与配置覆盖版本分属不同命令。
    private static CommandLine parser() {
        CommandSpec root = spec("publisher", "整合包发布工具。离线操作指南见 docs agent-guide。");
        proxyOption(root);
        root.addOption(OptionSpec.builder("--version").description("显示工具版本").build());
        root.addSubcommand("init", spec("init", "创建项目模板，不覆盖已有文件"));
        CommandSpec web = spec("web", "启动本机发布界面，使用浏览器操作。仅供本人使用，不要转发配对码");
        web.addOption(OptionSpec.builder("--no-open").description("仅显示本机地址和配对码，不自动打开浏览器").build());
        web.addOption(OptionSpec.builder("--input").type(String.class).paramLabel("<交接包>")
                .description("可导入的交接包，默认 project.zip").build());
        web.addOption(OptionSpec.builder("--output").type(String.class).paramLabel("<新目录>")
                .description("交接项目的新目录，默认在交接包旁创建 project，不覆盖已有目录").build());
        web.addOption(OptionSpec.builder("--target").type(String.class).paramLabel("<目标>")
                .description("首次打开项目时选择的目标").build());
        web.addOption(OptionSpec.builder("--instance").type(String.class).paramLabel("<实例或游戏目录>")
                .description("供页面识别组包实例，确认绑定后才切换输入").build());
        proxyOption(web);
        root.addSubcommand("web", web);
        var instance = spec("instance", "查看或绑定测试组包实例。先在开发版启动器的实例设置中开启组包模式");
        instance.addOption(OptionSpec.builder("--target").type(String.class).paramLabel("<目标>").description("选择测试目标").build());
        instance.addOption(OptionSpec.builder("--input").type(String.class).paramLabel("<实例目录>").description("核验后绑定此实例供扫描、同步和打包使用").build());
        instance.addOption(OptionSpec.builder("--unbind").description("恢复项目原输入，保留实例和备份").build());
        root.addSubcommand("instance", instance);
        CommandSpec scan = spec("scan", "扫描、按配置匹配平台来源并写入逐文件报告");
        scan.addOption(OptionSpec.builder("--input").type(String.class).paramLabel("<目录>").description("覆盖输入目录").build());
        scan.addOption(OptionSpec.builder("--target").type(String.class).paramLabel("<目标>").description("选择输入所属的目标").build());
        scan.addOption(OptionSpec.builder("--offline").description("禁止联网，允许复用来源缓存").build());
        scan.addOption(OptionSpec.builder("--no-external").description("全部自托管").build());
        scan.addOption(OptionSpec.builder("--details").description("展开逐文件记录").build());
        root.addSubcommand("scan", scan);
        CommandSpec keygen = spec("keygen", "新建独立 Ed25519 密钥对，不覆盖已有文件");
        keygen.addOption(OptionSpec.builder("--output").type(String.class).required(true)
                .paramLabel("<目录>").description("密钥输出目录").build());
        root.addSubcommand("keygen", keygen);
        CommandSpec handoff = spec("handoff", "交接可编辑项目、签名私钥和所选目标的存储凭据，仅限授权发布人");
        for (String action : List.of("export", "import")) {
            boolean exporting = action.equals("export");
            var leaf = spec(action, exporting ? "加密导出项目、签名私钥和所选连接的实际凭据，仅交给授权发布人" : "验证交接包并恢复到新目录");
            if (exporting) {
                leaf.addOption(OptionSpec.builder("--target").type(String.class).paramLabel("<目标>")
                        .description("选择发布目标，默认使用 publish.target").build());
            } else {
                leaf.addOption(OptionSpec.builder("--input").type(String.class).paramLabel("<交接包>")
                        .description("完整交接包或解压后的 project.zip，默认 project.zip").build());
                leaf.addOption(OptionSpec.builder("--fingerprint").type(String.class).paramLabel("<SHA-256>")
                        .description("核对独立渠道取得的 64 位十六进制签名公钥指纹").build());
            }
            leaf.addOption(OptionSpec.builder("--output").type(String.class).required(exporting)
                    .paramLabel(exporting ? "<新文件.zip>" : "<新目录>")
                    .description(exporting ? "创建交接包，不覆盖已有文件" : "默认 project，私钥和存储凭据将以明文恢复").build());
            leaf.addOption(OptionSpec.builder("--prompt").description("强制在终端隐藏输入至少 "
                    + HandoffArchive.MIN_PASSWORD_LENGTH + " 个字符的口令，与 --json、--password-env 互斥").build());
            leaf.addOption(OptionSpec.builder("--password-env").type(String.class).paramLabel("<变量名>")
                    .description("口令变量名，默认 PACK_HANDOFF_PASSWORD，未设置时在交互终端提示").build());
            handoff.addSubcommand(action, leaf);
        }
        root.addSubcommand("handoff", handoff);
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
        root.addSubcommand("build", build);
        CommandSpec inspect = spec("inspect", "离线查看清单，提供公钥和订阅目录时验签");
        inspect.addPositional(PositionalParamSpec.builder().index("0").type(String.class).paramLabel("<目录>").build());
        inspect.addOption(OptionSpec.builder("--public-key").type(String.class).description("可信公钥文件").build());
        inspect.addOption(OptionSpec.builder("--public-url").type(String.class).description("签名绑定的公开目录").build());
        root.addSubcommand("inspect", inspect);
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
        root.addSubcommand("sync", sync);
        for (String name : List.of("verify", "diff", "publish", "status")) {
            CommandSpec check = spec(name, switch (name) {
                case "publish" -> "发布已有签名产物，或继续同一事务";
                case "status" -> "只读检查本地、存储和公开地址";
                case "verify" -> "独立复验目标签名和对象";
                default -> "离线对比已验证发布历史";
            });
            check.addOption(OptionSpec.builder("--target").type(String.class).paramLabel("<目标>").description("选择项目目标").build());
            check.addOption(OptionSpec.builder("--output").type(String.class).paramLabel("<目录>").description("覆盖输出根目录").build());
            if (name.equals("publish"))
                check.addOption(OptionSpec.builder("--dry-run").description("仅读取并计算上传计划").build());
            if (name.equals("verify"))
                check.addOption(OptionSpec.builder("--remote").description("额外下载并核对公开元数据和所有来源").build());
            if (!name.equals("diff")) {
                timeoutOptions(check);
                proxyOption(check);
            }
            root.addSubcommand(name, check);
        }
        CommandSpec config = spec("config", "只读检查项目配置");
        for (String name : List.of("validate", "show")) {
            CommandSpec leaf = spec(name, name.equals("show") ? "展示合并后的脱敏配置" : "校验 TOML 和配置规则");
            timeoutOptions(leaf);
            OPTIONS.forEach((option, key) -> leaf.addOption(OptionSpec.builder(option).type(String.class)
                    .paramLabel("<值>").description("临时覆盖 " + key).build()));
            config.addSubcommand(name, leaf);
        }
        root.addSubcommand("config", config);
        CommandSpec docs = spec("docs", "查看内置中文文档");
        docs.addOption(OptionSpec.builder("--all").description("输出全部主题").build());
        docs.addPositional(PositionalParamSpec.builder().index("0").arity("0..1").type(String.class)
                .paramLabel("<主题>").description("例如 agent-guide").build());
        root.addSubcommand("docs", docs);
        return new CommandLine(root).setExpandAtFiles(false).setTrimQuotes(false);
    }

    /// 收集跨层级选项，拒绝重复声明和未指定值。
    int run(String @Unmodifiable ... args) {
        json = requestsJson(args);
        try {
            CommandLine cli = parser();
            var parsed = cli.parseArgs(args);
            Map<String, String> flags = new HashMap<>();
            while (true) {
                for (OptionSpec option : parsed.matchedOptions()) {
                    String name = option.longestName();
                    String value = option.getValue().toString();
                    if (value.isBlank() || flags.putIfAbsent(name, value) != null)
                        return invalid();
                }
                if (!parsed.hasSubcommand())
                    break;
                parsed = parsed.subcommand();
                command = parsed.commandSpec().qualifiedName().substring("publisher ".length());
            }
            if (flags.containsKey("--quiet") && flags.containsKey("--verbose"))
                return invalid();
            if (args.length == 0 || flags.containsKey("--help"))
                return success(parsed.commandSpec().commandLine().getUsageMessage(CommandLine.Help.Ansi.OFF)
                        .replace("[OPTIONS]", "[选项]").stripTrailing());
            if (flags.containsKey("--debug"))
                err.println("调试：命令 " + command + "，已启用输出脱敏");
            @Nullable InetSocketAddress proxy = null;
            if (flags.containsKey("--proxy")) {
                if (!List.of("scan", "build", "verify", "publish", "status", "web", "sync").contains(command))
                    return invalid();
                try {
                    proxy = proxyAddress(flags.get("--proxy"));
                } catch (IllegalArgumentException e) {
                    return finish(2, "INVALID_ARGUMENT", null, List.of("--proxy 需要 http://主机:端口，不能包含凭据、路径或查询参数"));
                }
            }
            if (command.equals("verify") && !flags.containsKey("--remote")
                    && (proxy != null || TIMEOUTS.keySet().stream().anyMatch(flags::containsKey)))
                return finish(2, "INVALID_ARGUMENT", null, List.of("verify 使用网络参数时需要 --remote"));
            if (command.equals("publisher")) {
                if (!flags.containsKey("--version"))
                    return invalid();
                return success("publisher " + Objects.requireNonNullElse(
                        Publisher.class.getPackage().getImplementationVersion(), "dev"));
            }
            if (cli.getParseResult().hasMatchedOption("--version"))
                return invalid();
            if (command.equals("web")) {
                if (json || flags.containsKey("--strict") || flags.containsKey("--quiet"))
                    return finish(2, "INVALID_ARGUMENT", null, List.of("web 是本机交互界面，不支持 --json、--strict 或 --quiet"));
                try (var server = new WebServer(new WebFlow(flags, proxy))) {
                    server.serve(out, flags.containsKey("--no-open"));
                    return 0;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return finish(130, "INTERRUPTED", null, List.of("本机发布界面已停止"));
                } catch (IOException | SecurityException e) {
                    return finish(1, "WEB_START_FAILED", null, List.of("无法启动本机发布界面，请检查本机回环网络和运行权限"));
                }
            }
            if (command.equals("handoff"))
                return invalid();
            if (command.equals("handoff export") || command.equals("handoff import"))
                return handoff(flags);
            if (command.equals("keygen")) {
                try {
                    return success(cn.qwaecd.publisher.core.PackKeys.generate(
                            Path.of(flags.get("--output")).toAbsolutePath().normalize()));
                } catch (IOException | java.security.GeneralSecurityException | SecurityException e) {
                    return finish(6, "KEYGEN_FAILED", null, List.of("密钥生成失败，请检查目录权限和已有文件"));
                }
            }
            if (command.equals("inspect")) {
                @Nullable String url = flags.get("--public-url");
                @Nullable String key = flags.get("--public-key");
                if ((key == null) != (url == null) || url != null && !Configuration.directory(url, true))
                    return invalid();
                try {
                    return success(cn.qwaecd.publisher.core.SnapshotChecks.inspect(
                            Path.of(parsed.matchedPositionalValue(0, "")).toAbsolutePath().normalize(),
                            key == null ? null : Path.of(key).toAbsolutePath().normalize(), url));
                } catch (IOException | java.security.GeneralSecurityException e) {
                    return finish(6, "INSPECT_FAILED", null, List.of("无法读取清单或签名验证失败"));
                }
            }
            if (command.equals("docs"))
                return docs(parsed.matchedPositionalValue(0, ""), flags.containsKey("--all"));
            if (command.equals("config"))
                return invalid();
            Path file = Path.of(flags.getOrDefault("--config", "publisher.toml")).toAbsolutePath().normalize();
            if (flags.containsKey("--verbose"))
                err.println(command.equals("init") ? "创建配置模板" : "检查配置与存储引用");
            if (command.equals("init")) {
                Files.writeString(file, resource("publisher.toml"), UTF_8, StandardOpenOption.CREATE_NEW);
                return success("已创建项目配置模板");
            }
            Map<String, String> overrides = new HashMap<>();
            for (var entry : TIMEOUTS.entrySet()) {
                @Nullable String value = flags.get(entry.getKey());
                if (value == null)
                    continue;
                try {
                    if (Integer.parseInt(value) < 1)
                        throw new NumberFormatException();
                } catch (NumberFormatException e) {
                    return finish(2, "INVALID_ARGUMENT", null, List.of(entry.getKey() + " 需要 1 至 2147483647 之间的整数秒数"));
                }
                overrides.put(entry.getValue(), value);
            }
            OPTIONS.forEach((option, path) -> {
                if (flags.containsKey(option))
                    overrides.put(path, flags.get(option));
            });
            Configuration config = new Configuration();
            boolean checking = List.of("verify", "diff", "status", "publish", "sync", "instance").contains(command);
            JsonObject result = config.load(file, overrides, checking);
            if (flags.containsKey("--refresh") && (flags.containsKey("--offline") || flags.containsKey("--no-external")))
                return invalid();
            if (command.startsWith("config "))
                warnings.addAll(config.warnings);
            if (command.startsWith("config ") && flags.containsKey("--strict") && !warnings.isEmpty())
                config.errors.add("严格模式不允许上述警告");
            if (!config.errors.isEmpty())
                return finish(3, "CONFIG_INVALID", null, config.errors);
            if (command.equals("instance"))
                return instance(file, result, flags);
            if (checking || command.equals("scan") || command.equals("build")) {
                try {
                    config.settings.apply(file, result, overrides, !checking || command.equals("sync"));
                } catch (cn.qwaecd.publisher.core.VersionConflict e) {
                    return conflict(e);
                } catch (IOException | java.security.GeneralSecurityException e) {
                    return finish(6, "VERIFICATION_FAILED", null, List.of("请核对项目的同步记录、可信公钥和历史清单。"));
                }
            }
            if (checking)
                return check(file, result, config, flags, proxy);
            if (command.equals("scan") || command.equals("build"))
                return scan(file, result, flags, proxy, config.settings);
            return success(command.equals("config show") ? Configuration.display(result) : Map.of("valid", true));
        } catch (CommandLine.ParameterException | InvalidPathException e) {
            return invalid();
        } catch (FileAlreadyExistsException e) {
            return finish(3, "CONFIG_EXISTS", null, List.of("配置已存在，拒绝覆盖"));
        } catch (IOException | SecurityException e) {
            return finish(3, "CONFIG_WRITE_FAILED", null, List.of("无法写入配置，请检查目录与权限"));
        } catch (RuntimeException e) {
            return finish(1, "INTERNAL_ERROR", null, List.of("工具内部错误"));
        }
    }

    /// 在本机配置测试输入。只读查询与绑定均不依赖存储凭据。
    private int instance(Path file, JsonObject config, Map<String, String> flags) {
        try {
            var binding = new InstanceBinding(file, config);
            var target = new ReleaseTarget(file, config);
            if (flags.containsKey("--unbind"))
                return flags.containsKey("--input") ? invalid() : success(binding.change(target, null));
            if (flags.containsKey("--input"))
                return success(binding.change(target, file.resolveSibling(flags.get("--input")).normalize()));
            @Nullable Path bound = binding.read();
            Path root = bound == null ? file.resolveSibling(config.getAsJsonObject("input").get("root").getAsString()).normalize() : bound;
            @Nullable var editor = target.instance(root, bound != null);
            var result = editor == null ? new JsonObject() : editor.describe();
            result.addProperty("bound", bound != null);
            return success(result);
        } catch (cn.qwaecd.publisher.core.VersionConflict e) {
            return conflict(e);
        } catch (IOException | java.security.GeneralSecurityException e) {
            return finish(6, "INSTANCE_FAILED", null, List.of("无法读取组包实例或保存绑定。请检查项目公钥、目录和文件权限。"));
        }
    }

    /// 对已落盘的产物独立校验，完全绕过扫描、密钥环境变量和报告写入。
    private int check(Path file, JsonObject config, Configuration connections, Map<String, String> flags,
                      @Nullable InetSocketAddress proxy) {
        try {
            var target = new ReleaseTarget(file, config);
            if (command.equals("sync")) {
                @Nullable String token = flags.get("--plan");
                @Nullable String restore = flags.get("--restore");
                @Nullable String detail = flags.get("--detail");
                boolean apply = flags.containsKey("--apply");
                if (restore != null && (token != null || !restore.matches("[a-f0-9-]{36}"))
                        || detail != null && (apply || !detail.matches("[1-9][0-9]{0,8}"))
                        || (apply || detail != null) != (token != null) || token != null && !token.matches("[a-f0-9]{64}")
                        || flags.containsKey("--resolve") && !apply)
                    return finish(2, "INVALID_ARGUMENT", null, List.of("先运行 sync。使用 --plan <摘要> 配合 --detail <编号> 只读对比或 --apply 确认同步。"));
                var choices = new HashMap<Integer, String>();
                if (flags.containsKey("--resolve")) {
                    for (String entry : flags.get("--resolve").split(",", -1)) {
                        if (!entry.matches("[1-9][0-9]{0,8}=(local|remote)"))
                            return invalid();
                        String @Unmodifiable [] pair = entry.split("=");
                        if (choices.put(Integer.parseInt(pair[0]), pair[1]) != null)
                            return invalid();
                    }
                }
                var input = new ScanCommand(file, config, false, Set.of(), proxy).request();
                return success(target.sync(connections, input, target.options(proxy), path -> {},
                        new SyncRequest(false, token, choices, restore, detail == null ? null : Integer.valueOf(detail))));
            }
            var checks = target.checks();
            if (command.equals("diff"))
                return success(checks.diff(target.storageOnly));
            var options = target.options(proxy);
            if (command.equals("verify"))
                return success(checks.verify(flags.containsKey("--remote"), options));
            var data = target.publish(connections, checks, command.equals("status"), flags.containsKey("--dry-run"), options, null);
            if (data.has("publicPending")) {
                String detail = data.has("publicError") ? data.getAsJsonObject("publicError").get("message").getAsString()
                        : "公开复验未通过";
                return finish(10, "PUBLIC_PENDING", data, List.of("已存储。" + detail + "。检查公开目录后重试同一产物"));
            }
            return success(data);
        } catch (ReleaseTarget.Failure e) {
            return finish(e.exit, e.code, null, List.of(Objects.requireNonNull(e.getMessage())));
        } catch (RemoteFailure.Unavailable e) {
            return finish(8, "REMOTE_UNAVAILABLE", null, List.of(e.getMessage()), e.failure);
        } catch (RemoteFailure.Mismatch e) {
            return finish(6, "VERIFICATION_FAILED", null, List.of(e.getMessage()), e.failure);
        } catch (cn.qwaecd.publisher.core.VersionConflict e) {
            return conflict(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return finish(130, "INTERRUPTED", null, List.of("检查已中断"));
        } catch (IOException | java.security.GeneralSecurityException | SecurityException e) {
            return finish(6, "VERIFICATION_FAILED", null, List.of("请核对签名、公钥、订阅目录、历史和文件完整性"));
        }
    }

    /// 扫描失败时也返回已写入的报告位置。
    private int scan(Path file, JsonObject config, Map<String, String> flags, @Nullable InetSocketAddress proxy,
                     ProjectSettings settings) {
        try {
            if (flags.containsKey("--no-external"))
                config.getAsJsonObject("sources").getAsJsonArray("force_local").add("**");
            List<String> errors = new ArrayList<>();
            settings.selectFiles(file, config, false);
            @Nullable JsonObject result = new ScanCommand(file, config, command.equals("build"), flags.keySet(), proxy, settings).run(path -> {
                if (flags.containsKey("--verbose"))
                    err.println("扫描 " + path);
            }, warnings, errors, flags.containsKey("--strict"), flags.containsKey("--details"));
            if (result == null)
                return finish(12, "WORK_LOCKED", null, List.of("工作目录已被占用"));
            if (command.equals("build") && errors.isEmpty())
                return success(result);
            if (!json && !flags.containsKey("--details"))
                out.printf("候选 %d 个，共 %d 字节，Mod %d 个，排除 %d 项。%n报告 %s%n",
                        result.get("fileCount").getAsLong(), result.get("totalBytes").getAsLong(),
                        result.get("modCount").getAsLong(), result.get("excludedCount").getAsLong(),
                        result.get("report").getAsString());
            return finish(errors.isEmpty() ? 0 : 4, "SCAN_FAILED",
                    json || flags.containsKey("--details") ? result : null, errors);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return finish(130, "INTERRUPTED", null, List.of("操作已中断"));
        } catch (cn.qwaecd.publisher.core.VersionConflict e) {
            return conflict(e);
        } catch (java.security.GeneralSecurityException e) {
            return finish(6, "SIGNATURE_INVALID", null, List.of("检查签名密钥、可信公钥、订阅地址和落盘内容"));
        } catch (IOException | SecurityException | InvalidPathException e) {
            if (command.equals("build"))
                return finish(5, "BUILD_FAILED", null, List.of("构建失败，请检查文件变化、清单大小、目录归属及权限"));
            return finish(4, "SCAN_IO", null, List.of("请检查输入与工作目录隔离、路径安全及读写权限"));
        }
    }

    /// 明确区分未完成事务和序号冲突。
    private int conflict(cn.qwaecd.publisher.core.VersionConflict e) {
        if ("TRANSACTION_PENDING".equals(e.getMessage()))
            return finish(11, "TRANSACTION_PENDING", null, List.of("存在未完成事务，不能替换候选"));
        String code = Objects.requireNonNull(e.getMessage());
        if (code.startsWith("SYNC_"))
            return finish(7, code, null, List.of(SyncRequest.message(e) + " 使用 sync 检查本机项目。"));
        if (code.equals("REVISION_CONFLICT"))
            return finish(7, code, null, List.of("序号已用或落后。请运行 sync 核对团队版本，合入更新后重新打包。"));
        return finish(7, java.util.Objects.requireNonNull(e.getMessage()), null, List.of("订阅身份、组件或已用序号冲突"));
    }

    /// 仅加载随 JAR 发行的固定资源。
    private static String resource(String path) {
        try (var stream = Objects.requireNonNull(Publisher.class.getResourceAsStream("/" + path))) {
            return new String(stream.readAllBytes(), UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /// 字段规范从解析器导出，省略无默认值的 default 键。
    private static JsonObject schema() {
        return PRETTY.toJsonTree(Map.of("configVersion", 1, "fields", Field.ALL)).getAsJsonObject();
    }

    /// 支持索引、单主题及完整离线文本。
    private int docs(String topic, boolean all) {
        if (all && !topic.isEmpty() || !topic.isEmpty() && !TOPICS.contains(topic))
            return invalid();
        if (topic.equals("config-schema"))
            return success(schema());
        if (!all && topic.isEmpty())
            return success("文档目录\n" + String.join("\n", TOPICS));
        StringJoiner text = new StringJoiner("\n");
        for (String key : all ? TOPICS : List.of(topic))
            text.add(key.equals("config-schema") ? PRETTY.toJson(schema()) : resource("docs/" + key + ".md"));
        return success(text.toString().stripTrailing());
    }

    /// 从受控环境或交互终端获取口令，导出时要求重复确认。所有路径都清除口令缓冲区。
    private int handoff(Map<String, String> flags) {
        boolean exporting = command.equals("handoff export");
        boolean prompt = flags.containsKey("--prompt");
        String variable = flags.getOrDefault("--password-env", "PACK_HANDOFF_PASSWORD");
        @Nullable String expected = flags.get("--fingerprint");
        if (prompt && (json || flags.containsKey("--password-env")) || !variable.matches("[a-zA-Z_][a-zA-Z_0-9]*")
                || expected != null && !expected.matches("[0-9a-fA-F]{64}") || !exporting && flags.containsKey("--config"))
            return invalid();
        Path output = Path.of(flags.getOrDefault("--output", "project")).toAbsolutePath().normalize();
        char @Nullable [] password = null;
        char @Nullable [] confirmation = null;
        try {
            @Nullable String value = prompt ? null : System.getenv(variable);
            @Nullable var console = System.console();
            if (value != null) {
                password = value.toCharArray();
            } else if (!json && !flags.containsKey("--password-env") && console != null) {
                err.print("项目交接口令（至少 " + HandoffArchive.MIN_PASSWORD_LENGTH + " 个字符）：");
                err.flush();
                password = console.readPassword();
                if (exporting && password != null) {
                    err.print("再次输入口令：");
                    err.flush();
                    confirmation = console.readPassword();
                    if (!Arrays.equals(password, confirmation))
                        return finish(2, "HANDOFF_PASSWORD_MISMATCH", null, List.of("两次口令不一致"));
                }
            }
            if (password == null)
                return finish(2, "HANDOFF_PASSWORD_REQUIRED", null, List.of("请在交互终端输入口令或设置交接口令环境变量"));
            if (!HandoffArchive.validPassword(password))
                return finish(2, "HANDOFF_PASSWORD_INVALID", null,
                        List.of("口令至少需要 " + HandoffArchive.MIN_PASSWORD_LENGTH + " 个字符，不能全为空白"));
            boolean strict = flags.containsKey("--strict");
            if (!exporting) {
                Path input = Path.of(flags.getOrDefault("--input", HandoffArchive.PROJECT)).toAbsolutePath().normalize();
                return handoffResult(HandoffCommand.importProject(input, output, password, expected, strict, warnings));
            }
            Path file = Path.of(flags.getOrDefault("--config", "publisher.toml")).toAbsolutePath().normalize();
            var connections = new Configuration();
            JsonObject config = connections.load(file, flags.containsKey("--target")
                    ? Map.of("publish.target", flags.get("--target")) : Map.of(), false);
            warnings.addAll(connections.warnings);
            if (strict && !warnings.isEmpty())
                connections.errors.add("严格模式不允许上述警告");
            if (!connections.errors.isEmpty())
                return finish(3, "CONFIG_INVALID", null, connections.errors);
            connections.settings.apply(file, config, Map.of());
            connections.settings.selectFiles(file, config, false);
            var project = new HandoffCommand(file, config);
            return handoffResult(project.exportProject(output, connections, resource("docs/commands/handoff.md").getBytes(UTF_8),
                    password, strict, warnings));
        } catch (HandoffCommand.FingerprintMismatch e) {
            return finish(6, "HANDOFF_FINGERPRINT_MISMATCH", null, List.of("签名公钥与预期指纹不一致，已停止导入"));
        } catch (HandoffCommand.ScanFailed e) {
            return finish(4, "SCAN_FAILED", null, List.of("交接输入校验失败，请在原项目执行 scan --offline --details 排查"));
        } catch (cn.qwaecd.publisher.core.VersionConflict e) {
            return conflict(e);
        } catch (java.nio.channels.OverlappingFileLockException e) {
            return finish(12, "WORK_LOCKED", null, List.of("工作目录已被占用"));
        } catch (FileAlreadyExistsException e) {
            return finish(6, "HANDOFF_EXISTS", null, List.of("目标已存在，拒绝覆盖文件或目录"));
        } catch (java.nio.file.AccessDeniedException e) {
            if ("COS".equals(e.getFile()))
                return finish(9, "STORAGE_DENIED", null, List.of("请检查所选 COS 连接的凭据环境变量"));
            return finish(6, "HANDOFF_DENIED", null, List.of("请检查交接文件及目录权限"));
        } catch (IOException | java.security.GeneralSecurityException | SecurityException | IllegalArgumentException | java.io.IOError e) {
            return exporting
                    ? finish(6, "HANDOFF_EXPORT_FAILED", null, List.of("检查发行 JAR、签名密钥、发布历史及输出目录隔离和权限"))
                    : finish(6, "HANDOFF_IMPORT_FAILED", null, List.of("检查口令、归档完整性、配置、发布历史及目标目录权限"));
        } finally {
            if (password != null)
                Arrays.fill(password, '\0');
            if (confirmation != null)
                Arrays.fill(confirmation, '\0');
        }
    }

    /// 交接不回显本机路径。人工操作时提醒复核完整归档及保护解密后的敏感文件。
    private int handoffResult(JsonObject data) {
        if (!json) {
            if (data.has("archiveSha256")) {
                out.println("交接包已生成，包含签名私钥和所选目标的存储配置。请通过其他可信渠道传递口令和 archiveSha256。");
            } else {
                out.println("项目已导入。请保护 secrets 目录中的明文私钥和凭据，在新项目目录执行 java -jar pack-publisher.jar config validate。");
            }
            if (data.get("revision").getAsLong() == 0)
                out.println("本机没有该订阅的发布历史。如已上线，请先核对远端序号。");
        }
        return success(data);
    }

    /// 不回显未识别的参数及值。
    private int invalid() {
        return finish(2, "INVALID_ARGUMENT", null, List.of("参数缺失、冲突或无法识别，请使用 --help"));
    }

    /// 无错误结果。
    private int success(Object data) {
        return finish(0, "OK", data, List.of());
    }

    /// 所有正常和失败路径统一输出，诊断不会混入 stdout。
    private int finish(int exit, String code, @Nullable Object data, List<String> messages) {
        return finish(exit, code, data, messages, null);
    }

    /// 保持既有退出码和错误类型，远端校验错误额外标明受影响的相对路径和原因。
    private int finish(int exit, String code, @Nullable Object data, List<String> messages, @Nullable RemoteFailure failure) {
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
