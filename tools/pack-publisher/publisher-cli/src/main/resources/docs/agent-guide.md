# Agent 操作指南

先用 --version 和 config validate --json 确认工具与项目，必要时用 config show --json 查看脱敏配置。仅在明确需要新项目时执行 init。
检查授权后运行 scan --offline --json 或明确允许联网的 scan --json。检查退出码、warnings、errors 和 data.report，复核未知 JAR、私有路径、Mod 冲突与回退文件的分发许可。
获得签名授权且配置了可信密钥后，可用 build --no-external --json 生成离线候选，或按项目设置匹配外部来源。检查 success、verified、目标、序号和报告。
构建不会上传。当前未提供独立 verify、diff、publish 或恢复命令。文档不授予密钥生成、生产签名或发布权限。
