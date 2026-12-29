# publish

    publish --target staging --dry-run --json
    publish --target staging --json

可用 --output 覆盖产物根目录。必须已有可信完整候选。预演读取真实存储，返回 uploadObjects、uploadBytes、skipObjects、skipBytes，不创建事务或历史。
正式命令会写入对象、元数据、历史和报告。退出 10 表示已存储但尚未公开验证。恢复见 docs recovery。
预演和正式发布都要比对当前存储签名。较高序号的候选仍须基于当前版本。SYNC_REQUIRED 或 REVISION_CONFLICT 时先运行 sync 核对团队版本，合入更新并重新打包。相同原始清单依然可以重试。
--proxy 同时用于 COS 连接和公开请求。公开复验支持与 verify --remote 相同的三个超时参数，上传超时仍使用 upload 表。公开复验失败时查看 data.publicError，示例见 docs commands/verify。
