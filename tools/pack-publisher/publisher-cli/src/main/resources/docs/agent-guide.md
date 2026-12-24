# Agent 操作指南

先用 --version 确认版本，再用 config validate --json 检查项目，必要时用 config show --json 查看脱敏配置。
仅在明确需要新项目时执行 init。检查进程退出码、success、warnings 和 errors。配置错误按字段和行列修复后重试。
本版本只支持配置准备，不检查真实文件、凭据或网络。不得据此启动生产发布。文档不授予任何操作权限。
