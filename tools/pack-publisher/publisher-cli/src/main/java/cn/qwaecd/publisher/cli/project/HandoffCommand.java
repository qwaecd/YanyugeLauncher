package cn.qwaecd.publisher.cli.project;

import cn.qwaecd.publisher.core.handoff.HandoffArchive;
import cn.qwaecd.publisher.core.handoff.HandoffMaterial;
import cn.qwaecd.publisher.core.scan.PackScanner;
import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.scan.ScanResult;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.security.GeneralSecurityException;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// 在发布项目与单目标交接包之间转换。全程离线，不打开存储、查询平台、构建或发布。
@NotNullByDefault
public final class HandoffCommand {
    /// 配置所在目录，导入时指新建的临时项目。
    private final Path base;
    /// 用户选择的实际配置，包括命令行指定的非默认文件名。
    private final Path project;
    /// 校验后的项目，COS 凭据与此配置分离。
    private final JsonObject config;
    /// 构建命令与交接使用同一套文件筛选及密钥路径。
    private final ScanInputs source;
    /// 只迁移一个目标及其连接。
    private final String target;
    /// 保留签名绑定的原始 URL。
    private final String url;
    /// 目标使用的存储名称。
    private final String storage;
    /// 本地存储不迁移原发布站点，导入后指向新目录。
    private final boolean local;

    /// 仅在配置完整通过校验后解析文件路径和连接引用。
    public HandoffCommand(Path file, JsonObject config) {
        project = file;
        base = Objects.requireNonNull(file.getParent());
        this.config = config;
        source = new ScanInputs(file, config);
        target = config.getAsJsonObject("publish").get("target").getAsString();
        JsonObject selected = config.getAsJsonObject("targets").getAsJsonObject(target);
        url = selected.get("public_url").getAsString();
        storage = selected.get("storage").getAsString();
        local = config.getAsJsonObject("storage").getAsJsonObject(storage).get("type").getAsString().equals("local");
    }

    /// 仅限可独立运行的发行 JAR，导入时也只复制当前执行的工具。
    private static Path tool() throws IOException {
        try {
            var location = HandoffCommand.class.getProtectionDomain().getCodeSource().getLocation();
            Path jar = Path.of(location.toURI()).toAbsolutePath().normalize();
            if (!ScanPaths.check(jar).isRegularFile())
                throw new IOException("HANDOFF_JAR");
            return jar;
        } catch (URISyntaxException e) {
            throw new IOException("HANDOFF_JAR");
        }
    }

    /// 单独区分扫描阻塞，不在交接命令输出文件名或扫描明细。
    @NotNullByDefault
    public static final class ScanFailed extends IOException {
    }

    /// 导入时公钥不匹配，在项目提交前退出。
    @NotNullByDefault
    public static final class FingerprintMismatch extends GeneralSecurityException {
    }

    /// 只读、完整扫描，不依赖缓存或平台可用性。
    private ScanResult scan(boolean strict, List<String> warnings) throws ScanFailed {
        ScanResult result = PackScanner.scan(source.request(), ignored -> {});
        if (!result.errors().isEmpty() || strict && !result.warnings().isEmpty())
            throw new ScanFailed();
        if (!result.warnings().isEmpty())
            warnings.add("输入存在 " + result.warnings().size() + " 项扫描警告，可用 scan --offline --details 核对");
        return result;
    }

    /// 检查历史、当前签名密钥和该订阅的可信公钥集合。
    private HandoffMaterial material() throws IOException, GeneralSecurityException {
        return HandoffMaterial.read(source.privateKey(), source.trustedKeys(), base.resolve(".publisher"),
                url, target, storage, local);
    }

    /// 验证原项目和新项目都能接续历史，仅向用户输出安全摘要。
    private JsonObject summary(HandoffMaterial material, ScanResult scan) throws IOException {
        JsonObject game = config.getAsJsonObject("game");
        material.checkIdentity(config.getAsJsonObject("pack").get("id").getAsString(), game.get("minecraft").getAsString(),
                game.get("loader").getAsString(), game.get("loader_version").getAsString());
        var data = new JsonObject();
        data.addProperty("target", target);
        data.addProperty("fingerprint", material.fingerprint());
        data.addProperty("revision", material.revision());
        data.addProperty("fileCount", scan.files().stream().filter(e -> e.status().equals("candidate")).count());
        return data;
    }

    /// 导出与构建、发布共用项目锁。避免归档落入扫描树、产物或已配置的本地站点。
    public JsonObject exportProject(Path output, Configuration connections, byte @Unmodifiable [] guide,
                             char @Unmodifiable [] password, boolean strict, List<String> warnings)
            throws IOException, GeneralSecurityException {
        Path work = base.resolve(".publisher");
        Path input = source.request().root();
        if (work.startsWith(input) || input.startsWith(work) || output.startsWith(input) || output.startsWith(work)
                || output.startsWith(base.resolve(config.getAsJsonObject("output").get("directory").getAsString()).normalize()))
            throw new IOException("HANDOFF_OVERLAP");
        for (var item : config.getAsJsonObject("storage").asMap().values()) {
            var connection = item.getAsJsonObject();
            if (connection.has("root") && output.startsWith(base.resolve(connection.get("root").getAsString()).normalize()))
                throw new IOException("HANDOFF_OVERLAP");
        }
        ScanPaths.createDirectory(work);
        try (var channel = FileChannel.open(work.resolve("work.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE, NOFOLLOW_LINKS);
             @Nullable var lock = channel.tryLock()) {
            if (lock == null)
                throw new OverlappingFileLockException();
            @Nullable var editor = InstanceBinding.detect(project, config, input, connections.settings.bound);
            try (@Nullable var lease = editor == null ? null : editor.lock(null);
                 var material = material(); var portable = HandoffConfig.create(config, connections)) {
                var scan = scan(strict, warnings);
                JsonObject data = summary(material, scan);
                Map<String, byte[]> files = new LinkedHashMap<>(material.files());
                files.put("publisher.toml", portable.project());
                files.put("secrets/storage.toml", portable.storage());
                if (config.getAsJsonObject("pack").has("changelog_file"))
                    files.put("changelog.txt", source.changelogFile().getBytes(UTF_8));
                data.addProperty("archiveSha256", HandoffArchive.write(output, tool(), guide, password, files, source.request(), scan));
                return data;
            }
        }
    }

    /// 校验后再将临时项目一次移入未占用的新目录。任何失败只清理本次创建的临时树。
    public static JsonObject importProject(Path archive, Path output, char @Unmodifiable [] password, @Nullable String expected,
                                    boolean strict, List<String> warnings) throws IOException, GeneralSecurityException {
        if (Files.exists(output, NOFOLLOW_LINKS))
            throw new FileAlreadyExistsException("project");
        Path parent = Objects.requireNonNull(output.getParent());
        ScanPaths.createDirectory(parent);
        Path stage = Files.createTempDirectory(parent, ".handoff-");
        boolean installed = false;
        try {
            @Unmodifiable Set<String> files = HandoffArchive.unpack(archive, stage, password);
            var project = new HandoffCommand(stage.resolve("publisher.toml"), HandoffConfig.validate(stage));
            JsonObject data = project.validate(files, expected, strict, warnings);
            Files.copy(tool(), stage.resolve(HandoffArchive.TOOL), NOFOLLOW_LINKS);
            Files.move(stage, output);
            installed = true;
            return data;
        } finally {
            if (!installed) {
                try (var paths = Files.walk(stage)) {
                    for (Path file : paths.sorted(Comparator.reverseOrder()).toList())
                        Files.delete(file);
                }
            }
        }
    }

    /// 独立扫描并对照归档条目，拒绝额外公钥、其他订阅历史和配置范围之外的文件。
    private JsonObject validate(Set<String> files, @Nullable String expected, boolean strict, List<String> warnings)
            throws IOException, GeneralSecurityException {
        var request = source.request();
        // 扫描只记录文件。显式包含的空目录也必须存在，否则下一次构建会报 MISSING。
        for (String include : request.include()) {
            Path path = request.root().resolve(include);
            if (Files.notExists(path, NOFOLLOW_LINKS))
                ScanPaths.createDirectory(path);
        }
        try (var material = material()) {
            if (expected != null && !expected.equalsIgnoreCase(material.fingerprint()))
                throw new FingerprintMismatch();
            Set<String> required = new HashSet<>(material.files().keySet());
            required.add("publisher.toml");
            required.add("secrets/storage.toml");
            if (config.getAsJsonObject("pack").has("changelog_file")) {
                source.changelogFile();
                required.add("changelog.txt");
            }
            var scan = scan(strict, warnings);
            for (var entry : scan.files()) {
                if (entry.status().equals("candidate"))
                    required.add("client/" + entry.path());
            }
            if (!required.equals(files))
                throw new IOException("HANDOFF_CONTENT");
            var settings = new ProjectSettings();
            settings.capture(config);
            if (!material.adoptIfMatching(base.resolve(".publisher"), url, request.root(), scan,
                    config.getAsJsonObject("game").get("loader_version").getAsString(), settings.snapshot()))
                warnings.add("交接文件与最近一次发布不同。请检查项目更新，核对差异后再发布。");
            return summary(material, scan);
        }
    }
}
