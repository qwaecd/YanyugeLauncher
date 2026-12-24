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
        /// Recovery or admission failed. A launch would be unsafe.
        REPAIR
    }

    /// The instance selected at click time.
    private final DefaultGameInstance instance;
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
        local = null;
        remote = "";
        return Task.composeAsync(() -> {
            boolean recovery = pending();
            blocked = recovery;
            stage = text("上次更新未能恢复", "Previous update could not be recovered");
            if (!recovery && !enabled)
                return Task.completed(null);
            if (!recovery)
                stage = text("订阅或签名无效", "Invalid subscription or signature");
            PackTrust trust = keys.call();
            var update = new PackUpdate(instance, trust, game::launching);
            if (recovery)
                update.recover();
            blocked = false;
            if (!enabled)
                return Task.completed(null);
            stage = text("订阅或签名无效", "Invalid subscription or signature");
            PackPlanner.checkedRoot(instance);
            var installed = new PackSubscriptions(instance, trust).load()
                    .orElseThrow(() -> new IOException("Missing subscription"));
            local = installed;
            stage = text("无法获取或验证发布清单", "Could not fetch or verify the publication");
            Publication target = new PackClient(trust).check(installed);
            remote = target.manifest().version();
            stage = text("无法比较本地文件", "Could not compare local files");
            PackPlan plan = update.plan(target);
            stage = text("下载、校验或应用更新失败", "Download, verification or update failed");
            return update.apply(manager, plan);
        }).thenRunAsync(() -> {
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
        }).handleAsync((ignored, error) -> {
            if (error == null)
                return Result.LAUNCH;
            game.release();
            if (error instanceof CancellationException || error instanceof InterruptedException)
                return Result.CANCEL;
            boolean unsafe = blocked || error instanceof PackUpdate.RecoveryException;
            @Nullable String missing = unsafe ? null : unusable();
            String reason = reason(error);
            message = instance.getId() + (local == null ? "" : " · " + local.manifest().version())
                    + (remote.isEmpty() ? "" : " → " + remote) + "\n" + reason;
            if (missing != null)
                message += "\n" + text("必需文件不可用 ", "Required file unavailable ") + missing;
            return unsafe || missing != null ? Result.REPAIR : Result.ASK;
        });
    }

    /// Only a failed enabled check with a trusted baseline may inspect required files.
    private @Nullable String unusable() {
        if (local == null)
            return null;
        try {
            Path root = PackPlanner.checkedRoot(instance);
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
                text("Minecraft 或加载器版本改变，无法更新。", "Minecraft or loader changes are unsupported.");
            case "Server pack revision rollback", "Conflicting publication at the installed revision" ->
                text("发布序号回退或冲突。", "The publication revision conflicts with the installed version.");
            case "Server pack subscription mismatch" ->
                text("发布与当前订阅不匹配。", "The publication does not match this subscription.");
            default -> stage;
        };
    }
}
