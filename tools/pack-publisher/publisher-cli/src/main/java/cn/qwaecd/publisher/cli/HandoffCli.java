package cn.qwaecd.publisher.cli;

import cn.qwaecd.publisher.cli.project.Configuration;
import cn.qwaecd.publisher.cli.project.HandoffCommand;
import cn.qwaecd.publisher.core.handoff.HandoffArchive;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;

import java.io.IOError;
import java.io.IOException;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static cn.qwaecd.publisher.cli.CliOptions.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/// 仅交接子命令可请求口令，退出前清空交接缓冲区。
@NotNullByDefault
final class HandoffCli {
    /// 注册导入和导出各自认可的参数。
    static void register(CommandSpec root) {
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
    }

    /// 本次命令的输出与错误映射。
    private final CliOutput output;

    /// 不保留交接口令。
    HandoffCli(CliOutput output) {
        this.output = output;
    }

    /// 从受控环境或交互终端获取口令，导出时要求重复确认。所有路径都清除口令缓冲区。
    int run(Map<String, String> flags) {
        boolean exporting = output.command.equals("handoff export");
        boolean prompt = flags.containsKey("--prompt");
        String variable = flags.getOrDefault("--password-env", "PACK_HANDOFF_PASSWORD");
        @Nullable String expected = flags.get("--fingerprint");
        if (prompt && (output.json || flags.containsKey("--password-env")) || !variable.matches("[a-zA-Z_][a-zA-Z_0-9]*")
                || expected != null && !expected.matches("[0-9a-fA-F]{64}") || !exporting && flags.containsKey("--config"))
            return output.invalid();
        Path destination = Path.of(flags.getOrDefault("--output", "project")).toAbsolutePath().normalize();
        char @Nullable [] password = null;
        char @Nullable [] confirmation = null;
        try {
            @Nullable String value = prompt ? null : System.getenv(variable);
            @Nullable var console = System.console();
            if (value != null) {
                password = value.toCharArray();
            } else if (!output.json && !flags.containsKey("--password-env") && console != null) {
                output.err.print("项目交接口令（至少 " + HandoffArchive.MIN_PASSWORD_LENGTH + " 个字符）：");
                output.err.flush();
                password = console.readPassword();
                if (exporting && password != null) {
                    output.err.print("再次输入口令：");
                    output.err.flush();
                    confirmation = console.readPassword();
                    if (!Arrays.equals(password, confirmation))
                        return output.finish(2, "HANDOFF_PASSWORD_MISMATCH", null, List.of("两次口令不一致"));
                }
            }
            if (password == null)
                return output.finish(2, "HANDOFF_PASSWORD_REQUIRED", null, List.of("请在交互终端输入口令或设置交接口令环境变量"));
            if (!HandoffArchive.validPassword(password))
                return output.finish(2, "HANDOFF_PASSWORD_INVALID", null,
                        List.of("口令至少需要 " + HandoffArchive.MIN_PASSWORD_LENGTH + " 个字符，不能全为空白"));
            boolean strict = flags.containsKey("--strict");
            if (!exporting) {
                Path input = Path.of(flags.getOrDefault("--input", HandoffArchive.PROJECT)).toAbsolutePath().normalize();
                return handoffResult(HandoffCommand.importProject(input, destination, password, expected, strict, output.warnings));
            }
            Path file = Path.of(flags.getOrDefault("--config", "publisher.toml")).toAbsolutePath().normalize();
            var connections = new Configuration();
            JsonObject config = connections.load(file, flags.containsKey("--target")
                    ? Map.of("publish.target", flags.get("--target")) : Map.of(), false);
            output.warnings.addAll(connections.warnings());
            var problems = connections.errors(strict);
            if (!problems.isEmpty())
                return output.finish(3, "CONFIG_INVALID", null, problems);
            connections.settings.apply(file, config, Map.of());
            connections.settings.selectFiles(file, config, false);
            var project = new HandoffCommand(file, config);
            return handoffResult(project.exportProject(destination, connections, resource("docs/commands/handoff.md").getBytes(UTF_8),
                    password, strict, output.warnings));
        } catch (HandoffCommand.FingerprintMismatch e) {
            return output.finish(6, "HANDOFF_FINGERPRINT_MISMATCH", null, List.of("签名公钥与预期指纹不一致，已停止导入"));
        } catch (HandoffCommand.ScanFailed e) {
            return output.finish(4, "SCAN_FAILED", null, List.of("交接输入校验失败，请在原项目执行 scan --offline --details 排查"));
        } catch (cn.qwaecd.publisher.core.snapshot.VersionConflict e) {
            return output.conflict(e);
        } catch (OverlappingFileLockException e) {
            return output.finish(12, "WORK_LOCKED", null, List.of("工作目录已被占用"));
        } catch (FileAlreadyExistsException e) {
            return output.finish(6, "HANDOFF_EXISTS", null, List.of("目标已存在，拒绝覆盖文件或目录"));
        } catch (AccessDeniedException e) {
            if ("COS".equals(e.getFile()))
                return output.finish(9, "STORAGE_DENIED", null, List.of("请检查所选 COS 连接的凭据环境变量"));
            return output.finish(6, "HANDOFF_DENIED", null, List.of("请检查交接文件及目录权限"));
        } catch (IOException | GeneralSecurityException | SecurityException | IllegalArgumentException | IOError e) {
            return exporting
                    ? output.finish(6, "HANDOFF_EXPORT_FAILED", null, List.of("检查发行 JAR、签名密钥、发布历史及输出目录隔离和权限"))
                    : output.finish(6, "HANDOFF_IMPORT_FAILED", null, List.of("检查口令、归档完整性、配置、发布历史及目标目录权限"));
        } finally {
            if (password != null)
                Arrays.fill(password, '\0');
            if (confirmation != null)
                Arrays.fill(confirmation, '\0');
        }
    }

    /// 交接不回显本机路径。人工操作时提醒复核完整归档及保护解密后的敏感文件。
    private int handoffResult(JsonObject data) {
        if (!output.json) {
            if (data.has("archiveSha256")) {
                output.out.println("交接包已生成，包含签名私钥和所选目标的存储配置。请通过其他可信渠道传递口令和 archiveSha256。");
            } else {
                output.out.println("项目已导入。请保护 secrets 目录中的明文私钥和凭据，在新项目目录执行 java -jar pack-publisher.jar config validate。");
            }
            if (data.get("revision").getAsLong() == 0)
                output.out.println("本机没有该订阅的发布历史。如已上线，请先核对远端序号。");
        }
        return output.success(data);
    }
}
