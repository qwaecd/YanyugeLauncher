package cn.qwaecd.publisher.cli.web;

import org.jetbrains.annotations.NotNullByDefault;

/// 轻量进度通知，无总量时只显示阶段及正在处理的相对路径。
@NotNullByDefault
@FunctionalInterface
interface WebProgress {
    /// 不向监听方提供文件内容、密钥路径或连接参数。
    void update(String phase, String detail, int completed, int total);
}
