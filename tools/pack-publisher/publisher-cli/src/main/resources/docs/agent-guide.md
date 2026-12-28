# Agent 操作指南

web 是供成员使用的本机交互命令。自动化请沿用下列可独立检查退出码的命令，不采集本机配对码或浏览器会话。

已有项目先核对目标。在获准读取存储后，用 sync --json 只读比较。UPDATE 或 UNTRACKED 时先汇报团队版本、将移除的文件和冲突。应用会写入本地工作文件，须根据成员的选择使用本次 plan 和明确的编号。不要擅自统一选 local 或 remote。SYNCED 后重新构建，RECOVERY 时先恢复本地备份。详见 docs commands/sync。

在项目目录内用 Java 17 运行发行 JAR，以下省略 java -jar pack-publisher-0.3.0.jar。每步检查退出码、success、warnings 和 errors，失败时停止依赖该结果的后续操作。文档不授予联网、签名、部署或生产操作权限。

交接项目会复制签名私钥和所选 COS 连接的实际凭据。仅在获准交接这些权限时查阅 docs commands/handoff 并执行。使用独立可信渠道核对完整 ZIP 的 SHA-256 后才能运行随包 JAR。用密钥管理器注入口令，不要求用户在聊天中提供。导入后进入新项目目录，将以下 staging 换成实际目标名。

1. 先执行 --version、config validate --json，按需用 config show --json 核对目标。配置缺失时仅在获准创建项目后运行 init。不要在命令行、聊天、报告中传递密钥。
2. scan --offline --json 写入工作报告。联网匹配须已有授权。查看 data.report、阻塞项、可选 ID、未知 JAR、回退及分发许可。修复后重扫，必要时用 --strict。
3. 确认输入、序号、订阅目录和签名授权。build --target staging --no-external --json 创建候选并复验，全部自托管须有分发权。需平台匹配时去掉 --no-external。NO_CHANGES 复用原件。检查 verified、revision 和报告。
4. verify --target staging --json 和 diff --target staging --json 只读检查落盘文件和历史。baseline 为 NONE 不能证明远端为空。
5. 确认允许访问指定后端后运行 publish --target staging --dry-run --json。核对对象数、上传体积和目标。确认单发布者及该目标明确写入授权，再单独执行 publish --target staging --json。不要自动从预演推进正式发布。
6. storage 目标要求 STORED，public 目标要求 PUBLISHED。status --target staging --json 只读查询存储和公开元数据。获准访问外部平台后可用 verify --remote --json 完整下载复验。
7. 退出 6 或 7 停止并核对签名及序号。8 或 9 检查连接或权限。10 保留原候选重试公开复验。11 依照 docs recovery 核对现场。12 等待工作锁释放。不要擅自删锁、清历史、重签、改桶权限或切换生产目标。
