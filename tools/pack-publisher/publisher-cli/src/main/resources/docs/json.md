# 结果与错误码

--json 在 stdout 返回单个 schemaVersion 1 文档，含 command、success、status、exitCode、durationMs、data、warnings 和 errors。
错误包含 code、message 和 retryable。诊断写 stderr。0 成功，1 内部错误，2 参数错误，3 配置错误，4 输入或扫描失败，
5 构建失败，6 密钥、签名或完整性失败，7 版本或身份冲突，8 网络或存储访问失败，9 认证或权限，10 已存储但必要公开复验未通过，11 未完成事务，12 工作目录占用，130 操作中断。NO_CHANGES 为成功状态，退出码 0。扫描失败时 data 仍可包含报告位置。

sync --json 成功时读取 data.state。EMPTY 表示该目标无发布记录，CURRENT 表示本机已基于团队版本，UPDATE 表示有更新，UNTRACKED 表示还没有可信的工作基线。后两种状态需要确认本次 plan。baseRevision 和 remoteRevision 为十进制字符串，以免长整数被截断。entries 按 index 编号，action 为 ADD、UPDATE、REMOVE、BOTH、LOCAL 或 CONFLICT，只有 CONFLICT 要选择。field 表示项目设置，文件项缺少 local 或 remote 表示该侧无文件。

有 canCompare 的条目可用 --detail，结果为 DETAIL 和 differences。--apply 成功返回 SYNCED、backup 和实际文件变动数 updated。RECOVERY 和 backup 表示需要恢复上次中断。--restore 成功返回 RESTORED。SYNC_REQUIRED、SYNC_CHANGED、SYNC_CONFLICT、SYNC_RECOVERY 等错误退出 7，详见 docs commands/sync。

instance 返回 bound。已识别的组包实例另有 name、version 和文本 revision，表示实例名和启动器安装的版本。sync 的检查结果中可带 instance。首次采用相同的安装版会返回 UNTRACKED 和 baseRevision，仍需确认计划。SYNC_INSTANCE_ 开头的错误退出 7，按提示核对实例、测试目标、签名和占用。

verify --remote 的文件级错误额外包含 path 和 reason。path 只显示清单中的相对路径或元数据文件名。publish 最终公开复验失败、status 公开查询出错时请查看 data.publicError 的 path、reason 和 message。详细参数见 docs commands/verify。
