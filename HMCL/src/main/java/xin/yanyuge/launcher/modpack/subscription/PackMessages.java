// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.MetadataRequest;
import xin.yanyuge.launcher.modpack.download.DownloadFailure;
import xin.yanyuge.launcher.modpack.publication.PackPublication;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.security.GeneralSecurityException;
import java.util.Objects;

import static xin.yanyuge.launcher.Distribution.text;

/// Plain text for trusted pack metadata and known failure categories.
@NotNullByDefault
final class PackMessages {
    /// Formats messages without retaining instance state.
    private PackMessages() {
    }

    /// Format only the exact loader change offered for approval.
    static String repair(DefaultGameInstance instance, PackPlan plan) {
        var component = plan.target().manifest().game();
        String actual = Objects.requireNonNullElse(Objects.requireNonNull(plan.loader()).actual(),
                text("未安装或组件信息不一致", "Missing or inconsistent"));
        return instance.getId() + " · " + component.loader().getPatchId() + "\n"
                + text("本地加载器与上次安装记录不一致。", "Local loader differs from the installed pack.") + "\n"
                + text("本地版本 ", "Local version ") + actual
                + text("，整合包要求 ", ", pack requires ") + component.loaderVersion()
                + text("。是否按整合包要求修复并继续？", ". Repair and continue?");
    }

    /// Use only trusted version labels and the stage of the failed operation.
    static String failure(DefaultGameInstance instance, PackInspection.Failure failure) {
        @Nullable PackPublication local = failure.local();
        @Nullable PackPublication remote = failure.remote();
        String stage = switch (failure.stage()) {
            case RECOVERY -> text("上次更新未能恢复", "Previous update could not be recovered");
            case SUBSCRIPTION -> text("订阅或签名无效", "Invalid subscription or signature");
            case FETCH -> text("无法获取或验证发布清单", "Could not fetch or verify the publication");
            case COMPARE -> text("无法比较本地文件和加载器", "Could not compare local files and loader");
            case LOADER -> {
                var component = Objects.requireNonNull(remote).manifest().game();
                yield text("加载器或整合包更新失败 ", "Loader or pack update failed ")
                        + component.loader().getPatchId() + " " + component.loaderVersion();
            }
            case APPLY -> text("下载、校验或应用更新失败", "Download, verification or update failed");
            case ADMISSION -> text("无法安全启动实例", "Could not safely start the instance");
        };
        return instance.getId() + (local == null ? "" : " · " + local.manifest().version())
                + (remote == null ? "" : " → " + remote.manifest().version()) + "\n" + reason(failure.error(), stage);
    }

    /// Source diagnostics can change independently of the category shown to the player.
    static String downloadReason(DownloadFailure.Kind kind) {
        return switch (kind) {
            case CHECKSUM -> text("文件 SHA-256 校验失败 ", "SHA-256 mismatch ");
            case PLATFORM -> text("下载平台不可用 ", "Download platform unavailable ");
            case UNAVAILABLE -> text("无可用来源或校验失败 ", "Unavailable or invalid file ");
        };
    }

    /// Only known safe error categories and signed relative paths are suitable for display.
    private static String reason(Throwable error, String stage) {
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
        if (error instanceof MetadataRequest.HttpFailure http)
            return stage + " (HTTP " + http.status + ")";
        if (error instanceof DownloadFailure download)
            return downloadReason(download.kind()) + download.path;
        if (!(error instanceof PackFailure failure))
            return stage;
        return switch (failure.kind) {
            case CONFLICT -> text("文件冲突 ", "Conflicting file ") + failure.path;
            case FORMAT -> text("发布清单格式不符合协议。", "Invalid publication format.");
            case SIGNATURE ->
                text("发布清单或签名无效。", "The publication or signature is invalid.");
            case BUSY ->
                text("实例正在运行或被占用。", "The instance is running or busy.");
            case STALE ->
                text("本地文件已改变，请重新检查更新。", "Local files changed. Check for updates again.");
            case EDITING ->
                text("组包模式已开启，请在发布工具中同步。", "Editing mode is active. Sync in the publisher.");
            case SYNC ->
                text("组包同步尚未完成。请在发布工具中完成同步或恢复备份。",
                        "Finish the sync or restore the backup in the publisher.");
            case MARKER ->
                text("组包记录与安装版本不符。请先备份修改，再到实例设置退出组包模式。",
                        "The editing record is stale. Back up your changes and exit editing mode in instance settings.");
            case COMPONENT ->
                text("Minecraft 版本或加载器类型不符，或此实例不支持换版。", "Incompatible Minecraft version, loader type or instance.");
            case UNAVAILABLE ->
                text("找不到适配此 Minecraft 版本的指定加载器。", "The pinned loader is unavailable for this Minecraft version.");
            case LOADER ->
                text("实例信息已改变或加载器校验失败，请重试。", "Instance changed or loader verification failed. Please retry.");
            case REVISION ->
                text("发布序号回退或冲突。", "The publication revision conflicts with the installed version.");
            case BINDING ->
                text("发布与当前订阅不匹配。", "The publication does not match this subscription.");
        };
    }
}
