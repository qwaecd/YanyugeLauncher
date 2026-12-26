package cn.qwaecd.publisher.core;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.net.InetSocketAddress;

/// 单次命令的公开校验参数。连接、等待响应头、读取完整响应体分别计时。
@NotNullByDefault
public record RemoteOptions(int connectSeconds, int requestSeconds, int readSeconds,
                            @Nullable InetSocketAddress proxy) {
    /// 保持原有远程校验时限。未指定代理时沿用 JDK 的默认选择器。
    public static final RemoteOptions DEFAULT = new RemoteOptions(8, 30, 60, null);

    /// 核心调用方也不能意外关闭截止时间。
    public RemoteOptions {
        if (connectSeconds <= 0 || requestSeconds <= 0 || readSeconds <= 0)
            throw new IllegalArgumentException("INVALID_VERIFY_TIMEOUT");
    }
}
