# 开发与验证

从 [AGENTS.md](../../AGENTS.md) 读取 Java 编码要求，保持上游文件原有布局。
在仓库根目录执行 `java -version` 和 `.\gradlew.bat --version` 核对环境。上游构建说明要求 JDK 17+。

| 变更 | 验证方式 |
| --- | --- |
| 仅文档 | 检查链接、路径、命令与实现是否一致，检查新增文件是否被忽略 |
| Java 或资源 | 运行受影响模块测试，如 `.\gradlew.bat :HMCL:test`，对修改的界面做启动冒烟测试 |
| Java 或翻译 | 同步执行 CI 中的 `.\gradlew.bat checkstyle checkTranslations` |
| 构建、依赖或同步上游 | `.\gradlew.bat build`，涉及发行包装时再运行 `.\gradlew.bat makeExecutables` |
| 账号、数据或更新 | 使用测试账号、临时目录和测试密钥，覆盖失败与恢复路径，见[安全规范](security.md) |

交付前检查 `git status --short`、`git diff --check` 和 `git diff --cached --check`。
未跟踪文件需另行检查。报告实际运行的命令、结果和未覆盖场景。构建失败时保留可复现步骤并脱敏日志。