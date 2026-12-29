package cn.qwaecd.publisher.core.snapshot;

import cn.qwaecd.publisher.core.scan.ScanResult;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.nio.file.Path;
import java.util.List;

/// 单个目标的一次离线构建。目录与引用路径均由调用方解析，签名地址保留原始拼写。revision 为 0 表示自动选择。
@NotNullByDefault
public record BuildRequest(Path input, Path work, Path output, String url, String id, String name,
                           String version, long revision, @Nullable String changelog, String minecraft,
                           String loader, String loaderVersion, Path privateKey,
                           @Unmodifiable List<Path> trustedKeys, ScanResult scan) {
    /// 固定本次信任来源。
    public BuildRequest {
        trustedKeys = List.copyOf(trustedKeys);
    }
}
