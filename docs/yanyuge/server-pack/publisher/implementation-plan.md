# CLI 实施计划与交付

[发布工具索引](../publisher-cli.md) · [验收矩阵](testing.md) · [仓库开发验证](../../development.md)

## 启动检查与发布职责拆分

保留四个 Gradle 模块，具体依赖方向见[工程边界](architecture.md#java-包与调用边界)。历史验收记录中的综合测试已按[发布工具测试矩阵](testing.md#命令会话与文件边界)和[启动器复测入口](../testing.md#当前验收范围与复测入口)拆分。

在独立工程执行 `.\gradlew.bat build --continue --offline`，173 项 Java 测试及 11 项前端测试通过。将构建产物传给根工程的 `YANYUGE_TEST_PUBLISHER_JAR` 后，启动器自有包通过 252 项，含回环互操作。另有 1 项真实公开站点检查按条件跳过。`checkstyle` 和 `checkTranslations` 通过。用 `jdeps` 核对编译后的 12 个工具包，内部包之间没有循环依赖。未连接真实 COS 或启动游戏。

## 测试实例协作组包

第一期三个入口已实现。开发版启动器提供独立测试安装和按实例开启的组包模式。发布工具的 `instance` 和网页共用本机绑定，复用 [sync](sync.md#测试组包实例) 的三方比较、备份、恢复和发布校验。使用独立测试订阅和现有存储，不改变生产清单或迁移玩家文件。测试资格管理、访问控制和并发发布不在本期范围。

## 团队轮流发布

[前两个阶段](sync.md)已实现。第一阶段让签名清单记录所基于的版本，阻止旧候选覆盖新版。第二阶段提供 CLI 与网页的三方比较、冲突选择、下载复核、备份与离线恢复。沿用存储后端和玩家端 v1，不增加协作服务。不支持多人同时提交同一个目标。

## 本机 WebUI

已增加 [`web` 命令](webui.md)，支持项目交接、文件选择、模组安装方式、更新说明、来源、签名构建、差异、预演、单独确认发布、状态与失败恢复。复用已验收的 CLI P0–P8 业务服务。独立工程构建时打包 React 静态资源，不改变 HMCL 根工程或玩家端协议。[早期原型](webui/PRODUCT.md)仅演示内存样例。

[独立 JAR 回环测试](testing.md)覆盖启动参数、临时密钥交接、错误口令与指纹、禁止覆盖、只读预演、旧确认与配置变化、并发构建、工作锁、同序号恢复和签名与清单只写入一项时的恢复。公开端先返回 503，再恢复提供文件。重启并移走输入和私钥后，原包经预演和确认从 `STORED` 进入 `PUBLISHED`。

浏览器验收使用合成数据和临时密钥，所有目标与公开下载服务都在本机。

- 从实际导出的交接 ZIP 解压并启动随包工具。核对指纹后导入，选择文件、来源和版本，打包、验签、预演、确认发布。公开端连续返回 503 后刷新页面，查询两端清单并重新预演。恢复沿用序号 1，复用全部 6 个对象、上传 0 个。网页完整复验与原 CLI 的 `verify --remote --json`、`status --json` 结果一致。
- 已有项目验证模组安装方式、存储验证、跨页选择与差异。121 个文件分为 11 页，批量取消 115 个搜索匹配项后保留 6 个。重新全选打包，预演需上传 116 个、复用 5 个。再次预演清除旧确认，退出后目标仍保留上一个版本。检查键盘焦点、错误定位与 360、375、950、1280 像素窗口。
- 以上流程使用 `--no-open`。Windows 的 TOML 选择窗口可以独立打开，已验证从网页和文件窗口分别取消后保留原配置。未验证从系统窗口确认新文件、自动唤起默认浏览器和打开目录。未连接真实 COS、第三方模组平台或生产下载地址。

本轮离线验证通过。独立工程运行 `build check shadowJar --rerun-tasks`，143 项 Java 测试与 6 项前端测试通过。根工程 `build checkstyle checkTranslations` 通过，HMCL 主模块 619 项中通过 608 项、跳过 11 项，无失败。最后对包含文件窗口取消功能的 JAR 单独重跑 `PublisherInteropTest`，已通过，未跳过。

## 项目交接

[`handoff export` 和 `handoff import`](manifest-signing.md#交接发布项目) 取代原有的密钥交接命令。一个 ZIP 提供可执行 JAR、[随包使用说明](../../../../tools/pack-publisher/publisher-cli/src/main/resources/docs/commands/handoff.md)和加密的单目标项目。交接不改变玩家端协议、生产信任或 HMCL 接入点。验证范围见[验收矩阵](testing.md)。

### 项目交接验收记录

Windows 下在独立工程执行 `.\gradlew.bat --offline build check shadowJar --rerun-tasks`，136 项测试全部通过，无跳过。用本次 JAR 运行根工程的 PublisherInteropTest、PackSubscriptionTest、PackManifestParserTest 和 PackDownloadsTest，119 项全部通过，无跳过。`checkstyle` 和 `checkTranslations` 通过，仍有既有 JavaFX 模块警告。

- [发行 JAR 测试](../../../../tools/pack-publisher/publisher-cli/src/test/java/cn/qwaecd/publisher/cli/HandoffCliTest.java)模拟从本地已发布的序号 1 接手，在新项目修改输入、生成序号 2、用原公钥验签、预演并写入独立本地站点。另用合成 COS 环境变量和临时令牌验证选中连接的导入及凭据脱敏。覆盖工作锁、未完成事务、扫描阻塞、错误指纹、口令和拒绝覆盖。
- [归档测试](../../../../tools/pack-publisher/publisher-core/src/test/java/cn/qwaecd/publisher/core/handoff/HandoffArchiveTest.java)覆盖认证失败、截断、越界、重名、非加密条目与 Windows 文件权限。交互验证使用 JDK 17、PowerShell 和临时密钥，实际完成隐藏输入、导出、`Expand-Archive` 解压外层、随包 JAR 导入、离线构建和本地预演。限制导出和导入进程各使用 64 MiB Java 堆时，16 MiB 合成文件的 SHA-256 在交接前后一致。
- 未使用生产密钥、真实 COS 或玩家文件，未验证跨操作系统交接及超大 ZIP64 归档。

## 同订阅加载器换版验收记录

在 Windows 的 `tools/pack-publisher/` 运行 `.\gradlew.bat --offline build check shadowJar --rerun-tasks`，110 项测试全部通过。另用 JDK 17 运行独立 JAR 的 `docs commands/diff --json`，确认加载器差异字段已写入离线文档。

[VersionTest](../../../../tools/pack-publisher/publisher-core/src/test/java/cn/qwaecd/publisher/core/VersionTest.java) 用合成输入和临时密钥验证 NeoForge、Forge、Fabric 的升级、跳号、回退、历史复验和复用，以及低序号、同序号改版、跨游戏版本、跨加载器、其他固定加载器换版的拒绝路径。[LocalPublicationTest](../../../../tools/pack-publisher/publisher-cli/src/test/java/cn/qwaecd/publisher/cli/LocalPublicationTest.java) 在临时本地存储验证配置与候选版本不一致时阻止预演，重新构建后仅改变加载器即可生成更高序号，差异列出新旧版本，发布无需重传文件对象。这组测试未下载或启动游戏，也未访问真实 COS。

## PowerShell 中文输出验收记录

在代码页 936 的 PowerShell 中用旧 JAR 复现无参数帮助、`docs index` 和参数错误乱码。修复后，Windows PowerShell 5.1（JDK 17）和 PowerShell 7（JDK 17、21、25）在代码页 936、65001 下直接显示文档和诊断均正常。PowerShell 7 重定向的文档和 JSON 按 UTF-8 回读通过。JDK 17、21 在输入和输出代码页不同时可能采用输入编码，已验证[对齐两者](../../../../tools/pack-publisher/QUICKSTART.md#首次准备)后显示正常。

独立 CLI 离线构建通过 102 项测试，含 GBK、UTF-8 字节回读及参数错误时的 JSON 编码。使用本次 JAR 的启动器互操作、订阅、清单和下载测试共 106 项通过，无跳过。根工程 checkstyle、checkTranslations 通过。未实测其他操作系统。

## COS 凭据来源验收记录

Windows 下独立 CLI 离线构建通过 99 项测试。使用合成值检查主配置和共享配置、两种凭据来源互斥、SDK 长期和临时凭据类型、配置展示及错误脱敏。两个发行 JAR 预演用例分别采用直接填写和环境变量，限制子进程域名解析并由本机代理拒绝连接，检查错误输出。另验证扫描和构建不把凭据写入日志、报告或签名清单，拒绝将配置文件用作更新说明。

使用本次 JAR 的启动器互操作、订阅、清单及下载测试共 106 项通过，无跳过。根工程 checkstyle、checkTranslations 通过。本次未使用真实 COS 凭据或访问远端桶，未验证云端授权和实际上传。

## 旧版签名密钥交接验收记录（命令已移除）

Windows 下使用隔离临时目录和动态生成的测试密钥验证 `key export`、`key import`。覆盖 DER 与 PEM 文件内容保留、错误口令及指纹、拒绝覆盖和异常归档、改名后的扫描阻塞、Windows 私钥 ACL。独立 JAR 从环境变量读取口令，3 个字符时导入和导出均退出 2，4 个字符时可完成交接。随后使用恢复的私钥构建，并以原公钥验签。未使用现网私钥，未向外分发密钥包。

独立 CLI 离线构建通过 81 项测试。指定本次发行 JAR 后，启动器的 PublisherInteropTest、PackSubscriptionTest、PackManifestParserTest 和 PackDownloadsTest 合计 106 项通过，无跳过。根工程 checkstyle、checkTranslations 通过。另在 Windows 终端验证 `--prompt` 中文提示、隐藏输入及两次口令不一致时退出 2。未实测其他系统的文件权限。

## CLI P0 验收记录

基线为 `feature/cli` 的 `d9d7c0536` 加工作区设计文档。Q1–Q123 已确认。[独立工程](../../../../tools/pack-publisher/README.md)使用标准 Gradle Wrapper，发行包版本和 SHA-256 与仓库根 Wrapper 一致，独立维护。未改动 HMCL 构建、玩家端或上游文件，无新增上游同步接入点。

在 Windows 的 `tools/pack-publisher/` 下将当前进程的 `JAVA_HOME` 从 JDK 21 切换到 JDK 17 后验证：

- `java -version` 和 `.\gradlew.bat --version` 确认 Java 17.0.11、Gradle 9.9.3。
- `.\gradlew.bat projects` 仅列出四个子项目。逐模块运行 `.\gradlew.bat :<模块名>:dependencies --configuration runtimeClasspath`，确认 core 无依赖，source、storage 分别依赖 core，cli 直接依赖其余三个模块。
- `.\gradlew.bat clean build` 成功。仅将 `git ls-files --others --exclude-standard .` 列出的工程文件复制到仓库外空目录，使用已有 Gradle 缓存执行 `.\gradlew.bat --offline clean build` 也成功。无需启动器工程或游戏实例。
- `git check-ignore -v --no-index` 和 `git status --short -uall` 确认版本文件及 Wrapper 可纳入 Git，各级构建输出与 Gradle 缓存均被忽略。

编译和测试均为 `NO-SOURCE`，仅验证构建骨架。未验证无缓存下载、其他操作系统、业务逻辑、可执行 JAR 或玩家端互操作。P0 已提交为 `d51b8bc13`。

## CLI P1 验收记录

[可执行 JAR](../../../../tools/pack-publisher/README.md)已实现根帮助、版本、模板、只读配置校验与脱敏展示、离线文档和字段规范。Picocli、Tomlj、Gson、Shadow 及 JUnit 仅在独立工程内使用。未修改启动器、玩家端协议、HMCL 构建或上游文件，无新增上游同步接入点。

- 在 Windows、JDK 17.0.11、Gradle 9.9.3 下运行 `.\gradlew.bat test` 和 `.\gradlew.bat --offline clean build` 成功。首次离线解析缺少 JUnit 缓存，正常构建补齐依赖后离线复验通过。测试不访问外网。
- [PublisherTest](../../../../tools/pack-publisher/publisher-cli/src/test/java/cn/qwaecd/publisher/cli/PublisherTest.java) 共 26 例通过，覆盖模板、结构化结果、参数与语法错误、规则和目标冲突、共享存储、COS 字段、严格模式、脱敏和只读行为。独立进程仅复制 JAR 至中文临时目录，检查无参数帮助、版本、Agent 指南、init 及 config validate --json。
- 核对 `build/libs/` 仅有 `pack-publisher-0.1.0.jar`，内含中文文档、模板及许可声明。仓库根 `.\gradlew.bat checkstyle checkTranslations` 通过，该检查不包含独立 CLI。
- 尚未验证其他操作系统、真实服务与凭据、玩家端互操作或最终 MVP 全流程。P1 已提交为 `dff77dad8`。

## CLI P2 验收记录

已实现[离线扫描与策略](scanning.md)。核心模块处理输入、摘要、Mod 元数据及策略，CLI 组装请求、展示诊断、加锁并保存报告。无启动器工程依赖，未修改上游文件或玩家协议，无新增上游同步接入点。

- Windows、JDK 17.0.11、Gradle 9.9.3 下 `.\gradlew.bat --offline clean build check shadowJar` 通过。[核心测试](../../../../tools/pack-publisher/publisher-core/src/test/java/cn/qwaecd/publisher/core/scan/PackScannerTest.java) 19 例、[CLI 扫描测试](../../../../tools/pack-publisher/publisher-cli/src/test/java/cn/qwaecd/publisher/cli/ScanCliTest.java) 29 例全部通过。覆盖五种描述格式、多 ID、别名和大小写冲突、过滤、链接、私有数据、输入消失、降级、严格模式、锁、报告轮转与独立进程。根工程 `.\gradlew.bat checkstyle checkTranslations` 通过。
- 使用单 JAR 在仓库外中文临时目录执行 `init` 和 `scan --offline --json`。合成输入得到 8 个候选、5 个已识别 Mod、2 个排除项、0 个阻塞项，损坏 JAR 产生 1 条降级警告。报告含相对路径、SHA-256、类别、策略、顶层 ID、权限及原因。
- 未验证其他操作系统、真实整合包、平台服务及玩家端互操作。未实现平台查询和缓存，未生成签名产物。后续阶段记录如下。

## CLI P3、P4 验收记录

P3 完成[签名快照](manifest-signing.md)、自托管去重、外部公钥复验、目录归属检查和候选替换。P4 完成[两平台查询](sources.md)、属性和内容缓存、平台失败回退、快速模式及混合来源构建。默认 scan 和 build 可联网，纯离线请显式使用 `--offline` 或 `--no-external`。

- Windows、JDK 17.0.11、Gradle 9.9.3 在独立工程执行 `.\gradlew.bat --offline clean build check shadowJar`，58 例通过（CLI 30、core 22、source 6）。[签名及落盘测试](../../../../tools/pack-publisher/publisher-core/src/test/java/cn/qwaecd/publisher/core/SnapshotBuilderTest.java) 覆盖公开向量、跨目录、字节变化、错误公钥、等长损坏、缺文件、超限、复制失败及保护旧产物。[平台模拟测试](../../../../tools/pack-publisher/publisher-source/src/test/java/cn/qwaecd/publisher/source/PlatformResolverTest.java) 覆盖同版多文件、指纹、双命中、空直链、错误摘要或大小、缺 Key、404/429/500、超时、无效响应、缓存损坏、过期、刷新及离线复用。
- 仓库根以如下命令启用 [PublisherInteropTest](../../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PublisherInteropTest.java)。仅指定已审查的本地 JAR。未设置变量时跳过该跨工程测试。连同 PackSubscriptionTest、PackManifestParserTest、PackDownloadsTest 共 101 例通过，无跳过。根工程 checkstyle 和 checkTranslations 通过。构建有 JavaFX 模块和弃用选项警告。

```powershell
$env:YANYUGE_TEST_PUBLISHER_JAR = (Resolve-Path tools/pack-publisher/build/libs/pack-publisher-0.3.0.jar).Path
.\gradlew.bat :HMCL:test --rerun --tests "xin.yanyuge.launcher.*" checkstyle checkTranslations
```

- 黑盒测试从独立进程生成临时密钥对和首版产物。玩家端开发工厂通过本机回环服务验签、下载并核对原始内容。第二版显式指定 revision 2，使用合成缓存提供两个平台来源，玩家端接受更新，外部 Mod 不生成备用对象。只新增下游测试，无生产信任、玩家端业务、根工程依赖或上游同步接入点变化。
- 未使用生产密钥、外部平台、真实整合包、COS 或生产服务，未验证其他系统、真实直链和 CDN。P2–P4 已提交为 `1c43a02d6`。

## CLI P5 验收记录

已完成[版本决策和候选复用](manifest-signing.md)、[历史与差异](publishing.md)、`verify` 和 `verify --remote`。同一 URL 的 STORED、PUBLISHED 占用序号，本地 BUILT 不占号。历史读写由核心提供，实际发布成功登记留给后续发布服务。未修改 HMCL 生产代码、根构建或上游文件，无新增同步接入点。

- Windows、JDK 17.0.11、Gradle 9.9.3 在独立工程运行 `.\gradlew.bat --offline clean build check shadowJar` 成功，CLI 31、core 30、source 6，共 67 例通过。新增[版本测试](../../../../tools/pack-publisher/publisher-core/src/test/java/cn/qwaecd/publisher/core/VersionTest.java)覆盖未发布重建、手动跳号、同址跨目标、同序号字节冲突、URL 隔离、无变化复用、缺失对象恢复、历史篡改、事务保护、策略和来源差异、重复对象去重及回环远端等长损坏。
- 仅复制独立 JAR 到中文临时目录，使用临时密钥和合成输入执行 init、keygen、两次 build --no-external、verify、diff 及 docs --all。第二次构建保留序号 1 并返回 NO_CHANGES，复验成功，无发布历史时 baseline 为 NONE。
- 使用上节根工程命令重跑玩家端测试，101 例通过，无跳过。checkstyle、checkTranslations、Git 差异和新增文件检查通过。构建仍有 JavaFX 模块及旧选项警告。
- 只验证合成历史及回环服务，未使用真实整合包、平台、生产凭据或线上存储，未验证跨操作系统表现。P5 已提交为 `5111c5611`。

## CLI P6–P8 验收记录

- P6 接入 StorageBackend、本地单文件原子替换、工作锁、历史登记、只读预演与 status。发布前后复查元数据，按同一目的地和原始字节判断事务。合成故障覆盖内容中断、首次和更新时签名先行中断、恢复、等长错误内容、外部改动及更换目的地拒绝。两个后端均须协调为单发布者，不能保证双文件同时切换。
- P7 接入官方 COS SDK 5.6.283、并发上传、分块、受限重试、auto/full 核验与匿名公开复验。模拟 SDK 测试验证请求、元数据、限流重试和权限拒绝。回环服务验证公开失败保留 STORED，恢复后使用原序号完成 PUBLISHED。
- 真实 COS 仅在获准的上海开发桶 publisher-integration/ 随机子目录操作，使用合成文件、临时签名密钥和环境变量中的长期存储凭据。首次联调时匿名 GET 为 403，CLI 保留 STORED。独立认证回读第二版清单、签名和三个对象，长度、SHA-256、类型及缓存均匹配。运维开放前缀匿名读后原五个对象直接 GET 均为 200，摘要一致。
- 新前缀启用 PUBLISHER_TEST_PUBLIC 严格联调。首次预演及写入均为 3 个对象、6,291,638 字节，包含 6 MiB 分块文件。首次 PUBLISHED，重复发布零上传。第二版仅上传 11 字节，先做存储复验，再以 full 模式原序号升级为 PUBLISHED，零重复上传。status 两端 SYNCED，verify --remote 两版均通过。发布第二版后，第一版旧配置仍可匿名下载且原始字节一致。CLI 未修改桶权限或删除远端对象。复现方法见[验收矩阵](testing.md)。
- P8 补齐 inspect、中文命令及主题、Agent 指南和发行资源检查。Windows、Java 17、Gradle 9.9.3 运行独立工程 `clean build check shadowJar`，CLI 32、core 32、source 6、storage 1，共 71 例。仅复制 JAR 到中文临时路径运行帮助、版本、docs、init、配置校验和离线扫描。COS 集成由单独任务执行，不计入默认测试。
- 玩家端回环互操作使用真实发布目录。四版依次验证两个外部 Mod、一个托管 Mod、两项配置和资源包，增删 Mod、调整必需性、修改配置、幂等重发，最后用更高序号恢复第一版内容。真实开发桶测试用独立进程清除 COS 凭据，仅用公开目录和临时公钥，通过 PackClient 验签，PackDownloads 从空缓存下载全部 3 个对象并核对长度与 SHA-256。根工程定向测试共 102 例通过，无跳过，checkstyle、checkTranslations 通过，仍有既有 JavaFX 模块警告。仅新增或扩展下游测试，未修改玩家端生产逻辑、上游文件和根构建，无新增上游同步入口。
- 未使用生产密钥、生产域名、CDN、真实整合包或真实 Mod 平台，未验证其他操作系统。故障注入在模拟后端和回环环境执行，未破坏真实桶内容。

## 公开复验与代理回归

- [网络参数](commands.md#网络参数与诊断)已接入内置帮助、配置字段规范、公开 GET、平台和 COS 客户端。校验保留只读语义和原退出码。状态查询公开响应头和响应体的默认时限从各 8 秒改为与公开复验一致的 30 秒和 60 秒。
- 独立项目 `gradlew.bat --offline clean build` 共 74 例通过。回环用例覆盖显式代理、配置优先级、响应头和响应体超时、重定向拒绝、长度及摘要异常、公开复验待处理状态及脱敏。最终 JAR 通过启动器 `PublisherInteropTest`，根项目 `checkstyle checkTranslations` 通过。
- 在开发桶已有的第二版上只读执行 `verify --remote`，通过本机 HTTP 代理将三项时限临时设为 20、120、300 秒。用时约 272 秒，133 个外部来源和 20 个自托管对象全部通过，`remoteVerified=true`。未重新发布或改动线上清单。此次没有用代理对 COS 执行签名写入。

## 进度（Q111、Q113）

以下阶段属于发布 CLI，与[玩家端 P0–P9](../README.md)独立编号。每阶段同步测试、文档、实际检查结果、未验项和下一步，不在最后阶段集中补测试。

| 阶段 | 工作与通过条件 | 状态 |
|---|---|---|
| P0 | 建立独立 Wrapper、四模块及依赖方向，干净检出可独立构建 | 已完成（独立副本验证） |
| P1 | CLI、配置、JSON、退出码，JAR 可执行并检查配置 | 已完成 |
| P2 | 扫描、过滤、身份与策略，生成完整合成扫描报告 | 已完成 |
| P3 | 离线自托管、签名、落盘复验和玩家端黑盒消费 | 已完成 |
| P4 | 两个平台、来源缓存及混合来源构建，覆盖异常回退 | 已完成（平台模拟） |
| P5 | 增量复用、候选序号、历史、diff 及 verify，完成版本管理验证 | 已完成 |
| P6 | 存储抽象、本地发布、并发保护与事务，完成多版本恢复验收 | 已完成 |
| P7 | COS、并发上传、增量验证、公开复验，记录模拟和真实联调范围 | 已完成（含开发桶匿名读取） |
| P8 | 完善中文内置文档和 Agent 指南，复核全流程与最终独立 JAR | 已完成 |

## 构建及版本（Q108–Q110）

在 `tools/pack-publisher/` 运行。P1 已接入 Shadow，测试包括独立 JAR 启动检查。

| 命令 | 用途 |
|---|---|
| `.\gradlew.bat test` | 模块自动化测试 |
| `.\gradlew.bat check` | 完整本地检查 |
| `.\gradlew.bat shadowJar` | Gradle Shadow 插件生成单个 Fat JAR |
| `.\gradlew.bat build` | 构建并生成发行 JAR |

独立语义化版本由项目 `gradle.properties` 管理，从 `0.1.0` 开始。当前唯一发行物为 `build/libs/pack-publisher-0.3.0.jar`，普通模块 JAR 仅作中间产物。不生成其他发行归档。完成 MVP 验收后再决定是否进入 1.0.0。默认构建不执行外网联调。本期不增加 GitHub Actions 工作流。

实现时维护子项目 README、CHANGELOG、JAR 内置中文文档、[根变更记录](../../../../CHANGELOG.md)和[维护入口](../publisher-cli.md)。仓库专题解释设计与验收，内置文档面向实际用户和 Agent。只记录确已运行的验证结果。

## 实施权限（Q112）

在已定设计内自主处理类名、私有方法、内部数据结构、兼容依赖版本、文档措辞、测试辅助工具和局部性能优化。设计冲突、公开命令或配置语义变化、新架构依赖、玩家端协议或生产行为变化及业务取舍需重新确认。遵守[仓库边界](../../../../AGENTS.md)，破坏性操作、生产凭据和真实部署需另行授权。未经明确要求不提交、推送、打标签、发布 Release 或部署。
