# 上游修改清单

当前 HMCL 基准为 [a2c98af57](https://github.com/HMCL-dev/HMCL/commit/a2c98af57d21f90dd189b17fd5373f1908b5433b)。

```text
a2c98af57d21f90dd189b17fd5373f1908b5433b
```

| 上游路径 | 修改原因与范围 | 同步时复核 | 可移除条件 |
| --- | --- | --- | --- |
| [AGENTS.md](../../AGENTS.md) | 在原有 Java 规则前增加下游维护约束和[设计适配规范](ui-design.md)入口 | 对照上游新增要求，保留原规则适用范围和界面修改边界 | 团队改用等效的统一入口 |
| `.gitignore` | 忽略根目录个人测试文件 | 仅匹配 `/temp/` | 上游提供同等规则 |
| `HMCL/build.gradle.kts` | 版本、签名、图标及产物路径。窗口、EXE 和 Linux 包从团队 PNG 生成图标。资源任务从仓库根目录复制完整 LICENSE 到 yanyuge，避免第三方同名资源冲突 | 核对图标组、内嵌外壳、窗口 PNG、DEB/RPM 的 256 像素图标、许可文本、标签和签名 | 上游提供等价发行配置 |
| `.github/workflows/gradle.yml` | 安装 Node.js 并调整产物名称和上传路径 | 核对图标依赖和无签名测试产物 | 上游支持同等构建环境与命名 |
| `Metadata.java` | 名称、应用标识、稳定版清单及更新日志地址 | 核对共享目录、品牌、下载地址及 stable.html 拼接规则 | 支持外部品牌配置 |
| `ui/Controllers.java`、`ui/FXUtils.java`、`ui/main/MainPage.java` | 标题状态、自绘标题栏和窗口图标 | 复测验签、标题栏和任务栏图标 | 有等效品牌入口 |
| `ui/Controllers.java` | 主场景样式初始化后挂载 LauncherStyle。HMCL 的场景样式表已有绑定，只在主场景根节点附加一份带作用域的配色 | 核对场景根节点和 Monet 色值绑定，验证浅色、深色、主题覆盖、本地壁纸与独立日志窗口 | 上游提供等效的主窗口外观扩展点 |
| `ui/main/MainPage.java` | 首页按钮及公告只在页面内创建，传给 LauncherHome 组装一次。切换外观时保留首页控件。未选择实例时提示随仓库状态更新 | 按[设计适配规范](ui-design.md)复测明暗和壁纸切换、启动键、长实例名、右键和滚轮、手动安装、公告和更新提示。检查原始按钮样式类和布局约束 | 上游提供带原控件与仓库状态的首页插槽 |
| `ui/main/MainPage.java`、`ui/main/RootPage.java` | 原空实例主按钮和侧栏快捷项分别固定安装原版和打开列表。两处共用 PackLaunch 判断与重复点击保护，保留右键菜单和独立列表入口。LauncherHome 按构建身份组合菜单操作 | 复核仓库加载、已选实例启动及管理、可见项过滤、首装单次启动、开发版双入口和正式版单入口，核对 GameBuilder 布局、modpack.cfg 与隔离规则 | 上游允许注入首页、侧栏和菜单操作 |
| `ui/instances/GameAdvancedListItem.java` | 无选中项时原提示固定指向下载页。交给 LauncherHome 随当前仓库快照更新，选中时恢复原有名称和图标 | 复核目录切换、初次扫描、仅有隐藏实例和选中状态变化 | 上游支持按仓库状态绑定未选中时的提示 |
| `setting/GameDirectoryManager.java` | 游戏目录所属配置文件只能在管理器内判断。为首装诊断提供只读布尔查询，不用绝对路径推测来源 | 核对工作区、用户级和旧配置迁入的目录归属，保持读取次序和保存行为 | 上游公开目录实际所属配置的只读查询 |
| `ui/game/GameSettingsPage.java` | 没有实例设置扩展点。仅开发版实例页把当前实例属性交给 PackAuthoringPane，面板在后台核实测试订阅 | 复核切换实例、全局预设、只读状态、正式签名不显示入口、确认开关和复制路径 | 上游开放实例设置插槽并提供选择变化通知 |
| `ui/instances/GameListPopupMenu.java` | 弹窗显示前没有添加操作的入口。新增可选的固定底栏，仅首页传入安装操作 | 检查列表滚动、弹窗高度、菜单关闭及重复打开。侧栏与多人联机仍只展示实例列表 | 上游允许为实例选择菜单附加操作 |
| `setting/LauncherSettings.java`、`ui/main/SettingsPage.java` | 通用设置页无外部插槽，工作区配置无下游字段注册接口。增加可保留未知值的 yanyugeDevelopmentPacks 属性和开发构建面板入口，业务在 PackSettings、PackSettingsPane 中 | 复核旧配置、只读工作区、自动保存和重启回填，确保 CI 与正式版忽略配置、隐藏入口，保留独立的启动器更新设置 | 上游提供工作区属性注册和通用设置页扩展点 |
| `ui/instances/Instances.java` | 两处「更新整合包」共用 `updateInstance`，上游直接打开导入向导，没有按订阅分流的扩展点。仅在此处交给 PackManualUpdate 识别，保留原向导回调 | 复核实例列表与详情传入的仓库和 ID、正式版订阅、组包只读、取消及其他 Provider 的原向导 | 上游提供按实例接管手动更新的异步扩展点 |
| `ui/instances/ModListPage.java` | 上游没有按实例过滤 Mod 操作的扩展点。在 FX 线程捕获只读订阅设置快照，交给扫描线程加载 PackModAccess，行标签、开关、导入、批量操作、更新检查和还原菜单共用权限。开关外层接收禁用时的悬停事件并提示原因。开发构建切换组包模式后使旧扫描失效并刷新当前实例 | 复核工作区公钥与实例绑定、模式切换、行复用、开关提示与整行警告、异步刷新、禁用和备份后缀、全量及选中项更新、新增操作入口和其他 Provider 回归 | 上游提供统一的 Mod 权限和标签扩展点，覆盖单项和批量入口 |
| `game/LauncherHelper.java` | Provider 补全受完整性开关控制，启动注入器无法跟踪进程。PackStartup 负责恢复、首装免复查、检查及进程锁交接。换版后原对象仍持有旧清单，启动前接收相同 ID 的新实例和设置 | 复核当次启动的加载器、账号、设置继承、脚本导出、任务取消、进程创建和启动器先退出，确认继续只启动一次 | 上游提供可替换实例快照的启动前异步拦截及进程创建、失败回调 |
| `game/LauncherHelper.java` | 在已有进程交接点把本次是否立即退出传给 PackStartup。只有此处知道覆盖后的实际退出方式，Windows 订阅实例据此选择窗口维护方式 | [复测游戏窗口](server-pack/testing.md#windows-游戏窗口)，核对 CLOSE 退出顺序、隐藏时调度器关闭、测试启动强制 KEEP、普通实例及脚本隔离 | 上游的进程创建回调同时提供实际退出方式，或支持按实例设置游戏标题和图标 |
| `ui/instances/InstallerListPage.java` | 上游没有按订阅限制组件编辑的权限接口。委托 PackComponentAccess 控制组件行、删除及离线安装，防止绕过清单换版 | 复测切换实例、拖放/选择安装器、删除、OptiFine 和普通实例 | 上游支持在显示、移除和本地安装前按实例检查组件权限 |
| `ui/download/UpdateInstallerWizardProvider.java` | 向导可一次提交多项组件操作，打开后订阅状态可能变化。提交前针对当前实例逐项复核并显示拒绝原因 | 复测附加组件、已打开向导和事务期间只读限制 | 上游所有手工安装路径支持提交前权限回调 |
| `game/HMCLGameRepository.java` | 桌面端没有可配置的回收站进度开关。在现有 `moveToTrash` 扩展点委托 WindowsTrash 静默回收实例目录 | [复测安装失败清理、更新回滚及手动删除](development.md#windows-实例回收)，保留原生接口不可用时的上游路径 | 上游或 JDK 已支持静默回收 |
| `ui/main/AboutPage.java`、`FeedbackPage.java` | 署名与反馈入口 | 保留上游版权和来源 | 支持自有页面配置 |
| `setting/Accounts.java`、`ui/account/` 下的 `AccountListItemSkin.java`、`CreateAccountPane.java`、`MicrosoftAccountLoginPane.java` | 身份和缺少 ID 提示 | 核对登录方式和安全提醒 | 支持独立信任策略 |
| `upgrade/IntegrityChecker.java` | 团队公钥和强制验签 | 验证错签、未签名与有效签名 | 支持独立发行方 |
| `upgrade/UpdateChecker.java`、`UpdateHandler.java`、`ui/main/SettingsPage.java` | 上游动态接口与多渠道控件不能表达团队静态清单。委托 LauncherUpdates，固定 stable，支持重试，验签后复核包内身份，停用历史迁移。仅 UpdateHandler 同时掌握下载任务及两次进程交接，委托 UpdateTemp 清理本次临时 JAR | 检查更新源、版本比较、预览偏好、取消通知、两次交接的清理标记及共享文件 | 支持自定义清单、渠道、验签后检查和跨进程临时包清理 |
| `upgrade/HMCLDownloadTask.java` | 复用 FetchTask 逐跳检查，拒绝启动器 JAR 重定向 | 确认下载执行器各路径仍调用检查 | 可配置拒绝重定向 |
| [HMCLCore 的 DefaultGameRepository](../../HMCLCore/src/main/java/org/jackhuang/hmcl/game/DefaultGameRepository.java)、[DefaultGameRepositoryDraftTest](../../HMCLCore/src/test/java/org/jackhuang/hmcl/game/DefaultGameRepositoryDraftTest.java) | 后台刷新曾在 JavaFX 发布列表前置为已加载，单靠入口检查无法区分初始列表和已扫描的空目录。只调整完整刷新置位时机，让所有仓库的监听器同时看到新列表和就绪状态 | 复测首次扫描、切换目录、草稿提交及界面等待后按已选实例分流。快照仍在原线程封存 | 上游在发布刷新结果时同步更新就绪状态 |
| [HMCLCore 的 CacheRepository](../../HMCLCore/src/main/java/org/jackhuang/hmcl/util/CacheRepository.java) | P3 需按签名清单的 SHA-256 缓存，现有读写校验只接受 40 位 SHA-1，增加独立的 64 位十六进制校验 | 复查旧 SHA-1、错误键、损坏缓存和命中行为 | 上游原生支持 SHA-256 缓存键 |
| [HMCLCore 的 FetchTask](../../HMCLCore/src/main/java/org/jackhuang/hmcl/task/FetchTask.java) | 原有 beforeDownload 仅覆盖初始地址，新增默认无操作的逐跳检查。组合任务复用同一下载执行器，避免同步子任务绕过线程池限制 | 复测重定向、下载并发和取消，默认行为不变 | 上游提供等效的目标检查及组合任务调度入口 |

未注明模块的 Java 路径相对于 `HMCL/src/main/java/org/jackhuang/hmcl/`。新增的团队专用文档不列入上表。
每次直接修改、删除或重命名上游文件时登记原路径。用 `git diff --name-status <基准SHA> HEAD`
核对已提交差异，另查工作区及暂存区。同步时将基准更新到实际合入的上游提交，移除已消失的差异。
