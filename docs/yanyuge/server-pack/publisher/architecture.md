# 工程与依赖方向

[发布工具索引](../publisher-cli.md) · [实施计划](implementation-plan.md) · [仓库架构](../../architecture.md)

## 定位与工程边界（Q1–Q2、Q6–Q10、Q17）

`tools/pack-publisher/` 是同仓库的通用 Minecraft 整合包发布工具，首期只写 Yanyuge Server Pack v1。工程名 `pack-publisher`，Gradle group 为 `cn.qwaecd`，根包 `cn.qwaecd.publisher`，逻辑命令名 `publisher`。服务器名称、包 ID、域名和凭据由项目提供。

支持从扫描到版本历史、来源缓存、完整构建、签名、校验、增量上传和恢复。Q69–Q71 最终将 HTTP 上传移出范围。仅项目交接支持终端隐藏输入口令。后续增加了按需启动的[本机 WebUI](webui.md)，原有[命令](commands.md)仍可单独运行。构建与发布保持分离。暂不实现远端历史管理、一键回退、自动清理旧对象或动态插件。

独立 Gradle Kotlin DSL 工程自带 Wrapper、settings 和版本管理，不注册到 HMCL 根工程。Java 17 编译及运行基线，遵守 [AGENTS.md](../../../../AGENTS.md)。正式代码和工具自身测试均不依赖 HMCL、HMCLCore、JavaFX 或启动器实例。玩家端通过文件协议消费产物。构建仅发行包含运行依赖和中文文档的单个可执行 Fat JAR。运维人员可使用该 JAR 在本地导出私有项目交接包，构建和发行流程不生成交接包。

| 模块 | 依赖方向与职责 |
|---|---|
| `publisher-core` | 无其他工程模块依赖。定义业务模型、接口、扫描与策略、构建、签名、校验、版本及发布编排 |
| `publisher-source` | 依赖 core。Modrinth、CurseForge 查询和响应适配 |
| `publisher-storage` | 依赖 core。本地目录、COS SDK 适配和存储工厂 |
| `publisher-cli` | 依赖以上三个模块。Picocli 入口、项目配置解析、依赖组装、输出、退出码、内置文档及 JDK HttpServer 本机会话 |
| `webui/` | React、TypeScript、Vite、CSS Modules。独立工具构建时由 `publisher-cli` 打包到 JAR。运行时从同源加载，前端不直接读磁盘或连接存储 |

使用 Tomlj 解析 TOML，Gson 处理 JSON，JDK HttpClient 访问 HTTP 服务，NIO 与 ZipFile 读取文件，MessageDigest 计算摘要，JDK Ed25519 签名。COS 使用腾讯云官方 Java SDK。测试用 JUnit 5，注解用 JetBrains Annotations。由独立构建管理兼容版本。

`publisher-core` 使用 Zip4j 处理[项目交接包](manifest-signing.md#交接发布项目)中的加密数据。CLI 负责口令输入、项目配置和命令输出。交接包不参与玩家端清单协议。

## Java 包与调用边界

- `cli.Publisher` 保留命令行入口。项目命令在注册时绑定动作，未绑定的动作返回参数错误。交接口令由 `HandoffCli` 管理，输出、脱敏与退出码沿用同一入口。
- 命令处理器与 `cli.web` 调用 `cli.project` 的共享操作。`ProjectInputs` 只读取输入根、公钥位置和规则。恢复回执、验证、比较、查看状态和发布已有候选都不需要查询签名私钥变量。扫描、同步、交接和构建通过 `ScanInputs` 组装完整排除集。`ScanProgress` 传递进度，`ScanReport` 负责报告与轮转。
- `core.scan` 识别输入、受保护路径和交接包标记。`core.snapshot` 封装有界读取、签名清单、候选目录复验和差异计算。`core.history` 读取签名历史、工作副本回执和事务位置。三者都不调用构建器或同步执行器。
- `core.SnapshotBuilder` 协调版本选择、对象复制和原子替换。`core.sync`、`core.publish` 和 `core.handoff` 分别处理同步、发布和项目交接。发布区分状态查询、预演和正式写入。只有正式发布持工作锁复验、重算计划并在确认通过后上传，先提交签名，最后提交清单。

这些包是工具内部实现。CLI 命令、机器输出字段、项目文件以及玩家端签名协议保持兼容。两套工程继续用独立 JAR 做跨进程验证。

## 核心服务（Q11–Q12）

扫描、构建、验证、发布各自接受请求对象并返回结果对象，通过监听器传递进度。核心不读取 `publisher.toml`、解析命令行、打印控制台、依赖中文提示文本或调用 `System.exit`。CLI 和 WebUI 通过共享项目操作将输入转换为业务请求。

核心声明 Mod 元数据读取、来源解析、文件策略、清单写入与签名、存储及发布编排接口。构造器注入实现，由工厂显式注册，配置选择。新增实现需重新编译，不扫描外部插件 JAR。存储与平台之间无直接依赖。核心不引用 Picocli、平台响应模型或 COS SDK。

## 来源与发行许可（Q123）

参考 HMCL 的公开协议、识别和查询行为，优先独立实现。确需复用源码时保留版权、许可与来源，遵守仓库适用条款，不另行声明独立许可证。合并发行 JAR 时保留所需第三方许可及声明。CLI 的软件许可与[输入文件的分发责任](sources.md)分别处理。
