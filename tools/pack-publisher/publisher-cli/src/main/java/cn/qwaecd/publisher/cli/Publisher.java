package cn.qwaecd.publisher.cli;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import cn.qwaecd.publisher.core.KeyArchive;
import cn.qwaecd.publisher.core.RemoteFailure;
import cn.qwaecd.publisher.core.RemoteOptions;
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
import java.util.StringJoiner;

import static java.nio.charset.StandardCharsets.UTF_8;

/// 默认非交互命令入口。只有密钥交接显式指定 --prompt 时读取控制台。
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
            "commands/key", "commands/verify", "commands/diff", "config-schema", "json");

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
        spec.addOption(OptionSpec.builder("--json").description("输出单个 JSON 文档").build());
        spec.addOption(OptionSpec.builder("--strict").description("将业务警告升级为失败").build());
        spec.addOption(OptionSpec.builder("--quiet").description("隐藏普通进度").build());
        spec.addOption(OptionSpec.builder("--verbose").description("显示操作过程").build());
        spec.addOption(OptionSpec.builder("--debug").description("增加脱敏诊断").build());
        spec.addOption(OptionSpec.builder("--no-color").description("关闭颜色").build());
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
        CommandSpec scan = spec("scan", "扫描、按配置匹配平台来源并写入逐文件报告");
        scan.addOption(OptionSpec.builder("--input").type(String.class).paramLabel("<目录>").description("覆盖输入目录").build());
        scan.addOption(OptionSpec.builder("--offline").description("禁止联网，允许复用来源缓存").build());
        scan.addOption(OptionSpec.builder("--no-external").description("全部自托管").build());
        scan.addOption(OptionSpec.builder("--details").description("展开逐文件记录").build());
        root.addSubcommand("scan", scan);
        CommandSpec keygen = spec("keygen", "新建独立 Ed25519 密钥对，不覆盖已有文件");
        keygen.addOption(OptionSpec.builder("--output").type(String.class).required(true)
                .paramLabel("<目录>").description("密钥输出目录").build());
        root.addSubcommand("keygen", keygen);
        CommandSpec keyCommand = spec("key", "在本地交接签名密钥对，仅限授权签名人");
        for (String action : List.of("export", "import")) {
            boolean exporting = action.equals("export");
            var leaf = spec(action, exporting ? "将一对密钥导出到新的 AES-256 ZIP" : "校验加密 ZIP 并恢复密钥，不覆盖已有文件");
            leaf.addOption(OptionSpec.builder("--input").type(String.class).required(true)
                    .paramLabel(exporting ? "<密钥目录>" : "<密钥包.zip>")
                    .description(exporting ? "含一对 DER 或 PEM 的目录" : "由 key export 生成的 ZIP").build());
            leaf.addOption(OptionSpec.builder("--output").type(String.class).required(true)
                    .paramLabel(exporting ? "<密钥包.zip>" : "<密钥目录>")
                    .description(exporting ? "新建加密归档" : "恢复到受保护目录，私钥落盘后为明文").build());
            leaf.addOption(OptionSpec.builder("--prompt").description("在终端隐藏输入至少 "
                    + KeyArchive.MIN_PASSWORD_LENGTH + " 个字符的口令，不能与 --json 共用").build());
            leaf.addOption(OptionSpec.builder("--password-env").type(String.class).paramLabel("<变量名>")
                    .description("口令环境变量名，默认 PACK_KEY_ARCHIVE_PASSWORD，与 --prompt 互斥").build());
            if (!exporting)
                leaf.addOption(OptionSpec.builder("--fingerprint").type(String.class).paramLabel("<SHA-256>")
                        .description("写入前核对独立渠道收到的公钥指纹（64 位十六进制）").build());
            keyCommand.addSubcommand(action, leaf);
        }
        root.addSubcommand("key", keyCommand);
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
                if (!List.of("scan", "build", "verify", "publish", "status").contains(command))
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
            if (command.equals("key"))
                return invalid();
            if (command.equals("key export") || command.equals("key import"))
                return transferKey(flags);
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
            boolean checking = List.of("verify", "diff", "status", "publish").contains(command);
            JsonObject result = config.load(file, overrides, checking);
            if (flags.containsKey("--refresh") && (flags.containsKey("--offline") || flags.containsKey("--no-external")))
                return invalid();
            if (command.startsWith("config "))
                warnings.addAll(config.warnings);
            if (command.startsWith("config ") && flags.containsKey("--strict") && !warnings.isEmpty())
                config.errors.add("严格模式不允许上述警告");
            if (!config.errors.isEmpty())
                return finish(3, "CONFIG_INVALID", null, config.errors);
            if (checking) {
                var verify = result.getAsJsonObject("verify");
                var options = new RemoteOptions(verify.get("connect_timeout_seconds").getAsInt(),
                        verify.get("request_timeout_seconds").getAsInt(), verify.get("read_timeout_seconds").getAsInt(), proxy);
                return check(file, result, config, flags.containsKey("--remote"), flags.containsKey("--dry-run"), options);
            }
            if (command.equals("scan") || command.equals("build"))
                return scan(file, result, flags, proxy);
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

    /// 对已落盘的产物独立校验，完全绕过扫描、密钥环境变量和报告写入。
    private int check(Path file, JsonObject config, Configuration connections, boolean remote, boolean dry, RemoteOptions options) {
        try {
            Path base = Objects.requireNonNull(file.getParent());
            String name = config.getAsJsonObject("publish").get("target").getAsString();
            JsonObject target = config.getAsJsonObject("targets").getAsJsonObject(name);
            Path output = base.resolve(config.getAsJsonObject("output").get("directory").getAsString()).resolve(name).normalize();
            List<java.security.PublicKey> keys = new ArrayList<>();
            for (var entry : config.getAsJsonObject("signing").getAsJsonArray("trusted_public_keys"))
                keys.add(cn.qwaecd.publisher.core.PackKeys.trusted(base.resolve(entry.getAsString()).normalize()));
            var game = config.getAsJsonObject("game");
            var checks = new cn.qwaecd.publisher.core.SnapshotChecks(output, base.resolve(".publisher"),
                    target.get("public_url").getAsString(), keys, config.getAsJsonObject("pack").get("id").getAsString(),
                    game.get("minecraft").getAsString(), game.get("loader").getAsString(), game.get("loader_version").getAsString());
            if (command.equals("diff"))
                return success(checks.diff(target.get("verification").getAsString().equals("storage")));
            if (command.equals("publish") || command.equals("status"))
                return publish(base, output, name, config, target, connections, keys, checks, dry, options);
            return success(checks.verify(remote, options));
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

    /// 按选择的目标建立连接，私钥及平台配置不参与存储操作。
    private int publish(Path base, Path output, String name, JsonObject config, JsonObject target, Configuration connections,
                        List<java.security.PublicKey> keys, cn.qwaecd.publisher.core.SnapshotChecks checks, boolean dry,
                        RemoteOptions options)
            throws InterruptedException, java.security.GeneralSecurityException, cn.qwaecd.publisher.core.VersionConflict {
        String storage = target.get("storage").getAsString();
        var connection = config.getAsJsonObject("storage").getAsJsonObject(storage);
        var upload = config.getAsJsonObject("upload");
        String prefix = target.get("prefix").getAsString();
        try {
            cn.qwaecd.publisher.core.StorageBackend backend;
            String destination;
            if (connection.get("type").getAsString().equals("local")) {
                Path root = base.resolve(connection.get("root").getAsString()).normalize();
                Path site = root.resolve(prefix).normalize();
                for (Path protectedPath : List.of(output.getParent(), base.resolve(".publisher"),
                        base.resolve(config.getAsJsonObject("input").get("root").getAsString()).normalize()))
                    if (site.startsWith(protectedPath) || protectedPath.startsWith(site))
                        return finish(3, "STORAGE_OVERLAP", null, List.of("发布目录必须独立于输入、产物和工作目录"));
                backend = new cn.qwaecd.publisher.storage.LocalStorage(root, prefix);
                destination = "local:" + site;
            } else {
                String bucket = connection.get("bucket").getAsString();
                String region = connection.get("region").getAsString();
                backend = cn.qwaecd.publisher.storage.CosStorage.open(bucket, region, prefix, connections.cosCredentials(storage),
                        upload.get("connect_timeout_seconds").getAsInt(), upload.get("request_timeout_seconds").getAsInt(),
                        upload.get("max_retries").getAsInt(), upload.get("cache_max_age_seconds").getAsInt(), options.proxy());
                destination = "cos:" + region + "/" + bucket + "/" + prefix;
            }
            try (backend) {
                var service = new cn.qwaecd.publisher.core.Publication(output, base.resolve(".publisher"), name,
                        storage, storage + ":" + destination, target.get("public_url").getAsString(), List.copyOf(keys),
                        target.get("verification").getAsString().equals("storage"),
                        upload.get("verification").getAsString().equals("full"), upload.get("concurrency").getAsInt());
                var data = service.run(backend, checks, command.equals("status"), dry, options);
                if (data.has("publicPending")) {
                    String detail = data.has("publicError") ? data.getAsJsonObject("publicError").get("message").getAsString()
                            : "公开复验未通过";
                    return finish(10, "PUBLIC_PENDING", data, List.of("已存储。" + detail + "。检查公开目录后重试同一产物"));
                }
                return success(data);
            }
        } catch (cn.qwaecd.publisher.core.VersionConflict e) {
            throw e;
        } catch (java.nio.channels.OverlappingFileLockException e) {
            return finish(12, "WORK_LOCKED", null, List.of("工作目录已被占用"));
        } catch (java.nio.file.AccessDeniedException e) {
            return finish(9, "STORAGE_DENIED", null, List.of("检查存储凭据和访问权限"));
        } catch (IllegalArgumentException e) {
            return finish(3, "INVALID_STORAGE", null, List.of("检查前缀、桶名和地域"));
        } catch (IOException e) {
            return finish(8, "STORAGE_IO", null, List.of("存储或事务读写失败，请检查连接、目录和未完成事务"));
        }
    }

    /// 扫描失败时也返回已写入的报告位置。
    private int scan(Path file, JsonObject config, Map<String, String> flags, @Nullable InetSocketAddress proxy) {
        try {
            if (flags.containsKey("--no-external"))
                config.getAsJsonObject("sources").getAsJsonArray("force_local").add("**");
            List<String> errors = new ArrayList<>();
            @Nullable JsonObject result = new ScanCommand(file, config, command.equals("build"), flags.keySet(), proxy).run(path -> {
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

    /// 密钥交接不加载项目配置，不接收命令行明文口令，不向诊断转发底层异常。
    private int transferKey(Map<String, String> flags) {
        boolean exporting = command.equals("key export");
        boolean prompt = flags.containsKey("--prompt");
        String variable = flags.getOrDefault("--password-env", "PACK_KEY_ARCHIVE_PASSWORD");
        @Nullable String expected = flags.get("--fingerprint");
        if (prompt && (json || flags.containsKey("--password-env")) || !variable.matches("[a-zA-Z_][a-zA-Z_0-9]*")
                || expected != null && !expected.matches("[0-9a-fA-F]{64}"))
            return invalid();
        Path input = Path.of(flags.get("--input")).toAbsolutePath().normalize();
        Path output = Path.of(flags.get("--output")).toAbsolutePath().normalize();
        char @Nullable [] password = null;
        char @Nullable [] confirmation = null;
        try {
            if (prompt) {
                @Nullable var console = System.console();
                if (console == null)
                    return finish(2, "KEY_CONSOLE_REQUIRED", null, List.of("当前没有可用终端，请使用 --password-env 指定环境变量名"));
                // 提示写入诊断流，控制台只负责关闭回显并读取口令。
                err.print("密钥包口令（至少 " + KeyArchive.MIN_PASSWORD_LENGTH + " 个字符）：");
                err.flush();
                password = console.readPassword();
                if (exporting && password != null) {
                    err.print("再次输入口令：");
                    err.flush();
                    confirmation = console.readPassword();
                    if (!Arrays.equals(password, confirmation))
                        return finish(2, "KEY_PASSWORD_MISMATCH", null, List.of("两次口令不一致"));
                }
            } else {
                @Nullable String value = System.getenv(variable);
                if (value != null)
                    password = value.toCharArray();
            }
            if (password == null)
                return finish(2, "KEY_PASSWORD_REQUIRED", null, List.of("请使用 --prompt 或设置密钥包口令环境变量"));
            return success(exporting ? KeyArchive.exportPair(input, output, password)
                    : KeyArchive.importPair(input, output, password, expected));
        } catch (KeyArchive.FingerprintMismatch e) {
            return finish(6, "KEY_FINGERPRINT_MISMATCH", null, List.of("公钥与预期指纹不一致，已停止导入"));
        } catch (FileAlreadyExistsException e) {
            return finish(6, "KEY_EXISTS", null, List.of("目标已存在，拒绝覆盖密钥或归档"));
        } catch (IllegalArgumentException e) {
            return finish(2, "KEY_PASSWORD_INVALID", null,
                    List.of("口令至少需要 " + KeyArchive.MIN_PASSWORD_LENGTH + " 个字符，不能全为空白"));
        } catch (IOException | java.security.GeneralSecurityException | SecurityException | java.io.IOError e) {
            return exporting
                    ? finish(6, "KEY_EXPORT_FAILED", null, List.of("请检查目录中是否只有一套配对的 DER 或 PEM 密钥及目标写权限"))
                    : finish(6, "KEY_IMPORT_FAILED", null, List.of("请检查口令、密钥包格式与完整性及目标目录权限"));
        } finally {
            if (password != null)
                Arrays.fill(password, '\0');
            if (confirmation != null)
                Arrays.fill(confirmation, '\0');
        }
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
        } else if (data != null) {
            if (unchanged)
                out.println("NO_CHANGES 业务内容无变化，已复用原签名快照。");
            out.println(command.equals("config validate") && data instanceof Map<?, ?> ? "配置校验通过" :
                    data instanceof String text ? text : PRETTY.toJson(data));
        }
        return exit;
    }
}
