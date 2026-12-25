# 配置

init 生成 UTF-8 publisher.toml。--config 指定文件。相对路径以声明该路径的配置文件为基准。命令覆盖只对当次有效。
config_version = 1。pack.id 和 game 组件标识需稳定，pack.version 是展示字符串，pack.revision 为 "auto" 或显式正整数。
publish.target 指向 targets 下的目标。publish.storage_config 可引用只含 storage 表的共享 TOML，同名连接冲突会失败。
执行 docs config-schema --json 获取字段、默认值和类型，使用 config validate 检查实际文件。
