package cn.qwaecd.publisher.core;

import org.jetbrains.annotations.NotNullByDefault;

import java.io.IOException;
import java.security.SignatureException;

/// 公开复验的安全诊断。只记录已验证的清单相对路径、稳定原因码和本地生成的说明。
@NotNullByDefault
public record RemoteFailure(String path, String reason, String message) {
    /// 统一终端、JSON 与发布报告的文件定位方式。
    public RemoteFailure {
        message = path + "：" + message;
    }

    /// 传输失败仍属于 I/O 错误，不能将远端不可用误报为内容损坏。
    @NotNullByDefault
    public static final class Unavailable extends IOException {
        /// 不附加可能含有查询参数或代理信息的原始异常。
        public final RemoteFailure failure;

        /// 根据受控文字创建网络错误。
        Unavailable(String path, String reason, String detail) {
            this(new RemoteFailure(path, reason, detail));
        }

        /// 保持异常消息与结构化诊断一致。
        private Unavailable(RemoteFailure failure) {
            super(failure.message());
            this.failure = failure;
        }
    }

    /// 长度或摘要不符仍按完整性失败处理。
    @NotNullByDefault
    public static final class Mismatch extends SignatureException {
        /// 不包含远端内容的文件级诊断。
        public final RemoteFailure failure;

        /// 只接收已验签路径和本地生成的比较结果。
        public Mismatch(String path, String reason, String detail) {
            this(new RemoteFailure(path, reason, detail));
        }

        /// 保持异常消息与结构化诊断一致。
        private Mismatch(RemoteFailure failure) {
            super(failure.message());
            this.failure = failure;
        }
    }
}
