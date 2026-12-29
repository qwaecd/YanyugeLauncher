package cn.qwaecd.publisher.cli.project;

import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.scan.ScanRequest;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.InvalidKeyException;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/// 扫描、构建、同步和项目交接共用的输入工厂。解析一次私钥引用，并将同一路径加入排除集。
@NotNullByDefault
public final class ScanInputs {
    /// 核心扫描参数，不传入任何凭据。
    private final ScanRequest request;
    /// 私钥引用只解析一次，扫描保护和实际签名、交接使用同一路径。
    private final @Nullable Path privateKey;
    /// 按配置顺序保存的可信公钥位置。
    private final @Unmodifiable List<Path> trustedKeys;

    /// 项目目录和配置只在命令内部使用。
    private final Path base;
    /// 经校验但未脱敏的项目配置，禁止直接序列化。
    private final JsonObject config;

    /// 默认仅在真正需要扫描时读取环境。
    public ScanInputs(Path file, JsonObject config) {
        this(file, config, System::getenv);
    }

    /// 测试可记录变量查询，生产代码不保存环境变量值。
    public ScanInputs(Path file, JsonObject config, Function<String, @Nullable String> environment) {
        this.config = config;
        var project = ProjectInputs.read(file, config);
        base = Objects.requireNonNull(file.getParent());
        Path work = base.resolve(".publisher");
        JsonObject input = config.getAsJsonObject("input");
        JsonObject mods = config.getAsJsonObject("mods");
        JsonObject signing = config.getAsJsonObject("signing");
        JsonObject publish = config.getAsJsonObject("publish");
        Set<Path> excluded = new HashSet<>();
        excluded.add(file);
        excluded.add(work);
        excluded.add(base.resolve(config.getAsJsonObject("output").get("directory").getAsString()).normalize());
        if (publish.has("storage_config"))
            excluded.add(base.resolve(publish.get("storage_config").getAsString()).normalize());
        @Nullable String variable = ProjectInputs.field(signing, "private_key_env");
        @Nullable String key = signing.has("private_key_file") ? ProjectInputs.field(signing, "private_key_file")
                : variable == null ? null : environment.apply(variable);
        privateKey = key == null || key.isBlank() ? null : base.resolve(key).normalize();
        if (privateKey != null)
            excluded.add(privateKey);
        trustedKeys = project.trustedKeys();
        excluded.addAll(trustedKeys);
        request = new ScanRequest(project.root(), ProjectInputs.list(input, "include"),
                ProjectInputs.list(input, "exclude"), ProjectInputs.list(mods, "directories"), mods.get("default_required").getAsBoolean(),
                Set.copyOf(ProjectInputs.list(mods, "optional")), Set.copyOf(ProjectInputs.list(mods, "required")), project.rules(),
                ProjectInputs.list(config.getAsJsonObject("sources"), "force_local"), excluded);
    }

    /// 项目交接复用构建时的路径保护与文件规则，不查询平台或加载缓存。
    public ScanRequest request() {
        return request;
    }

    /// 签名及交接需要已经配置的私钥路径，单纯扫描无需提供。
    Path privateKey() throws InvalidKeyException {
        if (privateKey == null)
            throw new InvalidKeyException();
        return privateKey;
    }

    /// 交接保留全部可信公钥，以便后续校验历史版本。
    @Unmodifiable List<Path> trustedKeys() {
        return trustedKeys;
    }

    /// 限制外部更新说明的大小与来源，交接时也不能通过它复制签名文件或配置。
    String changelogFile() throws IOException {
        Path file = base.resolve(config.getAsJsonObject("pack").get("changelog_file").getAsString()).normalize();
        if (request.protectedPaths().contains(file) || !ScanPaths.check(file).isRegularFile()
                || Files.size(file) > 4 * 1024 * 1024)
            throw new IOException();
        return Files.readString(file);
    }
}
