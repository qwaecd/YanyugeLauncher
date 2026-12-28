# diff

运行 diff --target staging --json，比对已完整复验的本地候选和同一公开目录的历史。不联网、不扫描输入、不写入工作目录。可用 --output 指定输出根。
刚同步的最新历史为 SYNCED 时，以该团队版本为基线。其他情况公开验证目标对比最后 PUBLISHED，存储验证目标对比最近 STORED 或 PUBLISHED。没有可信基线时 baseline 为 NONE，所有文件算新增。
added 和 removed 为相对路径列表。changed 按文件列出内容、类型、策略、Mod 权限和来源的变化字段及前后值。metadata 展示名称、版本及更新说明的变化字段。
加载器换版时 metadata 包含 game.loader.version。previousLoaderVersion 和 loaderVersion 分别给出基线和目标版本，无基线时没有旧版可比较。
newLocalBytes 按相对基线新增的自托管 SHA-256 去重估算，未检查实际远端存量。退出 6 先检查签名和对象，退出 7 检查订阅身份及序号。
