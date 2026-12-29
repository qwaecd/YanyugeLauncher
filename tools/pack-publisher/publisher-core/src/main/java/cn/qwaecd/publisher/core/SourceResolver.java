package cn.qwaecd.publisher.core;

import cn.qwaecd.publisher.core.snapshot.PackSource;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/// 仅接收已识别 Mod，按平台配置顺序返回结果。
@NotNullByDefault
public interface SourceResolver {
    /// 单个平台的结果，不携带响应正文、令牌或内部 URL。
    @NotNullByDefault
    record Attempt(String provider, String status, boolean cached, @Nullable PackSource source) {
    }

    /// 网络错误按平台返回。输入变化及读取失败上抛。
    @Unmodifiable List<Attempt> resolve(Path file, String sha256, long size) throws IOException, InterruptedException;
}
