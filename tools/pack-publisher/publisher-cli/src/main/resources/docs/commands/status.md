# status

status --target staging --json 要求本地候选、公钥和存储读取权限。可用 --output 指定产物根目录。读取存储及公开地址，不改文件。
核对 revision、storageRevision、publicRevision、pendingTransaction 和两端状态。SYNCED 表示可信清单一致。DIFFERENT 表示已验签但内容不同。MISSING、INVALID、UNAVAILABLE 均需核查。退出 0 表示查询完成，请检查各状态字段。
--proxy 同时用于 COS 连接和公开请求。公开查询使用 [verify] 及其命令行覆盖值，失败详情见 data.publicError。示例见 docs commands/verify。
