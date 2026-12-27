# 配置

init 生成 UTF-8 publisher.toml。--config 指定文件。相对路径以声明该路径的配置文件为基准。命令覆盖只对当次有效。
config_version = 1。同一订阅固定 pack.id、game.minecraft 和 game.loader。pack.version 是展示字符串，pack.revision 为 "auto" 或显式正整数。
neoforge、forge、fabric 可修改 game.loader_version 指定精确版本，升级和回退都须使用更高的发布序号。其他加载器仍固定版本。
publish.target 指向 targets 下的目标。publish.storage_config 可引用只含 storage 表的共享 TOML，同名连接冲突会失败。
COS 凭据可直接填写或引用环境变量，每个连接只能选一种方式。配置展示会遮盖两组字段的值，详见 docs storage/cos。
执行 docs config-schema --json 获取字段、默认值和类型，使用 config validate 检查实际文件。

可选的 [verify] 表控制 verify --remote、publish 公开复验和 status 公开查询。connect_timeout_seconds、request_timeout_seconds、read_timeout_seconds 默认分别为 8、30、60，取值为 1 到 2147483647 的整数秒。对应的 --connect-timeout-seconds、--request-timeout-seconds、--read-timeout-seconds 也可用于 config validate 和 config show。上传超时仍由 [upload] 控制。

--proxy http://主机:端口 可用于 scan、build、verify --remote、publish 和 status，作用于该命令的平台、COS 及公开 HTTP 请求。代理只从命令行传入，不写入配置。不支持代理凭据、路径、查询参数或片段。离线操作仍不联网。
