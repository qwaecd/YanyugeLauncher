package cn.qwaecd.publisher.cli.web;

import cn.qwaecd.publisher.cli.project.ReleaseTarget;
import cn.qwaecd.publisher.core.SnapshotChecks;
import cn.qwaecd.publisher.core.publish.Publication;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;
import java.util.Objects;
import java.util.UUID;

/// 只保留已复验的候选摘要与一次性发布许可，不从页面反推发布权限。
@NotNullByDefault
final class WebRelease {
    /// 预演和发布共用服务端批准的网络策略。
    private final @Nullable InetSocketAddress proxy;
    /// 验签时取得的清单摘要。
    private @Nullable String digest;
    /// 每次请求都先取走许可，即使后续校验失败也不能重放。
    private @Nullable Confirmation pending;

    /// 预演计划及同一次预演签发的随机码。
    @NotNullByDefault
    private record Confirmation(Publication.Plan plan, String code) {
    }

    /// 每个项目会话独立维护发布状态。
    WebRelease(@Nullable InetSocketAddress proxy) {
        this.proxy = proxy;
    }

    /// 切换项目或重新扫描后必须重新验签。
    void reset() {
        digest = null;
        pending = null;
    }

    /// 提供给下一次构建用作替换前置条件。
    String digest() {
        return Objects.requireNonNull(digest);
    }

    /// 已核对候选才提供查看与预演入口。
    boolean ready() {
        return digest != null;
    }

    /// 任何动作都使旧确认失效，只有带正确确认码的发布请求能取回原计划。
    Publication.@Nullable Plan consume(String action, JsonObject request) throws WebProblem {
        @Nullable Confirmation offered = pending;
        pending = null;
        if (!action.equals("publish"))
            return null;
        if (offered == null || !request.has("confirm") || !offered.code().equals(WebProblem.text(request, "confirm")))
            throw new WebProblem("PREVIEW_REQUIRED", "请先重新预演，核对上传计划后再确认发布。");
        return offered.plan();
    }

    /// 在生成展示内容之前独立核验候选，并与本次构建返回的摘要对照。
    JsonObject candidate(WebProject project, @Nullable JsonObject built)
            throws IOException, GeneralSecurityException, InterruptedException {
        var checks = project.target.checks();
        String current = checks.verify(false).manifestSha256();
        if (built != null && !built.get("manifestSha256").getAsString().equals(current))
            throw changed();
        var data = project.candidate(checks, built != null && built.get("unchanged").getAsBoolean());
        digest = current;
        return data;
    }

    /// 每次操作重新验签和检查完整性。已有候选被替换时必须返回差异页，不能复用原来的确认。
    private static WebProblem changed() {
        return new WebProblem("CANDIDATE_CHANGED", "本地产物已变化，请重新读取候选，核对文件差异后再预演。");
    }

    /// 对比会话记录。预演和正式发布都重新读取候选，正式写入前还需持锁复核。
    private SnapshotChecks checked(WebProject project) throws IOException, GeneralSecurityException, InterruptedException {
        if (digest == null)
            throw new WebProblem("NO_CANDIDATE", "请先读取或生成已签名的本地包。");
        var checks = project.target.checks();
        if (!checks.verify(false).manifestSha256().equals(digest))
            throw changed();
        return checks;
    }

    /// 独立复验公开来源。
    int verify(WebProject project) throws IOException, GeneralSecurityException, InterruptedException {
        return checked(project).verify(true, project.target.options(proxy)).remoteSourcesChecked();
    }

    /// 只读查询，不生成计划。
    JsonObject status(WebProject project) throws IOException, GeneralSecurityException, InterruptedException {
        return WebProject.publication(project.target.publish(project.connections, checked(project),
                Publication.Mode.STATUS, project.target.options(proxy), null));
    }

    /// 仅发送允许公开的上传摘要和一次性随机码。
    JsonObject preview(WebProject project, WebProgress progress) throws IOException, GeneralSecurityException, InterruptedException {
        var observer = new PublicationProgress(null, progress);
        var result = WebProject.publication(project.target.publish(project.connections, checked(project),
                Publication.Mode.PREVIEW, project.target.options(proxy), observer));
        var offered = new Confirmation(Objects.requireNonNull(observer.actual), UUID.randomUUID().toString());
        result.addProperty("confirm", offered.code());
        result.add("uploads", new Gson().toJsonTree(offered.plan().uploads()));
        pending = offered;
        return result;
    }

    /// 只接受已经消费过的原始预演计划，持锁重算不一致时在首个写入前终止。
    JsonObject publish(WebProject project, Publication.Plan expected, WebProgress progress)
            throws IOException, GeneralSecurityException, InterruptedException {
        return WebProject.publication(project.target.publish(project.connections, checked(project),
                Publication.Mode.PUBLISH, project.target.options(proxy), new PublicationProgress(expected, progress)));
    }

    /// 在核心发布流程的第一次写入之前比对预演依据，包含实际存储位置、候选、远端状态和上传对象。
    @NotNullByDefault
    private static final class PublicationProgress implements Publication.Listener {
        /// 正式发布时由上一轮预演提供；预演本身不要求已有计划。
        private final Publication.@Nullable Plan expected;
        /// 转发已核对过的阶段和计数。
        private final WebProgress receiver;
        /// 只有计划计算完成时才存在。
        private Publication.@Nullable Plan actual;

        /// 每次连接独立记录一次预演或正式发布。
        PublicationProgress(Publication.@Nullable Plan expected, WebProgress receiver) {
            this.expected = expected;
            this.receiver = receiver;
        }

        /// 计划过期必须重新获得授权，不允许以重新计算的计划继续写入。
        @Override
        public void planned(Publication.Plan plan) throws IOException {
            if (expected != null && !plan.equals(expected))
                throw new ReleaseTarget.Failure(7, "PLAN_CHANGED", "目标、远端版本或待上传文件已变化。请重新预演并核对差异。");
            actual = plan;
        }

        /// 只汇报已完成对象数，不推算未知的上传时长。
        @Override
        public void progress(String phase, int completed, int total) {
            receiver.update(phase, "", completed, total);
        }
    }
}
