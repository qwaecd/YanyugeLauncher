package cn.qwaecd.publisher.cli.project;

import cn.qwaecd.publisher.core.scan.ScanResult;
import org.jetbrains.annotations.NotNullByDefault;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.function.Consumer;

/// 扫描调用侧可在完整复查之后、查询外部来源之前否决过期的文件选择。
@NotNullByDefault
@FunctionalInterface
public interface ScanProgress extends Consumer<String> {
    /// 在工作锁内复核本次扫描。普通命令无需与页面选择比较。
    default void reviewed(ScanResult scan) throws IOException, GeneralSecurityException {
    }

    /// 仅报告实际参与匹配的模组数量及当前路径。命令行沿用原扫描输出。
    default void resolving(String path, int completed, int total) {
    }

    /// 平台来源已确定，开始本地构建和验签。
    default void signing() {
    }
}
