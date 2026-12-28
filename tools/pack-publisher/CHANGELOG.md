# pack-publisher 变更记录

## 0.2.0（未发布）

- 新增 `web` 本机界面。随 JAR 离线加载，支持项目交接、筛选文件、调整模组安装方式、打包签名、核对差异、预演、确认发布与恢复。执行前复查输入、原产物和发布计划，保留原 CLI 用法及 JSON 格式。源码构建新增 Node.js 与 npm，运行仍只需 Java 17，使用界面另需浏览器。

- 用 [`handoff export` 和 `handoff import`](README.md#交接发布项目) 取代 `key export` 和 `key import`，不再导入旧密钥包。新交接包附带可执行 JAR 和使用说明，加密保存单个目标的项目配置、扫描输入、签名密钥、实际存储凭据和订阅历史。保留 `keygen`。

- 同一订阅支持 NeoForge、Forge、Fabric 升降级。包 ID、Minecraft 版本和加载器类型保持固定，换版须使用更高发布序号。`diff` 显示新旧加载器版本及 `game.loader.version` 变更。

## 0.1.0（未发布）

- 修复 GBK 控制台中的中文乱码。帮助、`docs`、普通结果和诊断跟随 Java 检测到的控制台编码。无控制台或指定 `--json` 时继续使用 UTF-8。

- COS 连接可直接填写 `secret_id`、`secret_key` 和可选的 `session_token`，或继续使用原有环境变量。每个连接只能选择一种来源。配置展示遮盖两组字段的值，构建禁止将配置文件用作更新说明。

- 新增 `key export` 和 `key import`，支持 DER、PEM 密钥对的 AES-256 ZIP 交接、隐藏输入口令、导入前核对公钥指纹和扫描拦截。口令至少 4 个字符，不能全为空白。生成或导入私钥时设置文件访问权限。

- 公开校验支持在 `[verify]` 中配置连接、等待响应头和读取完整文件的超时，并提供命令级覆盖。失败时给出清单相对路径和原因。联网命令可用 `--proxy` 临时指定 HTTP 代理。

- P6–P8 新增 inspect、publish、status、本地与腾讯云 COS 存储、只读预演、增量上传、事务恢复、公开复验和离线中文文档。增加显式 COS 联调任务。

- P5 新增历史复验、自动序号、候选与内容对象复用、NO_CHANGES、--allow-unchanged、diff 和 verify（含显式 --remote）。

- P4 新增 Modrinth 和 CurseForge 精确匹配、离线来源缓存、快速构建和混合来源清单。
- P3 新增 keygen、build、Ed25519 签名、落盘复验与玩家端独立进程互操作检查。

- P2 新增离线 scan、路径保护、五种 Mod 元数据识别、文件策略、逐文件报告与工作目录锁。

- P1 新增 Java 17 可执行 JAR、中文帮助和离线文档、项目模板、严格配置校验、脱敏展示、JSON 结果及退出码。

- P0 建立 Java 17 独立 Gradle 工程、Wrapper 和四模块依赖关系。
