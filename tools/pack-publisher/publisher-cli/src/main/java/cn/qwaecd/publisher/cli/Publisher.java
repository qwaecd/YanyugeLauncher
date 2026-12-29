package cn.qwaecd.publisher.cli;

import cn.qwaecd.publisher.cli.project.Configuration;
import cn.qwaecd.publisher.cli.web.WebServer;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.Model.PositionalParamSpec;
import picocli.CommandLine;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.function.Function;

import static cn.qwaecd.publisher.cli.CliOptions.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/// 默认非交互命令入口。项目交接支持终端隐藏输入，web 显式启动本机界面。
@NotNullByDefault
public final class Publisher {
    /// 离线主题白名单，禁止按输入任意读取类路径。
    private static final @Unmodifiable List<String> TOPICS = List.of(
            "index", "quick-start", "config", "filters", "mods", "sources", "signing", "storage/local", "storage/cos",
            "publishing", "recovery", "commands/publish", "commands/status", "commands/inspect",
            "agent-guide", "commands/init", "commands/config", "commands/scan", "commands/build", "commands/keygen",
            "commands/handoff", "commands/instance", "commands/sync", "commands/verify", "commands/diff", "commands/web", "config-schema", "json");

    /// 每次调用独立的输出和命令绑定。
    private final CliOutput output;
    /// 项目动作由参数定义直接绑定。
    private final ProjectCommands projects;

    /// 从进程环境按需取得签名路径。
    Publisher(PrintWriter out, PrintWriter err) {
        this(out, err, System::getenv);
    }

    /// 测试可以记录是否调用了签名变量读取器。
    Publisher(PrintWriter out, PrintWriter err, Function<String, @Nullable String> environment) {
        output = new CliOutput(out, err);
        projects = new ProjectCommands(output, environment);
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

    /// 根版本与配置覆盖版本分属不同命令。
    private CommandLine parser() {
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
        projects.register(root);
        HandoffCli.register(root);
        CommandSpec keygen = spec("keygen", "新建独立 Ed25519 密钥对，不覆盖已有文件");
        keygen.addOption(OptionSpec.builder("--output").type(String.class).required(true)
                .paramLabel("<目录>").description("密钥输出目录").build());
        root.addSubcommand("keygen", keygen);
        CommandSpec inspect = spec("inspect", "离线查看清单，提供公钥和订阅目录时验签");
        inspect.addPositional(PositionalParamSpec.builder().index("0").type(String.class).paramLabel("<目录>").build());
        inspect.addOption(OptionSpec.builder("--public-key").type(String.class).description("可信公钥文件").build());
        inspect.addOption(OptionSpec.builder("--public-url").type(String.class).description("签名绑定的公开目录").build());
        root.addSubcommand("inspect", inspect);
        CommandSpec docs = spec("docs", "查看内置中文文档");
        docs.addOption(OptionSpec.builder("--all").description("输出全部主题").build());
        docs.addPositional(PositionalParamSpec.builder().index("0").arity("0..1").type(String.class)
                .paramLabel("<主题>").description("例如 agent-guide").build());
        root.addSubcommand("docs", docs);
        return new CommandLine(root).setExpandAtFiles(false).setTrimQuotes(false);
    }

    /// 收集跨层级选项，拒绝重复声明和未指定值。
    int run(String @Unmodifiable ... args) {
        output.json = requestsJson(args);
        try {
            CommandLine cli = parser();
            var parsed = cli.parseArgs(args);
            Map<String, String> flags = new HashMap<>();
            while (true) {
                for (OptionSpec option : parsed.matchedOptions()) {
                    String name = option.longestName();
                    String value = option.getValue().toString();
                    if (value.isBlank() || flags.putIfAbsent(name, value) != null)
                        return output.invalid();
                }
                if (!parsed.hasSubcommand())
                    break;
                parsed = parsed.subcommand();
                output.command = parsed.commandSpec().qualifiedName().substring("publisher ".length());
            }
            if (flags.containsKey("--quiet") && flags.containsKey("--verbose"))
                return output.invalid();
            if (args.length == 0 || flags.containsKey("--help"))
                return output.success(parsed.commandSpec().commandLine().getUsageMessage(CommandLine.Help.Ansi.OFF)
                        .replace("[OPTIONS]", "[选项]").stripTrailing());
            if (flags.containsKey("--debug"))
                output.err.println("调试：命令 " + output.command + "，已启用输出脱敏");
            @Nullable InetSocketAddress proxy = null;
            if (flags.containsKey("--proxy")) {
                if (!List.of("scan", "build", "verify", "publish", "status", "web", "sync").contains(output.command))
                    return output.invalid();
                try {
                    proxy = proxyAddress(flags.get("--proxy"));
                } catch (IllegalArgumentException e) {
                    return output.finish(2, "INVALID_ARGUMENT", null, List.of("--proxy 需要 http://主机:端口，不能包含凭据、路径或查询参数"));
                }
            }
            if (output.command.equals("verify") && !flags.containsKey("--remote")
                    && (proxy != null || TIMEOUTS.keySet().stream().anyMatch(flags::containsKey)))
                return output.finish(2, "INVALID_ARGUMENT", null, List.of("verify 使用网络参数时需要 --remote"));
            if (output.command.equals("publisher")) {
                if (!flags.containsKey("--version"))
                    return output.invalid();
                return output.success("publisher " + Objects.requireNonNullElse(
                        Publisher.class.getPackage().getImplementationVersion(), "dev"));
            }
            if (cli.getParseResult().hasMatchedOption("--version"))
                return output.invalid();
            if (output.command.equals("web")) {
                if (output.json || flags.containsKey("--strict") || flags.containsKey("--quiet"))
                    return output.finish(2, "INVALID_ARGUMENT", null, List.of("web 是本机交互界面，不支持 --json、--strict 或 --quiet"));
                try {
                    WebServer.serve(flags, proxy, output.out);
                    return 0;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return output.finish(130, "INTERRUPTED", null, List.of("本机发布界面已停止"));
                } catch (IOException | SecurityException e) {
                    return output.finish(1, "WEB_START_FAILED", null, List.of("无法启动本机发布界面，请检查本机回环网络和运行权限"));
                }
            }
            if (output.command.equals("handoff"))
                return output.invalid();
            if (output.command.equals("handoff export") || output.command.equals("handoff import"))
                return new HandoffCli(output).run(flags);
            if (output.command.equals("keygen")) {
                try {
                    return output.success(cn.qwaecd.publisher.core.snapshot.PackKeys.generate(
                            Path.of(flags.get("--output")).toAbsolutePath().normalize()));
                } catch (IOException | GeneralSecurityException | SecurityException e) {
                    return output.finish(6, "KEYGEN_FAILED", null, List.of("密钥生成失败，请检查目录权限和已有文件"));
                }
            }
            if (output.command.equals("inspect")) {
                @Nullable String url = flags.get("--public-url");
                @Nullable String key = flags.get("--public-key");
                if ((key == null) != (url == null) || url != null && !Configuration.directory(url, true))
                    return output.invalid();
                try {
                    return output.success(cn.qwaecd.publisher.core.SnapshotChecks.inspect(
                            Path.of(parsed.matchedPositionalValue(0, "")).toAbsolutePath().normalize(),
                            key == null ? null : Path.of(key).toAbsolutePath().normalize(), url));
                } catch (IOException | GeneralSecurityException e) {
                    return output.finish(6, "INSPECT_FAILED", null, List.of("无法读取清单或签名验证失败"));
                }
            }
            if (output.command.equals("docs"))
                return docs(parsed.matchedPositionalValue(0, ""), flags.containsKey("--all"));
            if (output.command.equals("config"))
                return output.invalid();
            Path file = Path.of(flags.getOrDefault("--config", "publisher.toml")).toAbsolutePath().normalize();
            if (flags.containsKey("--verbose"))
                output.err.println(output.command.equals("init") ? "创建配置模板" : "检查配置与存储引用");
            if (output.command.equals("init")) {
                Files.writeString(file, resource("publisher.toml"), UTF_8, StandardOpenOption.CREATE_NEW);
                return output.success("已创建项目配置模板");
            }
            return projects.run(parsed.commandSpec(), file, flags, proxy);
        } catch (CommandLine.ParameterException | InvalidPathException e) {
            return output.invalid();
        } catch (FileAlreadyExistsException e) {
            return output.finish(3, "CONFIG_EXISTS", null, List.of("配置已存在，拒绝覆盖"));
        } catch (IOException | SecurityException e) {
            return output.finish(3, "CONFIG_WRITE_FAILED", null, List.of("无法写入配置，请检查目录与权限"));
        } catch (RuntimeException e) {
            return output.finish(1, "INTERNAL_ERROR", null, List.of("工具内部错误"));
        }
    }

    /// 字段规范从解析器导出，省略无默认值的 default 键。
    private static JsonObject schema() {
        return Configuration.schema();
    }

    /// 支持索引、单主题及完整离线文本。
    private int docs(String topic, boolean all) {
        if (all && !topic.isEmpty() || !topic.isEmpty() && !TOPICS.contains(topic))
            return output.invalid();
        if (topic.equals("config-schema"))
            return output.success(schema());
        if (!all && topic.isEmpty())
            return output.success("文档目录\n" + String.join("\n", TOPICS));
        StringJoiner text = new StringJoiner("\n");
        for (String key : all ? TOPICS : List.of(topic))
            text.add(key.equals("config-schema") ? CliOutput.PRETTY.toJson(schema()) : resource("docs/" + key + ".md"));
        return output.success(text.toString().stripTrailing());
    }
}
