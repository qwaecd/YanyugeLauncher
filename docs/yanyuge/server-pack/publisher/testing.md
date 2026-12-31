# 测试与验收矩阵

## 命令、会话与文件边界

- `VersionTest.readOnlyModesNeverWrite` 用记录写入次数的本地后端核对验证、差异、状态、预演及拒绝确认，不产生上传、发布事务或历史。随后执行正式发布并断言确有写入。`VersionTest.transaction` 覆盖续传和元数据提交次序。
- `LocalPublicationTest.signatureEnvironmentIsScanOnly` 记录签名路径变量查询，核对未注册动作、只读命令及预演。`ScanCliTest` 覆盖工作锁与日志轮转。`ConfigurationCliTest`、`NetworkCliTest` 和 `CosConfigurationTest` 分别覆盖配置、网络参数及连接脱敏。
- `WebServerTest.confirmationAndRecovery` 检查只读操作、切换目标、锁冲突及远端变化后的确认失效。`ProjectSyncTest` 和 `PackScannerTest` 覆盖缺失目录、敏感路径、设置变更和冲突编号。
- `SyncPlanTest` 覆盖模组重复来源、拆分、路径复用与诊断脱敏。`WebServerTest.syncModConflict` 在生成计划后加入重复 JAR，检查独立 JAR 返回的路径、失效计划、无桌面定位和移走副本后的重新比较。`revealOnlyCurrentConflict` 验证拒绝网页路径、越界编号与项目变化。`sync.test.mjs` 验证各类处理建议。
- `WebServerTest.revealScanFile` 核对扫描列表定位使用当前扫描编号与原始索引，覆盖配置、模组、已排除文件、目录、受保护路径、文件移动和重扫失效。网页手测在第二页取消勾选、定位、按 ID 搜索再定位，检查文件目标和选择状态。
- `HandoffMaterialTest` 验证公钥不匹配时不交付私钥，正确交接后可在接收端签名。`HandoffCliTest` 检查交接包导入导出，`PublisherTest` 保留编码和独立 JAR 验收。`CosIntegrationTest` 保留 `cos` 标签，仅在单独启用时执行。

## 测试实例协作组包

- `AuthoringCliTest.authoring*` 覆盖测试签名和目录、目标切换、初次采用、继承新安装、游戏进程和文件锁、中断恢复，以及从实例直接构建。
- `WebServerTest.webAuthoringInstance` 用临时项目验证识别、拒绝页面传入路径、确认、同版采用、失效绑定和解绑。`PublisherInteropTest` 使用启动器写入的真实订阅和标记执行独立 JAR 的绑定、同步和打包。
- 本机无头浏览器用合成站点检查桌面和窄屏布局，覆盖实例选择、配置冲突、撤销、重新同步、签名、预演和发布。原生目录窗口、实际游戏启动与真实测试站点仍需人工验证。

[发布工具索引](../publisher-cli.md) · [实施阶段](implementation-plan.md) · [玩家端验收记录](../testing.md)

**P0–P8 已执行配置、扫描、签名、平台模拟、混合构建、版本历史、本地与回环远端复验和玩家端独立进程测试、存储适配器模拟及 COS 开发桶联调，详见[验收记录](implementation-plan.md)。以下其余条目为预定条件。** 默认 `test` 不访问外网，不依赖真实实例、生产凭据、真实 Mod 或云服务。JUnit 5 使用临时目录、合成文件、临时独立密钥和本地回环服务。以关键规则、异常及恢复路径为准，不设覆盖率百分比门槛。

## 模块测试（Q101–Q104）

| 模块 | 必测内容 |
|---|---|
| [团队版本同步](sync.md) | 两个独立项目轮流签名、跳号旧包拦截、空目录接手、配置与模组改名冲突、模组识别不一致、保留安装方式与未勾选文件、预览过期、受保护路径、损坏签名与对象、中断和离线撤销。回环模拟来源不可用、禁止重定向和等长损坏后的备用来源。真实 JAR 的回环 API 覆盖 CLI 与 WebUI 互操作，[前端测试](../../../../tools/pack-publisher/webui/test/sync.test.mjs)核对分组、选择和变动统计 |
| 本机 WebUI | [独立 JAR 测试](../../../../tools/pack-publisher/publisher-cli/src/test/java/cn/qwaecd/publisher/cli/WebServerTest.java)覆盖回环请求、配对、连续拒绝与重连、交接、选取、并发构建、产物变化、预演、显式确认、只写入签名后的恢复与公开复验。`:publisher-cli:testWeb` 运行[文件选择、差异与分页测试](../../../../tools/pack-publisher/webui/test/files.test.mjs)和[恢复判断测试](../../../../tools/pack-publisher/webui/test/outcome.test.mjs)。手工检查见[WebUI](webui.md#验证与维护) |
| core | 包含排除、链接、路径冲突、受保护数据和工作目录。动态生成五种格式的 JAR，覆盖多 ID、冲突、重复、嵌套、禁用、损坏 ZIP、缺元数据与读失败。断言降级、策略、摘要、缓存失效及构建失败保留旧产物 |
| source | 本地模拟 Modrinth SHA-1、同版多文件、CurseForge 指纹、无直链、错误摘要或长度、404/429/500、超时及无效 JSON。验证单平台、双命中、缺 Key、强制本地、过期、刷新、离线和逐文件回退 |
| storage | 共用存储契约、实际临时目录、模拟 COS SDK 请求参数、对象元数据、流式及分块上传、条件能力、错误重试和权限失败。使用等长错误内容验证完整校验 |
| COS 凭据 | 主配置和共享文件中的直接值与环境变量、临时令牌同源校验、长期及临时 SDK 凭据类型、拒绝混用和空值。检查普通输出、JSON、调试诊断、预演失败、日志、报告和签名产物的脱敏 |
| cli | 参数、严格 TOML、模板和字段模式一致性、默认非交互、脱敏、中文帮助、结构化输出、stdout/stderr 分离、退出码、只读无副作用、严格模式 |
| [项目交接](manifest-signing.md#交接发布项目) | 用隔离项目和临时密钥导出单目标，检查外层 JAR 和指南、项目加密、选定 COS 凭据与历史隔离、路径改写及空目录。覆盖错误口令和指纹、篡改、拒绝覆盖、权限、内外层改名拦截和未完成事务。用导入项目修改输入、签名构建、预演、在本地发布并核对序号 |

COS 联调通过 `:publisher-cli:cosIntegration` 显式启动，变量和写入范围见[工程说明](../../../../tools/pack-publisher/README.md)。目前平台测试使用模拟服务。COS 使用授权测试凭据和隔离测试前缀，核对上传、读取、元数据和完整性。真实整合包单独人工联调，不提交样本、账号、密钥或带令牌日志。未执行的联调如实标注，不以生产密钥为验收前提。

### COS 匿名公开验证

先在明确授权的开发环境启用 `PUBLISHER_TEST_PUBLIC=true` 并执行上述联调任务。若没有公开读取权限，默认任务仍可验证存储，不能据此宣称匿名验证成功。任务不会更改权限。

在没有 COS 凭据的独立终端，将成功输出的 Public fixture 后两项（完整目录、一个空格、公钥 Base64）设为 `YANYUGE_TEST_PUBLIC_PACK`，在仓库根运行以下命令。仅使用开发信任工厂及空缓存，测试不向发行版添加公钥。

~~~powershell
.\gradlew.bat :HMCL:test --rerun --tests xin.yanyuge.launcher.modpack.subscription.PublisherPublicTest
~~~

## 黑盒互操作（Q105）

1. 先核对[公开向量](../security.md)的域分隔、LF、URL 和原始清单字节。覆盖错误公钥、跨目录、尾斜杠或换行变化、篡改、超限、缺文件、等长损坏、降级、包身份和组件冲突。
2. 独立 JAR 从合成输入及临时密钥生成完整目录。允许在 `HMCL/src/test/java/xin/yanyuge/launcher/modpack/` 下增加少量自有测试，按文件接收产物，用开发测试工厂和回环服务验证 [PackManifestParser](../../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/manifest/PackManifestParser.java)、[PackTrust](../../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackTrust.java)、[PackClient](../../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackClient.java)、下载和更新。
3. 不建立工程依赖，不修改玩家端生产信任范围、发行限制或上游业务代码。测试钥不得成为正式信任源。

## 多版本验收（Q106）

| 版本 | 输入与断言 |
|---|---|
| 1 | 两个外部 Mod、一个自托管 Mod、两个配置、一个资源包。玩家端接受签名，原始内容一致，外部来源无备用副本 |
| 2 | 新增和移除 Mod、修改配置及可选属性。完整本地快照，只补传缺失对象，旧对象保留，玩家端正确更新 |
| 3 | 模拟内容中断、双文件切换中断、外部冲突、公开延迟。只恢复匹配事务，重复发布幂等，区分 STORED 与 PUBLISHED |
| 4 | 拒绝低序号和同序号不同字节。以更高序号发布旧内容并由客户端接受 |

另验多目标签名隔离、无变化复用、候选重建、同 URL 跨存储中转、工作锁与 dry-run 零写入。

## 最终发行物（Q107）

在源码外的干净临时目录，仅用 Java 17 和最终 JAR 启动独立进程。检查 `--version`、`--help`、`docs agent-guide`、`docs --all`、`init`、`config validate --json`、`scan --offline --json`。准备模板所需合成输入。验证中文路径、UTF-8、JSON、退出码、离线文档、依赖及 COS SDK 资源、许可证保留。运行不依赖 Gradle、HMCL 或源码目录。
