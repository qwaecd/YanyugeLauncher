# 结果与错误码

--json 在标准输出返回单个 schemaVersion 1 文档。command、success、status、exitCode、durationMs、
data、warnings 和 errors 分别表示命令、成功标志、状态、退出码、耗时、结果、警告和错误。
错误包含 code、message 和 retryable。诊断写标准错误。0 成功，1 内部错误，2 参数错误，3 配置错误。
