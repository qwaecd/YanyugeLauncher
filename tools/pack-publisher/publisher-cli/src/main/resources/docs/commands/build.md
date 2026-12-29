# build

先检查 config validate 和 scan 报告，确认分发权限、目标公开目录、私钥路径及可信公钥。示例：

    build --no-external --target staging --version 1.0.1 --json
    build --offline --changelog-file changes.md --details

--input、--output、--version、--changelog-file 和 --target 只影响本次调用。
来源开关见 docs commands/scan。--fast 根据路径、大小和修改时间复用摘要，同大小同时间的外部文件变化可能漏检。
自托管对象在复制时重新核对。signature、manifest 和本地对象均在候选替换前复验。verified 仅表示本地验证通过，未验证外部下载内容。

目标目录默认 dist/<目标>。请让输出和 .publisher 位于同一文件系统并与输入分离。未知目录不会覆盖。
auto 从 1 开始，按完整订阅地址的已用序号递增。未发布候选可同序号重建。无变化时返回 NO_CHANGES，保留原始签名。
已有团队版本请先运行 sync。新候选会签入本机实际采用的清单摘要 baseManifestSha256。已采用的有效设置来自受保护的工作记录和可信历史，原始 TOML 不变。手动改动相关配置、显式传参或刷新来源时以本次选择为准。
同一订阅固定包 ID、Minecraft 版本及加载器类型。NeoForge、Forge、Fabric 可将 game.loader_version 改为经测试的精确版本，回退也要提高序号。
先分发支持换版的启动器，再发布换版清单。旧启动器会拒绝对已有实例执行这次更新。
--allow-unchanged 强制生成新候选。缺失历史不能证明线上为空。构建完成后可单独运行 publish --dry-run，不能仅凭本地结果推断可发布性。
退出 7 检查包身份、游戏组件和序号；退出 11 保留未完成事务及原有候选，等待恢复。
退出 5 检查说明文件、输入、目录归属和权限，退出 6 检查密钥、订阅地址及完整性。不得跳过签名。
