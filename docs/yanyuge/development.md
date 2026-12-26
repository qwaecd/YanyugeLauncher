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

## Windows 实例回收

普通整合包安装失败清理、更新回滚和手动删除实例共用 `HMCLGameRepository.moveToTrash`。
[WindowsTrash](../../HMCL/src/main/java/xin/yanyuge/launcher/WindowsTrash.java) 使用已有 JNA 依赖，
在 Windows 回收请求中增加 [FOF_SILENT](https://learn.microsoft.com/windows/win32/api/shellapi/ns-shellapi-shfileopstructw)。
原生接口不可用或禁用时沿用 HMCL 原有处理，仍可能显示系统进度窗。烟雨阁订阅的暂存目录清理不经过回收站。

运行 `.\gradlew.bat :HMCL:test --tests xin.yanyuge.launcher.WindowsTrashTest` 检查调用参数及返回值。
在 Windows 上用独立临时仓库和大量空文件模拟首装失败、更新中断，确认没有资源管理器进度窗，
检查回收站内对应的 `_removed` 目录以及回滚后的原实例内容。手动删除仍应先显示启动器的确认框。
