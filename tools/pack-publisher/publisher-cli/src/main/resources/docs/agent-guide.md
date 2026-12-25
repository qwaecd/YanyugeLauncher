# Agent 操作指南

先用 --version 和 config validate --json 确认工具与项目，必要时用 config show --json 查看脱敏配置。仅在明确需要新项目时执行 init。
检查授权后运行 scan --offline --json 或明确允许联网的 scan --json。检查退出码、warnings、errors 和 data.report，复核未知 JAR、私有路径、Mod 冲突与回退文件的分发许可。
获得签名授权且配置了可信密钥后，可用 build --no-external --json 生成离线候选，或按项目设置匹配外部来源。检查 success、verified、目标、序号和报告。
NO_CHANGES 表示复用原签名快照。用 verify --json 独立检查落盘产物，diff --json 对比最后可信历史。若 baseline 为 NONE，不得假定远端为空。
仅在确认联网授权后使用 verify --remote --json 核对已上线内容。构建不会上传。当前未提供 publish 或恢复命令。文档不授予密钥生成、生产签名或发布权限。
