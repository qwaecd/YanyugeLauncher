# 架构与接入点

[返回阶段计划](README.md) · [下游架构约定](../architecture.md)

## 手动更新入口

实例列表和实例详情共用 [Instances.updateInstance](../../../HMCL/src/main/java/org/jackhuang/hmcl/ui/instances/Instances.java)。[PackManualUpdate](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackManualUpdate.java) 固定所点实例及其仓库，在工作线程识别订阅。只有其他整合包进入原向导。正式构建使用内置整合包公钥，开发构建的测试公钥仍受批准目录约束。

启动和手动检查共用 `PackInspection` 的恢复、验签和差异规划。`PackCheck` 衔接检查结果，`PackReview` 生成手动确认与完成提示，`PackAdmission` 只处理启动许可和失败后能否继续。确认后仅向 PackUpdate 提交刚才展示的计划，由它在锁内重新比较并检查游戏占用。此流程不申请游戏启动锁，不进入 LauncherHelper。组包模式下不按玩家规则比较工作目录，详见[手动检查更新](update.md#手动检查更新)。

## 首装和更新检查的取消

[PackProgress](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackProgress.java) 复用 TaskDialogPane 的取消回调和后台任务列表。点击取消或按 Esc 时，执行器先收到取消请求，随后窗口立即收起并提示后台清理。任务管理器仍持有队列位置直至实际停止。首装在队列完成回调中释放重复点击保护，排队时取消也能收尾。清理期间再次点击安装会提示稍后重试。

TaskListener 只跟踪本次执行器中 FetchTask 与 PackDownloads 暂存任务实际使用的虚拟线程。取消时由工作线程发出中断，以唤醒阻塞读取及并发许可等待。同步嵌套下载在重试与跳转前复核外层取消状态。不要中断文件应用、回滚或可复用的线程池工作线程。Java 17、不可中断的 I/O 和其他安装步骤可能仍要等待协作取消或超时。同步上游时复核 onRunning 的调用线程、onFinished 的失败路径和 TaskManager 的停止通知时序。

## P8 Mod 管理接入

ModListPage 负责展示标签、过滤待操作项、提示跳过原因，原有 ModManager 继续执行文件操作。业务判断集中在 PackModAccess 和 PackModPolicy，见[管理规则与验证失败处理](mod-management.md)。不改 HMCLCore 的识别、下载和重复 ID 行为，不注册新的 Provider。

## P10 加载器接入

在 [PackInspection](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackInspection.java) 校验订阅后比较本地实例。组件安装使用 HMCL 公开的 `installComponentRemoteAsync` 和 `checkComponentCompletionAsync`，实例 JSON 与受管文件共用 [PackUpdate](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackUpdate.java) 的日志和提交点，详见[恢复顺序](update.md#p10-加载器换版)。普通组件向导会在自己的事务中提前提交实例 JSON，故不直接调用其 `updateInstanceAsync`。

HMCL 仓库保留不可变实例快照。更换或恢复 JSON 后需要刷新仓库并按原 ID 取回实例。PackStartup 交回最新对象，LauncherHelper 在解析启动清单前更新该对象和继承设置。保留原账号、进程锁和一次性启动参数。手动组件管理页与向导均在写入前独立检查订阅状态。

## P7 启动接入

[LauncherHelper](../../../HMCL/src/main/java/org/jackhuang/hmcl/game/LauncherHelper.java) 保留实例、账号和启动选项。真实启动在打开原启动进度窗前进入 [PackStartup](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackStartup.java)，导出脚本沿用原流程。普通实例和其他 Provider 不参与专属更新。只有识别到订阅记录或未完成的事务标记时才进入专属流程。若配置已完全丢失且无事务痕迹，不猜测绑定。

[PackMarkers](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackMarkers.java) 只探测磁盘标记。启动快速路径、完整检查和实例权限都区分启动器更新和开发版组包同步。即使缺少订阅文件，启动也不能跳过待恢复的事务。

`modpack.publication` 提供可信发布快照 `PackPublication` 和复验接口 `PublicationVerifier`。订阅层的 `PackTrust` 选择工作区信任范围，下载层在每批下载前通过接口复验。下载失败只传递稳定的类别和签名相对路径，`PackMessages` 据此生成双语提示。

FX 线程读取继承设置、显示任务和纯文本弹窗。工作线程识别配置、执行 [PackCheck](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackCheck.java) 并取得实例锁。成功或明确继续后直接进入 launchPrepared，不再调用 launch。创建游戏进程及启动任务停止时通知 [PackGame](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackGame.java)。见[锁与恢复顺序](update.md)。

## 基线源码与边界

以下是 P0 起点的现有行为。同步上游时按类和方法重新核对，不依赖固定行号。

| 已有入口 | 当前行为及后续使用方式 |
|---|---|
| [MainPage](../../../HMCL/src/main/java/org/jackhuang/hmcl/ui/main/MainPage.java) | 基线的 launchNoGame 安装并启动最新受支持的正式版原版游戏。下游将首页和侧栏实例入口交给 PackLaunch。 |
| [Instances.launch](../../../HMCL/src/main/java/org/jackhuang/hmcl/ui/instances/Instances.java) | 空参数另有下载引导。保留正常实例选择、账号与启动流程。 |
| [LauncherHelper](../../../HMCL/src/main/java/org/jackhuang/hmcl/game/LauncherHelper.java) | 依赖阶段先判断继承后的 notCheckGame，再按配置类型调用 Provider 补全。启动信息和 Java 已提前解析，因此此处不升级游戏组件。 |
| [ModpackHelper](../../../HMCL/src/main/java/org/jackhuang/hmcl/game/ModpackHelper.java) | 参考 Provider 注册和分派。优先通过自有类型接入，避免修改现有 Server 语义。 |
| [ServerModpackRemoteInstallTask](../../../HMCLCore/src/main/java/org/jackhuang/hmcl/modpack/server/ServerModpackRemoteInstallTask.java) | 参考 GameBuilder 隔离安装和组件选择。原任务还会创建 Server 专有补全，不能直接套用整个任务。 |
| [ServerModpackCompletionTask](../../../HMCLCore/src/main/java/org/jackhuang/hmcl/modpack/server/ServerModpackCompletionTask.java) | 原实现取 server-manifest.json，按 overrides 路径下载，可能在下载成功前删旧文件。只参考差异思路。 |
| [ModpackUpdateTask](../../../HMCLCore/src/main/java/org/jackhuang/hmcl/modpack/ModpackUpdateTask.java) | 整实例备份恢复，成功后保留备份。自动更新只需备份本次受影响的受管文件。 |

业务放在 `HMCL/src/main/java/xin/yanyuge/launcher/modpack/`，资源沿用自有目录。按职责分离清单与订阅、来源解析、首次安装、差异规划、更新事务和 UI。具体类名由实现阶段确定。复用 HMCL 的实例仓库、依赖管理、任务调度与进度界面。优先使用公开扩展点，只有无法传递必要状态时才改上游入口。保留其他整合包 Provider、HMCLCore 通用下载器、HMCLBoot 和构建体系。

## P4 首装接入

- 首页、侧栏实例快捷项和切换菜单的安装项共用 [PackLaunch](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackLaunch.java)。等待扫描时只跟随原仓库，再次检查选中项和最新快照。已选实例保留启动和管理操作。未选中时，[HomeInstances](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/HomeInstances.java) 按 HMCL 菜单的隐藏标记统计可见项，无可见项才提供首装。菜单的显式安装允许另装一份。参见[入口与排查](installation.md#选择入口)。
- 开发构建额外提供测试安装入口。已验签测试实例可用 [PackAuthoring](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackAuthoring.java) 把文件同步交给发布工具，仍由启动器独占组件和订阅记录。
- [PackInstall](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackInstall.java) 使用 PackClient.fetch 获取一次发布，复用选中仓库的 DownloadProvider、CacheRepository 和 HMCL 任务进度。DefaultGameBuilder 会在组件成功时提交快照，故交给 [PackWorkspace](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackWorkspace.java) 私有仓库，仅把实例根重定向到游戏目录下随机临时目录，保留共享库与资源路径。整个过程中使用最终实例 ID。
- 全部 stage 任务成功后逐个复核摘要、长度和实际父目录，拒绝链接、目录连接、已有文件、动态实例 JSON/JAR 和 modpack.cfg 冲突。最后调用 saveInstalled，再将完整实例目录无覆盖移入 versions，清理本次暂存区。刷新后按 ID 选中，直接调用 Instances.launch。
- HMCLCore 的 DefaultGameRepository 在 JavaFX 发布完整扫描结果的回调内设置已加载状态。后台完成扫描到界面收到列表之间，旧的初始空列表仍处于加载中。草稿提交不改变加载状态。切换目录时未完成的点击不会在其他目录触发安装。
- 临时目录与 versions 必须可直接移动目录。首装没有跨进程锁或断电恢复，异常退出可能留下 versions 之外的临时目录。不自动清理其他运行留下的数据。首次交接通过 Instances.launch 注入一次性标记，跳过重复请求。

## P3 已实现的下载适配

[PackDownloads](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/download/PackDownloads.java) 按发布快照创建。传入 HMCL 依赖管理器的 DownloadProvider、CacheRepository、P2 的 PackTrust 和 Publication。构造时重新验签并解析原文一次，防止调用方自行拼装未经验证的模型。

对快照内每个待下载条目调用 `stage(entry, staging, local)`，返回单次使用的 HMCL `Task<Path>`，阶段为 MODPACK_DOWNLOAD。staging 是调用者准备的独立暂存目录，local 可为空。目录安全、实际安装路径及文件归属由后续调用方验证。任务不按清单路径直接写入运行目录。

1. 本地文件或 HMCL 缓存内容符合清单时复用。复用结果同样校验。
2. 优先 Modrinth，再尝试可用的 CurseForge 来源。先用清单中有效的精确文件地址，交给 HMCL 下载源候选机制。缺少或失效时按平台 ID 解析指定文件，禁止追随平台最新版本。CurseForge API 可用性取决于授权配置。
3. 平台不可直接取得的发布文件使用通用 HTTP 来源。首版不为平台文件生成 HTTP 备用副本。玩家网络故障时只尝试清单实际提供的候选，不能自行猜测托管地址。
4. 复用 [ModrinthCompletionTask](../../../HMCLCore/src/main/java/org/jackhuang/hmcl/modpack/modrinth/ModrinthCompletionTask.java) 的候选地址、缓存接入方式及 [FileDownloadTask](../../../HMCLCore/src/main/java/org/jackhuang/hmcl/task/FileDownloadTask.java) 的校验能力。检查长度与 SHA-256，错误内容不得进入实例。候选耗尽交给[失败处理](update.md)。

平台适配参考 [Modrinth 仓库](../../../HMCLCore/src/main/java/org/jackhuang/hmcl/addon/repository/ModrinthRemoteAddonRepository.java)和 [CurseForge 仓库](../../../HMCLCore/src/main/java/org/jackhuang/hmcl/addon/repository/CurseForgeRemoteAddonRepository.java)。启动器仅处理公开 URL，不依赖存储厂商、桶名称、存储密钥或发布后台。

### 解析与失败边界

- [PlatformFiles](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/download/PlatformFiles.java) 复用 HMCL 的平台地址、元数据请求、模型及下载源。Modrinth 的 getAddonFile 未实现，版本列表转换仅取首个文件，因此请求固定版本元数据，核对项目、版本、文件大小和可用的摘要，保留符合条件的次要文件。CurseForge 的 LatestFile.downloadUrl() 会在平台返回空时推算地址，故单独读取响应中的原始直链并核对两个 ID。没有平台 API 配置时仍可使用清单已有直链。
- 同一条目按实际候选 URL 去重，每个候选沿用 HMCL 的重试、镜像顺序和超时。平台元数据不接受重定向，响应限制为 4 MiB。文件候选及每次重定向要求 HTTPS，唯一明文例外为 P2 测试订阅的同端口 IPv4 回环地址。相对来源以原订阅目录为基准。
- 本地文件只读，不能把玩家文件交给可创建硬链接的缓存恢复流程。缓存使用 HMCL 的 SHA-256 命名空间。复制结果再次校验。网络传输在解码后限制长度，交由 FileDownloadTask 比对完整摘要后才写入暂存目标和缓存。
- 成功后调用方接管随机暂存文件，失败或取消则清理该任务的暂存目标。P4/P6 负责整批暂存文件的生命周期。P3 不移动到活动目录、不删除旧文件、不调用 saveInstalled。涉及两处上游通用接口，见[修改清单](../upstream-changes.md)。
