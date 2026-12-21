# 首次推送与 CI 审查

团队 GitHub Actions 在 `CI=true` 下构建 `YanyugeLauncher-*-ci.*`，不签名、不发布。
正式构建在团队环境从已审核标签重新构建，不直接签署 CI 产物。参见[发行配置](../../yanyuge/README.md)。

以下结论来自[当前基准](upstream-changes.md)的[工作流](../../.github/workflows)和
[辅助脚本](../../.github/scripts)静态检查。未验证 GitHub 端 Actions 设置、Secrets 和实际运行结果。

| 工作流 | 触发与影响 | 团队处理 |
| --- | --- | --- |
| `gradle.yml` | 所有 push；PR 排除 Markdown、文档及问题模板等。跨平台构建，部分任务上传安装包，失败时上传测试报告 | 首次仅推送文档也可能消耗 CI 额度。检查产物和报告的可见性 |
| `check-codes.yml` | Java 或 properties 的 push 和 PR，检查代码风格和翻译，生成检查产物 | 保留检查，关注首次推送涉及的历史文件 |
| `check-codes-comment.yml` | Check Codes 完成后，针对失败的 PR 检查读取产物并写入评审 | 复查产物来源、PR 关联与写权限 |
| `pr-size-label.yml` | pull_request_target 或手动触发，可修改标签 | 保持脚本来自受信分支，禁止执行外部 PR 代码 |
| `mirror.yml` | push 或手动触发，仅 HMCL-dev/HMCL 可运行镜像任务，强制同步 Gitee 和 CNB | 保留仓库判断，禁止移除限制或配置上游镜像令牌 |
| `release.yml` | 手动触发，仅 HMCL-dev 所有者可运行发布任务，涉及 GitHub 和 CNB | 保留限制，自有发布另建流程 |

`.cnb/` 和 `.gitee/` 当前仅含问题模板配置。同步后重新检查新增自动化。

## 推送前检查

- 确认目标为 qwaecd/YanyugeLauncher，核对 Actions 启用状态、预算、默认令牌权限及产物保留时间。
- 检查 `MICROSOFT_AUTH_ID` 和 `CURSEFORGE_API_KEY` 的使用与分发授权。普通构建不要接入生产签名密钥。
- 审阅变动的第三方 Actions、脚本、触发事件和外部写入地址。若上游发布或镜像限制失效，先隔离任务再推送。
- 首推后检查实际触发列表，确认没有向外部仓库写入，区分测试产物与正式发行。