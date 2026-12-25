# build

先检查 config validate 和 scan 报告，确认分发权限、目标公开目录、私钥路径及可信公钥。示例：

    build --no-external --target staging --version 1.0.1 --json
    build --offline --changelog-file changes.md --details

--input、--output、--version、--changelog-file 和 --target 只影响本次调用。
来源开关见 docs commands/scan。--fast 根据路径、大小和修改时间复用摘要，同大小同时间的外部文件变化可能漏检。
自托管对象在复制时重新核对。signature、manifest 和本地对象均在候选替换前复验。verified 仅表示本地验证通过，未验证外部下载内容。

目标目录默认 dist/<目标>。请让输出和 .publisher 位于同一文件系统并与输入分离。未知目录不会覆盖。
当前 auto 固定从 1 创建未发布候选，已有订阅不得依赖该值推断线上序号。未接入发布、历史和无变化复用。
退出 5 检查说明文件、输入、目录归属和权限，退出 6 检查密钥、订阅地址及完整性。不得跳过签名。
