package cn.qwaecd.publisher.core.history;

import org.jetbrains.annotations.NotNullByDefault;

import java.nio.file.Path;

/// 仅定义项目事务标记位置，供历史检查和事务所有者共用。
@NotNullByDefault
public final class TransactionPaths {
    /// 仅提供无状态操作。
    private TransactionPaths() {
    }

    /// 整个项目共用一个中断标记，与既有 work.lock 的作用域相同。
    public static Path pending(Path work) {
        return work.resolve("sync/pending.json");
    }
}
