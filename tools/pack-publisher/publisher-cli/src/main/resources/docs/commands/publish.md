# publish

    publish --target staging --dry-run --json
    publish --target staging --json

可用 --output 覆盖产物根目录。必须已有可信完整候选。预演读取真实存储，返回 uploadObjects、uploadBytes、skipObjects、skipBytes，不创建事务或历史。
正式命令会写入对象、元数据、历史和报告。退出 10 表示已存储但尚未公开验证。恢复见 docs recovery。
