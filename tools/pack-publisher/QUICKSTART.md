# 整合包发布工具 · 团队上手指南

准备好 **Java 17** 和一个受保护的本地工作目录即可，无需源码或 Gradle。下文使用 Windows PowerShell。收到 `team.zip` 的发布人从“接手发布项目”开始，单独收到工具 JAR 的成员从[首次准备](#首次准备)开始。

## 一、人工操作

### 接手发布项目

仅限获准签名和发布的成员。通过独立可信渠道向发送人确认完整 ZIP 的 SHA-256 和口令。在 `team.zip` 所在目录核验摘要，**不符时不要解压或运行随包程序**。

```powershell
$expected = Read-Host '输入已核实的完整 ZIP 的 SHA-256'
if ((Get-FileHash -LiteralPath .\team.zip -Algorithm SHA256).Hash -ne $expected) { throw '交接包摘要不符' }
```

把外层 ZIP 解压到新的受保护目录，保留加密的 `project.zip`。在包含 `pack-publisher.jar`、`README.md` 和 `project.zip` 的目录打开 PowerShell。使用下面的网页或命令行任一种方式即可。

### 用浏览器操作

```powershell
java -jar .\pack-publisher.jar web
```

工具会打开本机页面。保留终端。如果没有自动打开，访问终端给出的本机地址，输入本机配对码。该码只用于连接这次启动的工具，不要转发。

选文件时会弹出本机窗口。如果没看到，可以查看任务栏，或点网页里的「取消选择」回到原来的文件。也可以在项目或交接包所在目录启动工具，让它自动查找文件。

1. **接手。** 在「导入交接包」里确认文件和导入位置，输入交接人单独发来的口令。有公钥指纹时一并填写。默认新建 `project`，目录已存在时可以更改位置。下次启动直接选「已有项目」，打开 `publisher.toml`。
2. **核对更新并选文件。** 打开项目会检查团队版本。看到「查看变更」时，先[同步团队版本](#同步团队版本)。如有上次签名包，点「准备新版本」。打开文件夹，修改文件后重新扫描，再勾选要分发的内容。「允许停用」的模组仍会安装。请单独检查未识别的文件和分发授权。
3. **打包。** 填写玩家看到的版本名称和更新说明，核对下载来源，点「打包并签名」。工具不会改写 `publisher.toml`。发布成功后会记住已采用的文件选择和安装方式。检查差异，特别是移除项、加载器换版和团队托管的文件。
4. **预演和发布。** 点「开始预演」，工具只读取目标。核对存储位置、订阅地址、序号和预计上传量，确认只有自己在发布。勾选确认项，再点「正式发布」和「确认发布」。仅存储验证通过时，还需单独确认玩家能否下载。
5. **中断后继续。** 保留整个项目。已在发布时中断的，用原目标「读取签名包」并「查看状态」。排除网络、存储或公开读取问题后，用原包重新预演并确认发布。若提示团队版本更新，先同步再打包。遇到签名异常或清单丢失，请停下并向上次发布人核对。

点「退出工具」结束服务。关网页后任务仍会继续，刷新会丢失尚未打包的编辑。请保护项目目录中的明文密钥和存储配置。

### 同步团队版本

例如，你发布了 1.0.0，同事接手后发布了 1.0.1。你再次打开项目时，先合入同事的更新，再准备 1.0.2。**所有发布人都要使用 0.3.0 或更高版本的工具，指向同一个存储目标和订阅地址，一次只安排一人发布。** 仅把工具或配置复制给同事不会传送新文件。交接包默认的本地 `staging/` 各自独立，使用本地存储时要先核实实际站点。

1. 在已有项目里点「查看变更」。没有提示时可点「检查更新」。只查看不会改文件。首次接手或升级旧工具时，可能需要多核对一些本地独有的文件。
2. 「团队更新」列出将接收的内容，「本地修改」列出会留下的改动。只需处理「需要选择」。例如，同事更新了模组，你改了配方，这两处会一起保留。若双方都升级了同一个模组，选择要安装的那一份。遇到一方删除的文件，仔细看选项是否写着「移除」。
3. 小型配置可点「对比配置差异」，查看能识别的开关和数值。页面只显示部分差异，最终保留一整份文件。拿不准时先向同事核对。点「返回项目」可暂时离开，不改本地文件。
4. 保存外部编辑器中的修改，核对新增、更新和移除数，再点「备份并同步」和「确认同步」。这一步只更新自己的工作文件。网页会重新扫描，之前未打包的页面勾选和版本草稿会重置。检查文件并填写下一版信息，重新打包、预演和发布。
5. 在下一次同步或发布前，可在项目页点「撤销上次同步」。上次操作中断时点「恢复同步前的文件」。如果同步后又编辑过受影响的文件，先另存新改动。撤销不会改变团队已发布的版本，之后仍须重新检查更新。

请把项目和待打包的文件夹放在同一个磁盘分区，方便工具安全地备份和恢复。模组的识别结果不同，先向发布人核对模组目录和工具版本。

**用命令行时**，先运行 `java -jar .\pack-publisher.jar sync`。如果输出「已基于最新团队版本」或「暂无发布记录」，可继续准备文件。需要同步时，先复制本次计划摘要。按提示逐条执行，每一步沿用相同的 `--config`、`--target` 和 `--input`。

~~~powershell
$plan = Read-Host '粘贴本次计划摘要'

# 可选。只读比较报告中标记为可对比的第 3 项
java -jar .\pack-publisher.jar sync --plan $plan --detail 3

# 以下两条只选一条。没有分歧时直接确认
java -jar .\pack-publisher.jar sync --apply --plan $plan

# 有分歧时填入实际编号。示例保留第 2 项本地版本，采用第 3 项团队版本
java -jar .\pack-publisher.jar sync --apply --plan $plan --resolve "2=local,3=remote"
~~~

如果期间有变动，重新执行 `sync` 查看最新编号。需要恢复时，运行 `java -jar .\pack-publisher.jar sync --restore (Read-Host '粘贴备份编号')`。更多示例见 `docs commands/sync`。

### 用命令行导入

按提示输入交接口令。默认输出目录 `project` 必须尚不存在。

```powershell
java -jar .\pack-publisher.jar handoff import
if ($LASTEXITCODE -ne 0) { throw '项目导入失败' }
Set-Location .\project
java -jar .\pack-publisher.jar config validate
```

进入新项目后，编辑 `client/` 和 `publisher.toml`，直接转到[日常发布](#日常发布)。无需运行 `init`、`keygen` 或设置私钥路径。项目保留原订阅的本机历史，接手前请确认原负责人没有在导出后再次发布。使用本地存储时，导入后的存储根为项目内的 `staging/`，不含原站点内容。使用 COS 临时凭据时，过期后需要更新。若使用 CurseForge，请另行提供配置引用的 API Key。

**项目内的 `secrets/` 含明文签名私钥和存储配置。** 保护整个项目及交接包，远离仓库、游戏输入、公开存储和同步盘。删除 ZIP 或撤销存储权限无法撤销已复制的签名私钥。导出和更多选项见[项目交接](README.md#交接发布项目)。

### 首次准备

将收到的可信 JAR 重命名为 `pack-publisher.jar`，放在工作目录中。

在工作目录打开 PowerShell，运行 `java -jar .\pack-publisher.jar --version`。能看到版本号就可以继续。

直接运行 `java -jar .\pack-publisher.jar` 查看中文帮助，运行 `java -jar .\pack-publisher.jar docs index` 查看文档索引。GBK 和 UTF-8 终端通常无需设置。若窗口的输入和输出编码不同，Java 17 或 21 可能误用输入编码。此时可在当前窗口执行 `[Console]::InputEncoding = [Console]::OutputEncoding` 后重试。

**接手已有整合包时**，沿用团队的 `publisher.toml` 和对应的 `.publisher` 工作目录。后者保存发布历史、已采用版本和备份。更新工具只需替换 JAR。若已有线上版本，请先[同步团队版本](#同步团队版本)。

**新建项目时**，运行 `java -jar .\pack-publisher.jar init` 生成配置模板。模板默认写入本地目录。使用腾讯云 COS 时，运行 `java -jar .\pack-publisher.jar docs storage/cos`，按当前版本的示例添加存储连接和目标。

| 人工确认项 | 需要准备的内容 |
| --- | --- |
| 整合包 | 填写包 ID、展示版本、Minecraft 和加载器版本。`input.root` 指向包含 `mods` 的实例目录，`include` 只保留实际存在且允许分发的目录。替换模板中的示例 Mod ID 和文件规则。 |
| 签名 | `signing.trusted_public_keys` 指向团队认可的公钥。签名机上的 `PACK_PRIVATE_KEY_PATH` 填写配套私钥的**文件路径**。已有项目不要重新生成密钥。 |
| 发布目标 | 核对目标名、地域、桶名和对象前缀。`public_url` 填玩家实际访问的 HTTPS 订阅目录，保留末尾的 `/`。要验证玩家可访问性，设置 `verification = "public"`。 |
| 访问凭据 | COS 可选环境变量 `COS_SECRET_ID`、`COS_SECRET_KEY`，或直接在连接的 `credentials` 表填写 `secret_id`、`secret_key`。临时凭据还需同一来源的令牌。使用 CurseForge 时准备 `CURSEFORGE_API_KEY`。 |

直接填写 COS 凭据时，建议把连接放在本机受保护的 `storage.toml`，在主配置的 `[publish]` 下添加 `storage_config = "storage.toml"`。临时凭据填写 `session_token`。选择环境变量方式时对应字段为 `session_token_env`。两种方式不能在同一连接中混用。

签名私钥内容不能写入配置。含明文凭据的文件不要提交或随工具分发。工作目录应与游戏实例分开，同一目标一次只由一人发布。

### 日常发布

先[同步团队版本](#同步团队版本)，再修改待分发文件和展示版本。把下面的 `dev` 换成配置中实际的目标名，例如 `[targets.dev]` 对应 `dev`。逐条执行，任一步失败就停下。

```powershell
$target = 'dev'
java -jar .\pack-publisher.jar config validate --target $target
java -jar .\pack-publisher.jar build --target $target
java -jar .\pack-publisher.jar publish --target $target --dry-run
```

`build` 默认会查询外部平台并在本地生成签名产物。预演会读取目标存储，不写入。**发布前核对目标、序号、回退自托管的文件及预计上传量。** 若上传量突然增加，先检查平台查询是否失败，并确认这些文件允许公开分发。

获得该目标的发布授权后，在同一窗口单独执行：

```powershell
java -jar .\pack-publisher.jar publish --target $target
```

看到 **`PUBLISHED`** 表示公开复验通过。`STORED` 只确认存储端写入成功。若退出码为 10，保留原产物，检查公开地址和缓存后重试同一条发布命令。其他中断先查 `java -jar .\pack-publisher.jar docs recovery`。

如果需要逐一下载并检查包括 Modrinth 等外部来源在内的文件，可以在发布后执行下列只读命令。将端口换成本机 HTTP 代理的实际端口，直连时省略代理选项。

```powershell
java -jar .\pack-publisher.jar verify --target $target --remote --read-timeout-seconds 300 --proxy http://127.0.0.1:10809 --json
```

出现错误时查看 `errors[0].path` 和 `errors[0].reason`。更多参数见 `docs commands/verify`。

## 二、交给 Agent 操作

先由负责人准备好工作目录、凭据和授权范围。将下面这段复制给 Agent，补齐方括号内容。具体步骤由 Agent 从手头的 JAR 读取。

> 工作目录为 [路径]，JAR 为 [文件名]，目标为 [目标名]。本次任务是 [任务]，允许的操作为 [例如允许联网查询、签名构建和发布预演]。
>
> 先用这个 JAR 执行 `--version` 和 `docs agent-guide`，再按需查阅 `docs` 中的相关主题及命令帮助。以该版本的内置文档为准。不要输出密钥或凭据。
>
> 发布前汇报目标、版本、序号、回退文件、预计上传量和异常。没有针对该目标的明确写入授权时，最多执行到预演。完成后说明实际结果和未验证项。
