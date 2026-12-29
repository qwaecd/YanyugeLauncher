package cn.qwaecd.publisher.cli.project;

import cn.qwaecd.publisher.core.SnapshotBuilder;
import cn.qwaecd.publisher.core.scan.PackScanner;
import cn.qwaecd.publisher.core.scan.ScanCache;
import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.scan.ScanRequest;
import cn.qwaecd.publisher.core.scan.ScanResult;
import cn.qwaecd.publisher.core.snapshot.BuildRequest;
import cn.qwaecd.publisher.core.snapshot.PackSource;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/// 将已校验配置转换为扫描请求，在私有工作目录锁内生成报告。
@NotNullByDefault
public final class ScanCommand {
    /// 工作目录相对于配置文件所在地。
    private final Path work;
    /// 用于识别和验证组包实例的项目配置文件。
    private final Path project;
    /// 与本地输入关联的上一次有效选择。
    private final ProjectSettings settings;
    /// 核心扫描参数，不传入任何凭据。
    private final ScanRequest request;
    /// 私钥引用与受保护的扫描范围来自同一次解析。
    private final ScanInputs inputs;

    /// 项目目录和配置只在命令内部使用。
    private final Path base;
    /// 经校验但未脱敏的项目配置，禁止直接序列化。
    private final JsonObject config;
    /// 构建时共用扫描锁，直至目标切换完成。
    private final boolean build;

    /// 命令级来源及快速模式开关。
    private final @Unmodifiable Set<String> flags;
    /// 仅用于平台请求，不进入扫描配置和报告。
    private final @Nullable InetSocketAddress proxy;

    /// 复用已经核对的项目设置，构建期间不再打开配置。
    public ScanCommand(Path file, JsonObject config, boolean build, Set<String> flags, @Nullable InetSocketAddress proxy,
                ProjectSettings settings, ScanInputs inputs) {
        this.settings = settings;
        this.project = file;
        this.proxy = proxy;
        this.flags = Set.copyOf(flags);
        this.config = config;
        this.build = build;
        base = Objects.requireNonNull(file.getParent());
        work = base.resolve(".publisher");
        this.inputs = inputs;
        request = inputs.request();
    }

    /// 工作目录被占用时立即返回空值；输入树内不创建报告或锁。
    public @Nullable JsonObject run(ScanProgress progress, List<String> warnings, List<String> errors,
                             boolean strict, boolean details) throws IOException, GeneralSecurityException, InterruptedException {
        if (work.startsWith(request.root()) || request.root().startsWith(work))
            throw new IOException();
        ScanPaths.check(Objects.requireNonNull(work.getParent()));
        ScanReport.directory(work);
        try (FileChannel channel = FileChannel.open(work.resolve("work.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             @Nullable java.nio.channels.FileLock lock = channel.tryLock()) {
            if (lock == null)
                return null;
            @Nullable var editor = InstanceBinding.detect(project, config, request.root(), settings.bound);
            try (@Nullable var lease = editor == null ? null : editor.lock(null)) {
                if (editor != null && build) {
                    if (settings.receiptDigest == null)
                        throw new cn.qwaecd.publisher.core.snapshot.VersionConflict("SYNC_REQUIRED");
                    editor.checkLoader(config.getAsJsonObject("game").get("loader_version").getAsString());
                }
                @Nullable var result = execute(progress, warnings, errors, strict, details, flags.contains("--fast"));
                if (result != null && editor != null)
                    result.add("instance", editor.describe());
                return result;
            }
        } catch (OverlappingFileLockException e) {
            return null;
        }
    }

    /// 快速模式下复制发现摘要不符时，仅以完整读取方式重试一次。
    private JsonObject execute(ScanProgress progress, List<String> warnings, List<String> errors,
                               boolean strict, boolean details, boolean fast)
            throws IOException, GeneralSecurityException, InterruptedException {
        Path cachePath = work.resolve("cache");
        var cache = new ScanCache(cachePath, fast);
        var result = PackScanner.scan(request, progress, cache);
        progress.reviewed(result);
        var selection = new SourceSelection(config.getAsJsonObject("sources"), flags, cachePath, proxy);
        result.warnings().forEach(w -> warnings.add(ScanReport.message(w)));
        result.errors().forEach(e -> errors.add(ScanReport.message(e)));
        selection.resolve(request.root(), result, warnings, errors, progress,
                flags.contains("--refresh") || flags.contains("--no-external") ? null : settings);
        if (fast)
            warnings.add("快速模式可能漏检同大小且修改时间相同的外部文件变化");
        if (strict && !warnings.isEmpty())
            errors.add("严格模式不允许扫描警告");
        JsonObject data = new JsonObject();
        if (build && errors.isEmpty()) {
            progress.signing();
            try {
                build(result, data, selection.links);
            } catch (IOException e) {
                if (fast && "INPUT_CHANGED".equals(e.getMessage())) {
                    warnings.clear();
                    warnings.add("输入变化，已重新计算全部摘要");
                    return execute(progress, warnings, errors, strict, details, false);
                }
                errors.add("构建或目录切换失败");
                new ScanReport(work, build).write(result, warnings, errors, details, selection, cache, data);
                throw e;
            } catch (GeneralSecurityException e) {
                errors.add("密钥、签名或完整性校验失败");
                new ScanReport(work, build).write(result, warnings, errors, details, selection, cache, data);
                throw e;
            }
        }
        try {
            return new ScanReport(work, build).write(result, warnings, errors, details, selection, cache, data);
        } catch (IOException e) {
            if (!data.has("verified"))
                throw e;
            warnings.add("已生成并验证候选，报告或日志未完整写入");
            data.remove("report");
            return data;
        }
    }

    /// 解析最终目标、密钥路径和更新说明。自动序号由验签后的订阅历史决定。
    private void build(ScanResult scan, JsonObject data, Map<String, List<PackSource>> sources)
            throws IOException, GeneralSecurityException {
        JsonObject pack = config.getAsJsonObject("pack");
        JsonObject game = config.getAsJsonObject("game");
        String name = config.getAsJsonObject("publish").get("target").getAsString();
        String url = config.getAsJsonObject("targets").getAsJsonObject(name).get("public_url").getAsString();
        Path output = base.resolve(config.getAsJsonObject("output").get("directory").getAsString()).resolve(name).normalize();
        @Nullable String change = pack.has("changelog_file") ? inputs.changelogFile() : ProjectInputs.field(pack, "changelog");
        var revision = pack.get("revision");
        var job = new BuildRequest(request.root(), work, output, url,
                pack.get("id").getAsString(), pack.get("name").getAsString(), pack.get("version").getAsString(),
                revision.getAsString().equals("auto") ? 0 : revision.getAsLong(), change,
                game.get("minecraft").getAsString(), game.get("loader").getAsString(), game.get("loader_version").getAsString(),
                inputs.privateKey(), inputs.trustedKeys(), scan);
        var result = SnapshotBuilder.build(job, sources, flags.contains("--allow-unchanged"), settings.snapshot());
        data.addProperty("unchanged", result.unchanged());
        data.addProperty("reusedObjects", result.reusedObjects());
        data.addProperty("target", name);
        data.addProperty("revision", result.revision());
        data.addProperty("manifestSha256", result.manifestSha256());
        data.addProperty("objects", result.objects());
        data.addProperty("verified", true);
    }
}
