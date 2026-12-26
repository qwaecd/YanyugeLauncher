# config validate / config show

config validate --config publisher.toml --json 校验配置。config show 展示合并默认值后的脱敏内容。
两个子命令后可加 --input、--output、--version、--changelog-file、--target 临时覆盖配置。
相对路径基于声明文件目录。共享文件仅允许 storage 表。--strict 将业务警告视为错误。
COS 凭据由 config show 统一显示为 ***。config validate 不读取环境变量值、不校验云端权限。配置示例见 docs storage/cos，字段说明见 docs config-schema --json。
