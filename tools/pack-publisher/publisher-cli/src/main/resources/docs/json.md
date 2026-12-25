# 结果与错误码

--json 在 stdout 返回单个 schemaVersion 1 文档，含 command、success、status、exitCode、durationMs、data、warnings 和 errors。
错误包含 code、message 和 retryable。诊断写 stderr。0 成功，1 内部错误，2 参数错误，3 配置错误，4 输入或扫描失败，
5 构建失败，6 密钥、签名或完整性失败，7 版本或身份冲突，8 网络或存储访问失败，9 认证或权限，10 已存储但必要公开复验未通过，11 未完成事务，12 工作目录占用，130 操作中断。NO_CHANGES 为成功状态，退出码 0。扫描失败时 data 仍可包含报告位置。
