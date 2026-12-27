// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.setting.GameSettings;
import org.jackhuang.hmcl.task.Task;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.modpack.subscription.PackTrust.Publication;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.file.*;
import java.security.GeneralSecurityException;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static xin.yanyuge.launcher.Distribution.text;

/// One launch attempt. Never use a default subscription or the abnormal-exit flag for update decisions.
@NotNullByDefault
final class PackCheck {
    /// The only possible continuations of a completed check.
    @NotNullByDefault
    enum Result {
        /// Hand off to HMCL exactly once.
        LAUNCH,
        /// Stop without displaying a failure.
        CANCEL,
        /// Require an explicit choice to continue with the previous installation.
        ASK,
        /// A local loader edit requires a choice before starting any installation.
        CONFIRM,
        /// Recovery or admission failed. A launch would be unsafe.
        REPAIR
    }

    /// Same repository and ID throughout, refreshed after a metadata replacement or recovery.
    private DefaultGameInstance instance;
    /// Exact signed plan presented to the player. Confirmation consumes it once.
    private @Nullable PackPlan approval;
    /// Target to validate under the launch lease after installation.
    private @Nullable Publication expected;
    /// Repository-specific dependencies.
    private final DefaultDependencyManager manager;
    /// Deferred so an ordinary or unchecked launch does not require production keys.
    private final Callable<PackTrust> keys;
    /// Process lease owned by the surrounding launcher.
    private final PackGame game;
    /// True only between detecting pending work and completing recovery, or during admission.
    private boolean blocked;
    /// Sanitized stage description.
    private String stage = "";
    /// Last trusted local display version.
    private @Nullable Publication local;
    /// Last trusted target display version.
    private String remote = "";
    /// Plain text for the decision dialog. Never include raw exceptions.
    private String message = "";

    /// No disk or network access at construction.
    PackCheck(DefaultGameInstance instance, DefaultDependencyManager manager, Callable<PackTrust> keys, PackGame game) {
        this.instance = instance;
        this.manager = manager;
        this.keys = keys;
        this.game = game;
    }

    /// Read the inherited value on FX. The first installation already consumed its publication.
    static boolean enabled(GameSettings.Effective settings, boolean justInstalled) {
        return !justInstalled && !settings.getInheritable(GameSettings::notCheckGameProperty);
    }

    /// Pending work takes precedence even if the subscription is missing or unreadable.
    boolean pending() {
        return pending(instance);
    }

    /// A missing configuration alone cannot identify a server pack, but a transaction must be recovered.
    static boolean pending(DefaultGameInstance instance) {
        Path home = instance.getInstanceRoot().resolve(".hmcl/state/yanyuge-pack");
        return Files.exists(home.resolve("active"), NOFOLLOW_LINKS) || Files.exists(home.resolve("scratch"), NOFOLLOW_LINKS);
    }

    /// Preserve ordinary and other-provider launches, even in an unprovisioned build.
    boolean managed() {
        return pending() || PackSubscriptions.recognizes(instance.getModpackConfigurationFile());
    }

    /// Recovery is independent. Continuing after an ordinary error enters admission directly.
    Task<Result> run(boolean enabled) {
        return run(enabled, null);
    }

    /// Resume the reviewed plan without fetching a different publication behind the dialog.
    Task<Result> confirm() {
        return run(true, Objects.requireNonNull(approval));
    }

    /// The admitted snapshot is used directly, without consulting the current UI selection.
    DefaultGameInstance instance() {
        return instance;
    }

    /// An approved local repair is still re-planned under the instance lock.
    private Task<Result> run(boolean enabled, @Nullable PackPlan approved) {
        local = null;
        remote = "";
        approval = null;
        expected = null;
        return Task.composeAsync(() -> {
            boolean recovery = pending();
            blocked = recovery;
            stage = text("上次更新未能恢复", "Previous update could not be recovered");
            if (!recovery && !enabled)
                return Task.completed(null);
            if (!recovery)
                stage = text("订阅或签名无效", "Invalid subscription or signature");
            PackTrust trust = keys.call();
            if (recovery) {
                new PackUpdate(instance, trust, game::launching).recover();
                instance = manager.getGameRepository().getInstance(instance.getId());
            }
            blocked = false;
            if (!enabled)
                return Task.completed(null);
            stage = text("订阅或签名无效", "Invalid subscription or signature");
            PackPlanner.checkedRoot(instance);
            var installed = new PackSubscriptions(instance, trust).load()
                    .orElseThrow(() -> new IOException("Missing subscription"));
            local = installed;
            if (PackLoader.supported(installed.manifest().game().loader()))
                instance = PackMetadata.current(instance);
            var update = new PackUpdate(instance, trust, game::launching);
            stage = text("无法获取或验证发布清单", "Could not fetch or verify the publication");
            Publication target = approved == null ? new PackClient(trust).check(installed) : approved.target();
            remote = target.manifest().version();
            stage = text("无法比较本地文件和加载器", "Could not compare local files and loader");
            PackPlan plan = approved == null ? update.plan(target) : approved;
            var component = target.manifest().game();
            if (approved == null && plan.needsConfirmation()) {
                approval = plan;
                String actual = Objects.requireNonNullElse(Objects.requireNonNull(plan.loader()).actual(),
                        text("未安装或组件信息不一致", "Missing or inconsistent"));
                message = instance.getId() + " · " + component.loader().getPatchId() + "\n"
                        + text("本地加载器与上次安装记录不一致。", "Local loader differs from the installed pack.") + "\n"
                        + text("本地版本 ", "Local version ") + actual
                        + text("，整合包要求 ", ", pack requires ") + component.loaderVersion()
                        + text("。是否按整合包要求修复并继续？", ". Repair and continue?");
                return Task.completed(null);
            }
            expected = target;
            stage = plan.changesLoader()
                    ? text("加载器或整合包更新失败 ", "Loader or pack update failed ")
                            + component.loader().getPatchId() + " " + component.loaderVersion()
                    : text("下载、校验或应用更新失败", "Download, verification or update failed");
            return approved == null ? update.apply(manager, plan) : update.applyApproved(manager, plan);
        }).thenRunAsync(() -> {
            if (approval != null)
                return;
            blocked = true;
            stage = text("无法安全启动实例", "Could not safely start the instance");
            try {
                game.reserve(instance);
            } catch (AccessDeniedException e) {
                // Preserve launch access on read-only installations without bypassing unfinished work.
                Path home = instance.getInstanceRoot().resolve(".hmcl/state/yanyuge-pack");
                if (enabled || !Files.notExists(home.resolve("active"), NOFOLLOW_LINKS)
                        || !Files.notExists(home.resolve("scratch"), NOFOLLOW_LINKS))
                    throw e;
            }
            // Another launcher can finish a transaction while the failure dialog is open.
            // Reload only the instance snapshot on unchecked launches, without fetching or repairing anything.
            instance = PackMetadata.current(instance);
            if (expected != null) {
                var target = expected.manifest().game();
                if (PackLoader.supported(target.loader()) && !PackLoader.matches(target, PackLoader.installed(instance, target)))
                    throw new IOException("Server pack loader mismatch");
            }
        }).handleAsync((ignored, error) -> {
            if (error == null)
                return approval == null ? Result.LAUNCH : Result.CONFIRM;
            game.release();
            if (error instanceof CancellationException || error instanceof InterruptedException)
                return Result.CANCEL;
            boolean unsafe = blocked || error instanceof PackUpdate.RecoveryException;
            @Nullable String missing = unsafe ? null : unusable();
            String reason = reason(error);
            message = instance.getId() + (local == null ? "" : " · " + local.manifest().version())
                    + (remote.isEmpty() ? "" : " → " + remote) + "\n" + reason;
            if (missing != null)
                message += "\n" + text("必需组件或文件不可用 ", "Required component or file unavailable ") + missing;
            return unsafe || missing != null ? Result.REPAIR : Result.ASK;
        });
    }

    /// Do not offer an old launch if its signed loader pin or required files are missing.
    private @Nullable String unusable() {
        if (local == null)
            return null;
        try {
            Path root = PackPlanner.checkedRoot(instance);
            var baseline = local.manifest().game();
            if (PackLoader.supported(baseline.loader())) {
                instance = PackMetadata.current(instance);
                if (!PackLoader.matches(baseline, PackLoader.installed(instance, baseline)))
                    return baseline.loader().getPatchId() + " " + baseline.loaderVersion();
            }
            for (var entry : local.manifest().files()) {
                if (!entry.required())
                    continue;
                @Nullable PackPlan.Content bytes = PackStorage.content(PackStorage.resolve(root, entry.path(), false));
                if (bytes == null || !bytes.matches(entry))
                    return entry.path();
            }
            return null;
        } catch (IOException e) {
            return text("实例目录", "Instance directory");
        }
    }

    /// Sanitized instance and version context for a failed attempt.
    String message() {
        return message;
    }

    /// Only known safe error categories and signed relative paths are suitable for display.
    private String reason(Throwable error) {
        if (error instanceof PackUpdate.RecoveryException)
            return text("更新未能安全收尾，请先修复。", "Update recovery is required.");
        if (error instanceof GeneralSecurityException)
            return text("整合包验签公钥未配置或不可用。", "The pack verification key is unavailable.");
        if (error instanceof HttpTimeoutException || error instanceof SocketTimeoutException)
            return text("请求发布清单超时。", "The publication request timed out.");
        if (error instanceof ConnectException || error instanceof UnknownHostException)
            return text("无法连接整合包服务。", "The pack service is unreachable.");
        if (error instanceof AccessDeniedException)
            return text("文件被占用或没有访问权限。", "A file is busy or access was denied.");
        if (error instanceof FileSystemException fs) {
            String detail = String.valueOf(fs.getReason()).toLowerCase(java.util.Locale.ROOT);
            if (detail.contains("space") || detail.contains("空间"))
                return text("磁盘空间不足。", "Insufficient disk space.");
            return text("文件被占用或目录不可写。", "A file is busy or the directory is not writable.");
        }
        String detail = String.valueOf(error.getMessage());
        if (detail.startsWith("Server pack HTTP ") && detail.matches("Server pack HTTP [0-9]{3}"))
            return stage + " (" + detail.substring(12) + ")";
        if (detail.startsWith("Server pack path conflict: "))
            return text("文件冲突 ", "Conflicting file ") + detail.substring("Server pack path conflict: ".length());
        if (detail.startsWith("Invalid signed manifest: "))
            return text("发布清单格式不符合协议。", "Invalid publication format.");
        if (detail.startsWith("No verified download for ")) {
            String path = detail.substring("No verified download for ".length());
            boolean platform = false;
            for (Throwable failure : error.getSuppressed()) {
                if ("Pack checksum mismatch".equals(failure.getMessage()))
                    return text("文件 SHA-256 校验失败 ", "SHA-256 mismatch ") + path;
                platform |= String.valueOf(failure.getMessage()).startsWith("Platform lookup failed for ");
            }
            return (platform ? text("下载平台不可用 ", "Download platform unavailable ")
                    : text("无可用来源或校验失败 ", "Unavailable or invalid file ")) + path;
        }
        return switch (detail) {
            case "Invalid server pack signature", "Invalid server pack signature encoding", "Invalid publication size" ->
                text("发布清单或签名无效。", "The publication or signature is invalid.");
            case "Pack instance running", "Pack instance busy" ->
                text("实例正在运行或被占用。", "The instance is running or busy.");
            case "Server pack component change unsupported" ->
                text("Minecraft 版本或加载器类型不符，或此实例不支持换版。", "Incompatible Minecraft version, loader type or instance.");
            case "Server pack loader unavailable" ->
                text("找不到适配此 Minecraft 版本的指定加载器。", "The pinned loader is unavailable for this Minecraft version.");
            case "Server pack loader mismatch", "Stale instance manifest" ->
                text("实例信息已改变或加载器校验失败，请重试。", "Instance changed or loader verification failed. Please retry.");
            case "Server pack revision rollback", "Conflicting publication at the installed revision" ->
                text("发布序号回退或冲突。", "The publication revision conflicts with the installed version.");
            case "Server pack subscription mismatch" ->
                text("发布与当前订阅不匹配。", "The publication does not match this subscription.");
            default -> stage;
        };
    }
}
