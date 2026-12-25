package cn.qwaecd.publisher.core;

import org.jetbrains.annotations.NotNullByDefault;

import java.io.IOException;

/// 版本或未完成事务冲突，原因码不携带用户提供的内容。
@NotNullByDefault
public final class VersionConflict extends IOException {
    /// 创建可传递给 CLI 的稳定原因码。
    VersionConflict(String code) {
        super(code);
    }
}
