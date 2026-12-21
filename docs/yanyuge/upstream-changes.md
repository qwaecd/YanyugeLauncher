# 上游修改清单

当前 HMCL 基准为 [a2c98af57](https://github.com/HMCL-dev/HMCL/commit/a2c98af57d21f90dd189b17fd5373f1908b5433b)。

```text
a2c98af57d21f90dd189b17fd5373f1908b5433b
```

| 上游路径 | 修改原因与范围 | 同步时复核 | 可移除条件 |
| --- | --- | --- | --- |
| [AGENTS.md](../../AGENTS.md) | 在原有 Java 规则前增加下游维护约束，确保 Agent 从根目录读取 | 对照上游新增要求，保留原规则适用范围 | 团队改用等效的统一入口 |
| `.gitignore` | 忽略根目录个人测试文件 | 仅匹配 `/temp/` | 上游提供同等规则 |
| `HMCL/build.gradle.kts` | 版本、签名、外壳图标及产物路径 | 核对图标组、内嵌外壳、标签和签名 | 上游提供等价发行配置 |
| `.github/workflows/gradle.yml` | 安装 Node.js 并调整产物名称和上传路径 | 核对图标依赖和无签名测试产物 | 上游支持同等构建环境与命名 |
| `Metadata.java` | 名称、应用标识和链接 | 核对共享目录、品牌及下载地址 | 支持外部品牌配置 |
| `ui/Controllers.java`、`ui/FXUtils.java`、`ui/main/MainPage.java` | 标题状态、自绘标题栏和窗口图标 | 复测验签、标题栏和任务栏图标 | 有等效品牌入口 |
| `ui/main/AboutPage.java`、`FeedbackPage.java` | 署名与反馈入口 | 保留上游版权和来源 | 支持自有页面配置 |
| `setting/Accounts.java`、`ui/account/` 下的 `AccountListItemSkin.java`、`CreateAccountPane.java`、`MicrosoftAccountLoginPane.java` | 身份和缺少 ID 提示 | 核对登录方式和安全提醒 | 支持独立信任策略 |
| `upgrade/IntegrityChecker.java` | 团队公钥和强制验签 | 验证错签、未签名与有效签名 | 支持独立发行方 |
| `upgrade/UpdateChecker.java`、`UpdateHandler.java`、`ui/main/SettingsPage.java` | 限制更新入口、停用历史迁移 | 检查更新源及共享文件 | 完成自有更新接入后重审 |

Java 路径相对于 `HMCL/src/main/java/org/jackhuang/hmcl/`。新增的团队专用文档不列入上表。
每次直接修改、删除或重命名上游文件时登记原路径。用 `git diff --name-status <基准SHA> HEAD`
核对已提交差异，另查工作区及暂存区。同步时将基准更新到实际合入的上游提交，移除已消失的差异。
