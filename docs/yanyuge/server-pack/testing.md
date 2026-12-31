# 开发验证与交接矩阵

[阶段计划](README.md) · [仓库验证要求](../development.md)

## 当前验收范围与复测入口

### Windows 游戏窗口

- 运行 `.\gradlew.bat :HMCL:test :HMCL:makeExecutables checkstyle checkTranslations --offline --continue`，构建和检查通过。HMCL 测试 631 项通过，12 项跳过。`PackWindowTest` 三项均通过，覆盖进程隔离、隐藏窗口和弹窗过滤、句柄易主、按需恢复与图标尺寸选择。
- 在 Windows 11 使用开发版 EXE 和独立 LWJGL 3.3.3 进程，分别验证守护线程与立即关闭模式的辅助进程。重设中文标题和大小图标、销毁并重建窗口后，读回的标题与实例名一致，两个图标句柄恢复。另在临时目录运行 Minecraft 1.21.1 原版演示模式，调用同一辅助进程入口，验证标题替换和图标重设后的恢复。
- 待在完整 NeoForge 订阅实例中从首页启动，切换世界、进服并对照普通实例，目视检查标题栏及 Alt+Tab。切换到启动后立即关闭，再确认游戏退出后辅助进程结束。上述独立进程实测未经过账号和订阅启动界面。

### 启动、订阅与下载边界

- `PackRoutingTest.interruptedPublisherBlocksStartup` 走实际启动分流，验证无订阅、只有组包中断标记时两种检查设置都不会调用启动回调，同时覆盖普通实例和更新恢复分流。`PackBuildTest` 隔离构建身份，确认只有开发版识别组包同步标记。`PackSettingsTest` 使用公开测试向量。这三组测试都无需监听本机端口。
- `PackPlannerTest.oneGenerationPerComparison` 验证一轮规划只使用同一代记录，`PackUpdateTest.replacedSubscriptionInvalidatesReview` 验证确认后更换记录会阻止写入。
- `PackDownloadsTest.categorizedFailures` 检查平台查询与文件校验失败的分类、优先级及 URL 脱敏。`PackRoutingTest.downloadCategories` 核对各类别的提示。`PackChannelTest` 覆盖失败提示与继续启动的交接。

### 手动检查更新

用本机发布工具 JAR 设置 `YANYUGE_TEST_PUBLISHER_JAR`，在根目录运行以下检查。此次 229 项测试全部通过，无跳过，包含发布工具回环互操作。另核对了开发版 EXE 内嵌的 JAR、入口类和 SHA-256。

```powershell
.\gradlew.bat :HMCL:test --rerun --tests "xin.yanyuge.launcher.modpack.*Pack*Test" --tests xin.yanyuge.launcher.modpack.subscription.PublisherInteropTest :HMCL:makeExecutables checkstyle checkTranslations --offline --continue
```

`PackManualUpdateTest` 和 `PackRoutingTest.manualDialogs` 使用临时实例、回环签名服务和独立 JavaFX 场景，覆盖原订阅地址、无变化、同名新序号、确认前不写入、确认后不重复请求清单、文件变化、坏签名、受损订阅、游戏占用后重试、加载器修复与弹窗按钮。`PackAuthoringTest.authoringInstance` 还覆盖组包只读和确认前切入组包模式。`PackStartupTest.ordinaryAndServer` 检查普通实例和上游 Server 类型的识别结果。`PackBuildTest` 隔离验证开发与正式构建的信任范围。

发版前在隔离工作区复核列表和详情两个实际入口，尤其是操作未选中的实例、关闭启动检查、更新后版本标签刷新，以及其他整合包仍打开导入向导。本次未用正式签名构建连接生产订阅。

### 组包模式

组包模式的构建隔离、切换和文件保护见 `PackBuildTest`、`PackAuthoringTest.authoringInstance`、`PackUpdateTest.editorPermissions`。独立 JAR 互操作和本机界面见[发布工具验收](publisher/testing.md#测试实例协作组包)。实际发给成员前，用隔离工作区复核首页双入口、窄窗口的订阅确认、实例设置切换、游玩与组包各自的模组操作，以及退出模式后更新。

以下各阶段记录保留当时的测试边界。P9 的统计早于取消修复，不能用它代表后续提交的全量测试结果。人工确认覆盖下载期间取消及游戏启动，真实客户端包进服、跨版升级、生产信任链和回退仍按[上线检查](deployment.md)逐项验收。

### P10 加载器换版验收

在 Windows、JDK 21、Gradle 9.9.3 下，先在 `tools/pack-publisher` 运行 `.\gradlew.bat --offline build check shadowJar --rerun-tasks`，110 项全部通过。再按下文设置 `YANYUGE_TEST_PUBLISHER_JAR`，在根目录离线运行启动器联调命令。HMCL 共 619 项，608 通过、11 跳过、零失败。跳过项为 GameDirectoriesTest 1 项、原生窗口相关 9 项和未配置远程测试数据的 PublisherPublicTest 1 项。开发 JAR、checkstyle 和 checkTranslations 通过。

- [PackLoaderTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackLoaderTest.java) 使用受控组件源验证 NeoForge、Forge、Fabric 的精确版本选择、版本列表刷新、补丁与实际依赖校验。独立 CLI 回环联调覆盖只在更高 revision 改变加载器版本及后续回退。
- [PackUpdateTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackUpdateTest.java) 覆盖文件与实例 JSON 同批更新、中断恢复、冲突保护和取消。PackStartupTest 覆盖本地修改确认、确认过期、失败后选择继续及另一个仓库已换版时的快照重读。[PackComponentAccessTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackComponentAccessTest.java) 核对专属实例组件限制和普通实例行为。
- 在独立临时副本上两次运行 Minecraft 1.21.1 与真实 NeoForge 安装器的 `21.1.233 → 21.1.234 → 21.1.233` 测试。使用临时签名订阅，每次切换后刷新 HMCL 仓库，核对实例 ID、加载器补丁、签名订阅和主 JAR 摘要。直接获取组件列表超时，改用本机回环源提供两版列表和已对照官方 SHA-256 校验的安装材料，复用本地依赖，执行 HMCL 安装任务与整合包更新事务。

本轮未验证公网完整下载、真实 Forge 或 Fabric 安装器、换版后的游戏启动和进服、生产签名和部署。上线前先升级启动器及发布工具，再按[部署交接](deployment.md)测试更高 revision 的加载器换版及回退。

### 干净检出

在仓库根目录按[开发验证](../development.md)核对 Java 和 Gradle。建议用 JDK 21 复测虚拟线程取消行为。以下命令使用仓库内测试，无需临时脚本或本机游戏目录。

```powershell
.\gradlew.bat :HMCL:test --tests 'xin.yanyuge.launcher.modpack.*'
```

核对测试报告中的跳过项。PackProgressTest 和设置页交互测试依赖 JavaFX 成功初始化。自定义订阅交互、安装和更新测试需要开发构建。自动化测试使用受控网络和合成组件，无法替代真实账号和生产站点验证。

### 开发构建与发布 CLI 联调

在 `tools/pack-publisher` 下执行 `.\gradlew.bat :publisher-cli:shadowJar`，回到仓库根目录按[互操作测试](publisher/implementation-plan.md)设置 `YANYUGE_TEST_PUBLISHER_JAR`。使用临时合成素材、独立密钥和回环 HTTP，保持 `YANYUGE_TEST_PUBLIC_PACK` 未设置。

```powershell
.\gradlew.bat :HMCL:test :HMCL:jar checkstyle checkTranslations --continue
```

- [PackBuildTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackBuildTest.java) 隔离构建标记，核对默认目录和自定义入口的限制。
- [PackAuthoringTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackAuthoringTest.java) 用真实 JavaFX 控件验证草稿与保存分离，预览只发送两次元数据请求。`PackInstallTest` 另用合成组件验证非默认目录首装、设置重读、恢复默认后原实例升级、Mod 权限、错钥和跨目录隔离。
- [PublisherInteropTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PublisherInteropTest.java) 使用独立 CLI JAR 生成公钥 PEM 与四版合成发布。开发构建从同一个 PEM 调用设置页预览并通过自定义订阅验签。

本次开发构建在 Windows 上使用 Gradle 9.9.3、JDK 21 和缓存依赖离线运行上述检查。HMCL 共 571 项，560 通过，11 跳过，零失败。跳过项为 GameDirectoriesTest 1 项、原生窗口相关 9 项和未指定远程 COS 测试数据的 PublisherPublicTest 1 项。独立 JAR 回环联调、checkstyle、checkTranslations 和开发 JAR 打包通过，仍有 JavaFX 模块和 Shadow 重复条目警告。隔离工作区实测开发 JAR 的通用设置页保存、重启回填、恢复默认以及启动器窗口和仓库初始化。构建限制通过临时元数据测试，未制作正式签名包，未验证远程测试地址、真实游戏下载或进服。

人工联调使用隔离的工作目录、HMCL_USER_HOME、HMCL_LOCAL_HOME、Java 用户目录和临时目录。启动开发 JAR，通过[通用设置](installation.md#开发构建联调)验证指定测试地址，核对公钥指纹。分别测试首装和保持同一目录与密钥的下一版本，再恢复默认，检查测试实例仍可更新。远程演练见[预发布 HTTPS 验收](deployment.md)。

### 旧版 Windows 本机演示记录

以下步骤记录旧版脚本的使用方式。该脚本依赖改写接入类副本，当前开发构建请直接使用设置页。

仅在已有忽略目录 `temp/pack-lab/` 时适用。它是临时联调工具，不随 Git 分发。依赖 Python 3.12、cryptography、JDK 21、JavaFX 21 和当前提交的开发 JAR。脚本在临时目录编译接入类副本，使用独立测试公钥和 `http://127.0.0.1:18961/main/`。普通 JAR 不加载这些覆盖类。脚本只在本机提供文件，仍执行签名和摘要校验。

1. 从仓库根目录运行 `.\gradlew.bat :HMCL:jar`，再运行 `python -B temp/pack-lab/lab.py prepare` 和 `python -B temp/pack-lab/lab.py check`。检查时关闭测试启动器，避免争用端口。切换提交后重新构建和准备。
2. 确认 `settings.json` 的 mode 为 demo。双击 `temp/Start.bat` 或原入口 `temp/pack-lab/Start.cmd`。测试 JAR、密钥、快照、缓存和客户端集中在 `temp/pack-lab/data/`。演示实例使用 `demo/client/`，真实素材放在 `input/`，real 模式另用 `real/client/`。不要共享整个数据目录，不自动迁移或清理旧环境。
3. 全新 demo 从 revision 1 开始。安装后修改 `config/yanyuge-lab-preserve.txt`。关闭游戏，保留启动器，在仓库根目录运行 `python -B temp/pack-lab/lab.py use 2`，开启完整性检查再启动。确认 managed 内容为 demo-2、手改内容保留、new 文件出现。退出游戏后同样切到 3，检查 managed 更新、未修改的 old 文件移除。不要在已升版的目录倒退序号。
4. real 模式只放经过筛选的客户端素材。修改同目录设置中的 mode、revision、optionalIds、modIds 和 policies 后重新 prepare、check，升级时再 use 对应新序号。脚本只生成本地 HTTP 来源，不能据此推断平台分发、授权或生产部署可用。

数据目录集中后，已重新生成并校验三版 demo，实测新入口打开启动器并完成仓库刷新，核对了配置、日志、缓存和临时目录。未在新目录重跑完整游戏下载和启动。上面的跨版本手工步骤为待执行用例。

## P9 后续回归 · 取消响应

- [PackInstallTest.cancelBlockedDownload](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackInstallTest.java) 用回环服务发送部分响应后暂停。覆盖 HMCL 文件下载与完整的模拟首装。JDK 21 虚拟线程下，服务端未恢复发送时取消后 3 秒内收到停止通知，未重试、未启动、未发布实例，首装工作目录已清理。
- [PackProgressTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackProgressTest.java) 在独立 JavaFX 场景触发取消按钮，覆盖正在运行和排队两种状态。确认窗口立即收起，任务保留到清理完成，排队取消不执行任务体。
- 本机人工复测已确认下载期间取消生效，游戏成功启动。测试环境为 Minecraft 1.21.1、NeoForge 21.1.233。此次未验证进服，未排查外网下载卡顿原因，也未在 Java 17 上验证阻塞读取时延。

## P9 集成验收

在 `feature/server-pack` 的 P8 提交 `629781919` 上增加 6 项集成测试。使用临时实例和缓存、回环 HTTP 服务、内存测试密钥及合成游戏组件。P9 只改测试和文档，不改变启动器运行行为。

### 场景与复现

以下前三个用例位于 [PackChannelTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackChannelTest.java)。在仓库根目录运行下列命令可独立复测。

```powershell
.\gradlew.bat :HMCL:test --tests 'xin.yanyuge.launcher.modpack.subscription.PackChannelTest' --tests 'xin.yanyuge.launcher.modpack.subscription.PackBuildTest'
```

| 用例 | 复现步骤与通过条件 |
|---|---|
| parallelChannels | 用同一包 ID 和名称从 main 与 pre-test 各安装一次，每次刷新交接只调用一次、请求清单、签名和文件各一次。共用仓库和缓存，交错执行 main 的 1 → 2 → 5 和 pre-test 的 8 → 9，每轮刷新后核对目录、订阅、版本与文件。两实例互不覆盖，玩家额外文件保留。累计 15 次请求，再次启动未变版本只增加 2 次元数据请求。 |
| continueAfterBrokenUpgrade | 首装 1、升级到 2，发布 3 后返回等长错误内容。检查得到 SHA-256 错误和继续选项，未留下待恢复事务。清空服务响应后连续触发两次继续，仅放行一次且请求计数不变，订阅文件逐字不变。独立 JVM 接管运行标记，在该实例工作目录读到第 2 版配置和合成客户端。退出后修正服务内容，下一次启动成功更新到 3。 |
| originalServerCompletion | 普通实例跳过专属检查，写入原 Server 配置后仍跳过。原 Provider 实际请求 server-manifest.json 和 overrides/note.txt，写回 Server 类型及新清单，无专属事务目录。与原有普通实例首装共存、选择和 Mod 管理回归一并运行。 |
| [PackBuildTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackBuildTest.java) | 三个独立类加载器分别使用临时 assets/hmcl.properties，经过真实 JarUtils 和 Distribution。开发与 CI 标记下允许显式测试工厂，release 标记拒绝相同入口。未更改生产公钥或构建脚本。 |

原 Server 用例初次直接使用 Task.run() 时跳过 preExecute，导致未创建请求。改用 TaskExecutor 后又暴露测试进程没有初始化全局缓存。最终通过 onReady 将原提供方的 FetchTask 指向临时缓存，保留其完整任务生命周期，不修改全局目录或上游实现。

### 检查结果

命令行 Java 17.0.11，Gradle 9.9.3 运行于 JDK 21.0.11。运行 `java -version`、`.\gradlew.bat --version` 和 `.\gradlew.bat :HMCL:test :HMCLCore:test --rerun :HMCL:jar checkstyle checkTranslations --continue`。两个模块均执行测试，构建、Checkstyle 和翻译检查成功，仍有 JavaFX 模块警告。

| 范围 | 总计 | 通过 | 跳过 | 失败或错误 |
|---|---:|---:|---:|---:|
| HMCL | 551 | 541 | 10 | 0 |
| 其中服务器整合包 | 168 | 168 | 0 | 0 |
| HMCLCore | 522 | 520 | 2 | 0 |

开发 JAR 内 yanyuge.build 为 development，包含启动检查、信任和权限类，未发现整合包测试类。独立临时工作目录、用户目录及本机 JavaFX 下启动，观察到 D3D 初始化和仓库刷新成功后关闭测试进程。

### 验收边界与同步影响

- 自动化集成范围通过。尚未用真实账号和 Minecraft 进服，未逐项点击 JavaFX 弹窗及拖放，未实测启动器先退出、断电、多个启动器并发写入或大型整合包性能。
- 发行标记用临时资源模拟。未打发行标签、生成签名发行包、使用生产密钥或访问生产 CDN、第三方平台。生产根地址与公钥仍为空。发行前须另行配置并验证 HTTPS、授权、正式签名及真实部署环境。
- 对照 `git diff --name-only d6791efb2 HEAD -- HMCL/src/main/java/org HMCLCore/src/main/java/org` 和[上游修改清单](../upstream-changes.md)，共五处。同步后复测 MainPage 的空仓库和首装交接、LauncherHelper 的取消和进程生命周期、ModListPage 的单项及批量操作、FetchTask 的逐跳检查及调度、CacheRepository 的 SHA-1 与 SHA-256 缓存兼容性。原 Server 提供方没有改动。

## P8 验证记录

[PackUpdateTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackUpdateTest.java) 新增 8 项。临时 JAR 写入 Fabric 元数据，由真实 HMCL ModManager 识别。使用独立测试签名和离线仓库，覆盖多 ID 匹配、不同文件名同 ID 玩家文件、混合批选的禁用与删除、更新候选过滤、外部禁用必需项后重新启用、可选项禁用后离线改名升级和再次启用。另核对导入目标、还原目标、过期行拒绝、UNKNOWN 文件名回退、坏订阅只读、普通实例及原 Server 类型。

命令行 Java 17，Gradle 9.9.3 使用 JDK 21。运行 `java -version`、`.\gradlew.bat --version`、`.\gradlew.bat :HMCL:compileJava` 和 `.\gradlew.bat :HMCL:test --tests 'xin.yanyuge.launcher.modpack.subscription.PackUpdateTest' -q`。补充 UNKNOWN 用例后运行 `.\gradlew.bat :HMCL:test :HMCLCore:test :HMCL:jar checkstyle checkTranslations --continue`，构建成功。PackUpdateTest 40 项通过，HMCL 合计 545 项，535 通过、10 跳过。HMCLCore 为 UP-TO-DATE，已有报告 522 项，520 通过、2 跳过。仍有 JavaFX 模块警告。

使用临时工作目录、隔离用户目录和本机 JavaFX 启动开发 JAR，观察到 D3D 初始化及仓库刷新成功后关闭进程。已验证权限判断和实际文件操作，未通过真实界面逐项点击、拖放或连接第三方平台下载。P8 上游改动仅涉及 [ModListPage](../upstream-changes.md)。

## P7 验证记录

[PackSubscriptionTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackSubscriptionTest.java) 和 [PackUpdateTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackUpdateTest.java) 合计新增 15 项。用临时仓库、独立测试密钥和回环 HTTP 服务验证设置继承、实例覆盖、首次交接免复查、普通实例及 Server 分流、关闭检查后禁用必需 Mod 仍可启动。原订阅 pre-test 升级只请求一次清单和一次签名，提交后取得启动锁。

覆盖 404、无效签名、损坏订阅、模拟超时、损坏下载、已知必需文件损坏、取消和继续只执行一次。损坏下载实际触发 SHA-256 失败，提示包含相对路径，旧订阅保留。启动超时分支注入 HttpTimeoutException，网络时限另见 P2。关闭检查仍能恢复中断事务，损坏日志在两种设置下都不能放行。独立 Java 子进程验证从启动锁交接到运行标记，运行时拒绝更新，退出后可更新。

运行 `.\gradlew.bat :HMCL:test --tests 'xin.yanyuge.launcher.modpack.subscription.*' -q`，订阅 38、规划 27、事务 32，共 97 项全部通过。运行 `.\gradlew.bat :HMCL:test :HMCLCore:test :HMCL:jar checkstyle checkTranslations --continue`，HMCL 537 项，527 通过、10 跳过。HMCLCore 为 UP-TO-DATE，已有报告 522 项，520 通过、2 跳过。首次 Checkstyle 报告五处缩进错误，修正后重跑构建、测试、Checkstyle 和翻译检查成功，未变化的任务复用已有结果。仍有 JavaFX 模块警告。

使用临时工作目录和独立用户目录，以 JDK 21 和本机 JavaFX 启动开发 JAR，观察到 D3D 渲染管线和仓库刷新成功后关闭测试进程。未实际点击弹窗、启动 Minecraft、模拟启动器先退出或接入生产服务。同步上游时复核 [LauncherHelper 入口](../upstream-changes.md)，特别是取消和创建进程的回调时序。

## P6 验证记录

[PackUpdateTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackUpdateTest.java) 新增 28 项全部通过。使用临时实例、独立测试密钥、真实 HMCL 缓存、下载暂存任务和文件移动。覆盖整批成功、无下载候选、玩家修改恢复副本、once 历史、禁用 Mod 改名且无网络来源、拒绝陈旧或伪造计划、实例运行标志、锁冲突和无变化时跳过提交。

在准备、暂存、激活日志、移走旧文件、写入新文件、验证和提交后注入中断，重新创建服务并重复恢复。覆盖恢复中再次中断、同序号修复、损坏日志、恢复时玩家再次修改、回滚失败优先于取消、恢复路径被重定向。通过 HMCL TaskExecutor 发起取消，Windows 使用禁止删除的真实文件句柄验证占用回滚。链接测试在无符号链接权限时使用目录连接。磁盘不足通过注入 IOException 模拟，离线通过禁用下载候选模拟。

命令行 Java 17，Gradle 9.9.3 使用 JDK 21。运行 `java -version`、`.\gradlew.bat --version`、`.\gradlew.bat :HMCL:compileJava`、`.\gradlew.bat :HMCL:test --tests 'xin.yanyuge.launcher.modpack.subscription.PackUpdateTest'` 和 `.\gradlew.bat :HMCL:test :HMCLCore:test checkstyle checkTranslations --continue`。最终构建成功。HMCL 522 项，512 通过、10 跳过。HMCLCore 为 UP-TO-DATE，已有报告 522 项，520 通过、2 跳过。均无失败，仍有 JavaFX 模块警告。

P6 只修改自有包、测试及文档，无上游源码或 UI 变更。同步时复核实例目录布局、HMCL 任务取消与完成回调、缓存和下载接口。未真实填满磁盘、强杀 JVM 或断电，未测试多进程竞争、恶意并发替换、大包性能、真实游戏生命周期和生产网络。启动接入见上方 P7 验证记录。

## P5 验证记录

[PackPlannerTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackPlannerTest.java) 27 项全部通过。使用临时仓库、桌面版订阅布局、内存测试密钥和离线签名快照。对比规划前后的目录与文件内容，包含 modpack.cfg。覆盖同序号损坏和缺失、跨版本增删、三种策略、玩家恢复副本标记、高序号重发旧内容、拒绝低序号和同序号不同原文、游戏组件变化、篡改候选和伪造模型。

验证多 ID 权限、可选 Mod 改名与禁用偏好、必需 Mod 恢复、额外文件不受干预、两个变体同时存在、元数据和禁用路径冲突、旧路径指向外部目录时拒绝规划。Windows 无符号链接权限时测试使用目录连接。仅测试权限规则，未操作真实管理界面。

命令行 Java 17，Gradle 9.9.3 使用 JDK 21。运行 `java -version`、`.\gradlew.bat --version`、`.\gradlew.bat :HMCL:compileJava`、`.\gradlew.bat :HMCL:test --tests 'xin.yanyuge.launcher.modpack.subscription.PackPlannerTest'` 和 `.\gradlew.bat :HMCL:test :HMCLCore:test checkstyle checkTranslations --continue`。最终构建成功，HMCL 494 项中 484 通过、10 跳过。HMCLCore 为 UP-TO-DATE，已有报告 522 项中 520 通过、2 跳过。均无失败，仍有 JavaFX 模块警告。

P5 只新增自有包和测试，无上游源码、界面或构建改动。同步时复核桌面版 modpack.cfg 隔离、LocalModFile 的文件与 ID 和 LocalAddonManager.DISABLED_EXTENSION。未验证大包性能、规划后并发变化、状态持久化、更新事务或真实游戏启动。

## P4 验证记录

[PackSubscriptionTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackSubscriptionTest.java) 新增 10 项，合计 27 项全部通过。使用临时游戏目录、回环签名服务、内存密钥、合成组件版本与缓存客户端，运行真实 DefaultGameBuilder、草稿提交、文件下载和仓库刷新。覆盖加载等待、空仓库、已有实例未选中、普通启动和手动安装分流、同名目录顺延、动态元数据冲突、Windows 目录连接、安装途中目标被占用、刷新前订阅丢失。初次运行因参数化测试的 TempDir 参数顺序错误失败，调整后通过。Windows 无符号链接权限，改用临时目录连接验证。

损坏文件首装失败后无活动实例，重试成功时记录 3 次 HTTP 请求（清单、签名、可选 Mod 各一次）。检查隔离目录里的客户端、启用状态的 Mod 和 modpack.cfg，刷新后在工作线程重验本地订阅，启动回调恰好一次。首装路径没有完整性设置输入，代码审阅确认 notCheckGame 只影响后续 HMCL 启动检查。未通过真实设置界面切换该开关。

命令行 Java 17，Gradle 9.9.3 使用 JDK 21。运行 `java -version`、`.\gradlew.bat --version`、`.\gradlew.bat :HMCL:compileJava`、`.\gradlew.bat :HMCL:test --tests 'xin.yanyuge.launcher.modpack.subscription.*'` 和 `.\gradlew.bat :HMCL:test :HMCLCore:test :HMCL:jar checkstyle checkTranslations --continue`。最终构建成功，HMCL 467 项中 457 通过、10 跳过。HMCLCore 任务命中 UP-TO-DATE，已有报告 522 项中 520 通过、2 跳过。均无失败。仍有 JavaFX 模块警告。

用临时 HMCL、用户及工作目录启动开发 JAR，日志确认 JavaFX 渲染管线初始化和仓库刷新完成，随后关闭测试进程。未验证可见布局、点击及取消、真实账号与游戏进程、生产 HTTPS、真实组件服务、恶意并发替换或断电恢复。上游接入仅涉及 [MainPage](../upstream-changes.md)，同步时复核启动分流、组件安装布局和桌面订阅路径。

## P3 验证记录

[PackDownloadsTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/download/PackDownloadsTest.java) 15 项和 [PackSubscriptionTest.stagePublication](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackSubscriptionTest.java) 1 项通过。使用合成平台数据、真实 HMCL 下载器、临时缓存及回环 HTTP 服务。核对直链命中、过期链接重新解析、平台切换、Modrinth 多文件、CurseForge 缺失直链、相对路径、绝对地址及镜像顺序、损坏缓存重取、SHA-1 兼容、摘要和长度错误、非法重定向与失败清理。集成用例从签名发布快照走到暂存文件，不写活动目录及订阅记录。

运行 `.\gradlew.bat :HMCL:compileJava`、定向测试 `.\gradlew.bat :HMCL:test --tests 'xin.yanyuge.launcher.modpack.download.*'`。集成测试初版错误实例化抽象仓库，改为只传入下载源与缓存。最终 `.\gradlew.bat :HMCL:test :HMCLCore:test checkstyle checkTranslations --continue` 成功。HMCL 457 项，447 通过、10 跳过。HMCLCore 522 项，520 通过、2 跳过。两个模块均无失败，JavaFX 模块警告仍存在。

没有使用生产密钥、真实第三方 API 或生产 CDN。跨域地址通过本地镜像模拟，尚未验证真实 HTTPS 链路、大规模并发或界面取消。同步上游时复核 [FetchTask 和 CacheRepository](../upstream-changes.md)。

## P2 验证记录

[PackSubscriptionTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackSubscriptionTest.java) 使用 IPv4 回环 HTTP 服务、临时实例、内存生成的密钥和独立的[公开验签向量](security.md)。16 项全部通过。覆盖错误公钥、未签名与篡改、先验签后解析、无效目录、拒绝重定向、超时、响应上限、订阅隔离、实例改名、完整清单重读、同序号冲突、回退、错包、组件变化、外来配置与损坏记录保护。

环境同 P1。运行 `.\gradlew.bat :HMCL:compileJava`、定向测试 `.\gradlew.bat :HMCL:test --tests 'xin.yanyuge.launcher.modpack.subscription.*'`，补充完整文件清单用例后运行 `.\gradlew.bat :HMCL:test checkstyle checkTranslations`。模块共 441 项，431 通过，0 失败，10 跳过（同 P1），含 P1 的 42 项。仍有 JavaFX 模块警告。

未接入生产域名、生产公钥、外部 HTTPS 服务、实际启动或文件下载。未测试真实发行包、跨进程竞争及断电恢复。只新增自有包和测试，无上游源码改动。同步时复核 DefaultGameInstance 的配置路径及 ModpackConfiguration 序列化结构。

## P1 验证记录

[PackManifestParserTest](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/manifest/PackManifestParserTest.java) 使用合成内存样例。42 项全部通过，包括多 ID、来源类型、字段诊断、不可变集合、非法路径和编码逃逸。首次运行发现未知来源先报 URL 错误，已改为先分派来源类型，复测通过。

运行 `java -version` 和 `.\gradlew.bat --version`，命令行 Java 17，Gradle 9.9.3 使用 JDK 21。执行 `.\gradlew.bat :HMCL:test checkstyle checkTranslations`。模块共 425 项，415 通过，0 失败，10 跳过（GameDirectoriesTest 1、NativeWindowDecorationTest 4、WindowBoundsTest 5）。有 JavaFX 模块配置警告。P1 仅新增自有包及测试，没有上游文件改动。未接入或验证签名、网络、真实文件写入、安装和启动界面。

## 阶段验收矩阵

各阶段实际执行范围和未覆盖项以上方记录为准。用临时目录、测试账号、独立测试密钥、合成文件、本地服务和可控平台响应。不得使用玩家目录、生产凭据或真实发布服务。

| 阶段 | 最少覆盖场景 | 判定依据 |
|---|---|---|
| P1 | 多 ID、可选 Mod、三类来源、缺失字段、未知协议、非法摘要、重复路径、大小写冲突、路径逃逸 | 正常解析或明确拒绝，无文件副作用 |
| P2 | main 与 pre-test 独立、实例重命名、默认地址变更、错误公钥、未签名、篡改、HTTP 降级、错包、旧序号 | 绑定不漂移，拒绝非法发布，开发测试也验签 |
| P3 | 直链命中、重新解析、平台候选失败、HTTP 相对及跨域地址、损坏缓存、内容不符 | 记录请求顺序和次数，失败不落入活动目录 |
| P4 | 仓库加载中、空仓库、已有普通实例、同名目录、安装失败及重试、关闭检查首次安装 | 独立隔离，不覆盖普通实例，成功后只启动一次 |
| P5 | 同序号缺失及损坏、跨多个发布、组件变化、运维回退、三种策略、路径冲突 | 核对计划、文件内容和保留项，计划阶段不写活动文件 |
| P6 | 断网、磁盘不足、文件占用、应用中取消、逐步中断并重启、多次恢复、链接逃逸 | 旧文件与清单一致，成功才提交，玩家恢复副本保留，实例外无写入 |
| P7 | 全局与实例覆盖、关闭后手动禁用必需 Mod、超时、坏本地清单、继续、取消、恢复失败 | 关闭时更新请求和启动验证均为零。继续不重试，取消不启动，弹窗说明原因 |
| P8 | 必需与可选单项和批量操作、可选禁用后改名升级、玩家额外文件、不同文件名重复 ID | 权限符合[管理表](mod-management.md)，不新增重复 ID 干预 |
| P9 | 首装到多次更新、失败后旧版启动、不同路径并存、普通实例及原 Server 包回归、开发与发行环境隔离 | 记录集成结果、失败复现步骤、未覆盖项与上游同步影响 |

代码阶段先核对 Java 和 Gradle 环境。按涉及模块运行测试，界面变更做启动冒烟，Java 或翻译变更运行 checkstyle 和 checkTranslations。具体命令以仓库验证要求为准。交接时区分模拟平台、真实平台和实际图形界面验证，禁止将未执行的场景标为通过。
