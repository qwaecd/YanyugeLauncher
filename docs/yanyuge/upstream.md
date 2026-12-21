# 上游同步

`origin` 指向 [团队仓库](https://github.com/qwaecd/YanyugeLauncher)，
`upstream` 指向 [HMCL](https://github.com/HMCL-dev/HMCL)。不向 HMCL 推送或提交 PR。
从团队仓库重新克隆时，若缺少上游，执行 `git remote add upstream https://github.com/HMCL-dev/HMCL.git`。

## 首次推送

先用 `git branch -vv` 核对跟踪分支。由上游克隆的 main 可能仍跟踪 upstream/main，
此时避免无参数 pull 和 push。完成 [CI 检查](ci.md)后，获准发布仓库内容时先用
`git ls-remote --heads origin` 检查远端。若已有 main，先获取并比较双方历史，避免覆盖。
若远端为空且本地提交已审阅，使用 `git push -u origin main` 建立跟踪，随后复核。

## 例行同步

仅在团队安排同步时执行。日常开发使用独立分支，Agent 默认使用 `codex/` 前缀。

1. 确认工作区干净，从已对齐团队仓库的 main 开始。执行 `git fetch --no-tags upstream`。
2. 选定目标提交，记录完整 SHA。用 `git log --oneline <旧基准>..<目标>` 审阅变化，
   重点看许可证、构建、工作流、登录、数据读写与更新代码。尖括号内容需替换。
3. 建立 `sync/hmcl-<短SHA>` 分支，执行 `git merge --no-ff --no-commit <目标>`。
   逐项检查[修改清单](upstream-changes.md)，包括自动合并成功的文件。不要整批选择一侧。
4. 保留上游修复，重新接入仍需要的下游行为。无法安全解决时，在仅含本次合并的工作区用
   `git merge --abort` 退出并记录阻塞原因。
5. 按[开发验证](development.md)测试，更新基准、清单、CI 审查和变更记录。在团队仓库评审，
   保留合并历史，避免压缩掉上游祖先关系。记录测试结果和剩余风险。