package cn.qwaecd.publisher.cli;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Map;
import java.util.Objects;

import static java.nio.charset.StandardCharsets.UTF_8;

/// 各命令共用的参数格式、配置覆盖映射和资源加载规则。
@NotNullByDefault
final class CliOptions {
    /// 仅供 Picocli 注册和参数解析使用。
    private CliOptions() {
    }

    /// 可在配置命令临时覆盖的字段。
    static final @Unmodifiable Map<String, String> OPTIONS = Map.of(
            "--version", "pack.version", "--target", "publish.target", "--input", "input.root",
            "--output", "output.directory", "--changelog-file", "pack.changelog_file");

    /// 只覆盖公开请求，不改变上传 SDK 的超时。
    static final @Unmodifiable Map<String, String> TIMEOUTS = Map.of(
            "--connect-timeout-seconds", "verify.connect_timeout_seconds",
            "--request-timeout-seconds", "verify.request_timeout_seconds",
            "--read-timeout-seconds", "verify.read_timeout_seconds");

    /// 公共选项允许放在命令路径任意层级。
    static CommandSpec spec(String name, String description) {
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
    static InetSocketAddress proxyAddress(String value) {
        var uri = URI.create(value);
        if (!"http".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getPort() < 1 || uri.getPort() > 65535 || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/")))
            throw new IllegalArgumentException("INVALID_PROXY");
        return InetSocketAddress.createUnresolved(uri.getHost(), uri.getPort());
    }

    /// 单次命令的代理参数，避免全局 JVM 属性影响其他调用。
    static void proxyOption(CommandSpec spec) {
        spec.addOption(OptionSpec.builder("--proxy").type(String.class).paramLabel("<http://主机:端口>")
                .description("本次命令使用的 HTTP 代理，不支持用户名、密码或路径").build());
    }

    /// 配置预览和公开校验共用秒数覆盖项。
    static void timeoutOptions(CommandSpec spec) {
        TIMEOUTS.forEach((option, path) -> spec.addOption(OptionSpec.builder(option).type(String.class)
                .paramLabel("<正整数>").description("临时覆盖 " + path).build()));
    }

    /// 仅加载随 JAR 发行的固定资源。
    static String resource(String path) {
        try (var stream = Objects.requireNonNull(CliOptions.class.getResourceAsStream("/" + path))) {
            return new String(stream.readAllBytes(), UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
