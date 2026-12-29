# pack-publisher

独立的 Minecraft 整合包发布工具，首期面向 Yanyuge Server Pack v1。支持配置、扫描、平台匹配、签名构建、版本差异、独立复验、本地与 COS 增量发布。只有显式执行 `publish` 或在网页预演并确认发布才会写入目标。

## 使用本机界面

使用开发版启动器的团队可[绑定测试组包实例](QUICKSTART.md#使用测试实例组包)。浏览器和 CLI 共用本机绑定、工作版本和备份。测试玩家只需启动器和公开订阅信息。

成员只需 Java 17 和浏览器。确认收到的工具和项目可信后，在工作目录中运行。随交接包提供的 JAR 名为 `pack-publisher.jar`，自行构建时请使用实际文件名。

```powershell
java -jar .\pack-publisher.jar web
```

支持已有项目或新交接包。可在网页选择打包范围、调整模组安装方式、填写版本说明、构建签名包和检查差异。预演后须单独确认发布。失败后保留原项目，读取原签名包并查看状态。操作方法见[团队上手指南](QUICKSTART.md)，完整参数见 `docs commands/web`。配对码仅限本人使用，完成后在页面退出。

## 多名成员轮流发布

所有发布人都应使用 0.3.0 或更高版本，并确认指向同一个存储位置和订阅地址。打开项目时网页会只读核对团队版本。先点「查看变更」，仅对有分歧的内容作选择，再点「备份并同步」。也可以从命令行执行 `sync`，按输出的计划编号处理。同步只更改本机的整合包工作文件，正式发布仍需重新打包并执行 `publish`。

预演和发布都会检查签名包所基于的版本。手工提高序号不能跳过检查。旧项目没有工作基线时先同步一次。工具支持成员轮流接手，发布期间请确保只有一个人操作目标。见[操作示例](QUICKSTART.md#同步团队版本)和[同步规则与恢复](../../docs/yanyuge/server-pack/publisher/sync.md)。

## 构建和测试

在本目录使用 JDK 17、Node.js 22.18+（22.x）或 24.12+ 和 npm。首次构建需要下载 Gradle 9.9.3、插件、Maven 和 npm 依赖。独立构建根据 `webui/package-lock.json` 执行 `npm ci`，检查 TypeScript 后用 Vite 生成静态资源。`check` 同时执行 Java 与前端测试。测试使用临时项目和本机回环服务，无需 HMCL、游戏实例、外网或真实凭据。

```powershell
.\gradlew.bat clean build
$jar = (Resolve-Path build/libs/pack-publisher-0.3.0.jar).Path
java -jar $jar --version
java -jar $jar docs agent-guide
java -jar $jar docs config-schema --json
```

仅分发上述单个 JAR，模块 JAR 为中间产物。版本由 `gradle.properties` 管理。

## 准备项目

在已有的运维项目目录中运行。已有配置时跳过 `init`，它不会覆盖文件。

```powershell
java -jar $jar init
java -jar $jar config validate --json
java -jar $jar config show --target staging
```

替换模板中的示例值。默认读取当前目录的 `publisher.toml`，可用 `--config <文件>` 指定。两个配置命令只读，均不读取环境凭据、游戏或密钥文件。成功退出码为 0，内部错误为 1，参数错误为 2，配置错误为 3。诊断写入标准错误。

## COS 凭据

在 `publisher.toml` 的 `[publish]` 表中设置 `storage_config = "storage.toml"`，并让目标的 `storage` 指向连接名，例如 `"cloud"`。以下连接可放在本机独立的 `storage.toml` 中，也可以直接放在主配置中。只声明一次。

```toml
[storage.cloud]
type = "cos"
region = "ap-shanghai"
bucket = "example-1234567890"

[storage.cloud.credentials]
secret_id = "<SecretId>"
secret_key = "<SecretKey>"
# 临时凭据需要下一项
# session_token = "<SessionToken>"
```

如需沿用环境变量，将上面的 `credentials` 表完整替换为以下内容。

```toml
[storage.cloud.credentials]
secret_id_env = "COS_SECRET_ID"
secret_key_env = "COS_SECRET_KEY"
# session_token_env = "COS_SESSION_TOKEN"
```

每个连接独立选择一种方式。同一连接内 ID、密钥和可选的临时令牌必须同源，字段缺失或为空时不会从另一组补齐。长期凭据省略令牌字段。`config validate` 只校验配置，`config show` 将凭据值和环境变量名全部显示为 `***`。只有打开 COS 连接或导出该目标的交接包时才读取凭据环境变量。

**直接填写会在磁盘上保存明文凭据。** 请限制文件访问权限，避免将其放入仓库、游戏输入或分发包。目标、前缀和上传参数仍在主配置中，完整示例见 `java -jar $jar docs storage/cos`。

## 离线扫描

准备好配置中列出的每个输入路径后运行：

```powershell
java -jar $jar scan --offline --json
java -jar $jar scan --input ./client --no-external --details
```

扫描只读输入，在项目的 `.publisher/reports/` 保存完整报告，`.publisher/logs/` 记录每日摘要。输入与工作目录须分离。默认允许查询平台。`--offline` 可复用已有来源缓存，`--no-external` 完全自托管。检查降级的 JAR、排除原因和分发许可。退出码 4 表示扫描阻塞，12 表示工作目录被占用。详见 `docs commands/scan`。

## 交接发布项目

仅向获准签名和发布的成员交接。只负责上传或验签的同事使用已签名产物和独立可信公钥即可。

在签名机的项目目录中，用可执行发行 JAR 导出一个目标。省略 `--target` 时使用 `publish.target`。将示例改为实际目标和仓库外的私有输出路径。

```powershell
java -jar $jar handoff export --target production --output .\team.zip
if ($LASTEXITCODE -ne 0) { throw '项目导出失败' }
Get-FileHash -LiteralPath .\team.zip -Algorithm SHA256
```

默认从 `PACK_HANDOFF_PASSWORD` 取口令。没有设置时，交互终端隐藏输入并要求确认两次。口令至少 16 个字符，不能全为空白，建议由密码管理器生成。用 `--prompt` 强制终端输入，或用 `--password-env <变量名>` 指定口令变量。`--prompt` 与 `--json`、`--password-env` 互斥。

`team.zip` 内有可直接解压的 `pack-publisher.jar`、使用说明和加密的 `project.zip`。导出会保留符合扫描规则的输入原件、所选目标的配置及订阅历史、整合包私钥和可信公钥。**COS 目标还会导出实际凭据，即使原配置只引用了环境变量。** 导出前确认接收人可以使用这些权限并复核文件分发许可。存在相关未完成事务时，先按 `docs recovery` 恢复。

将完整 ZIP 与口令分开传递。接收人先通过独立可信渠道核对整个 ZIP 的 SHA-256，再解压外层并按[团队上手指南](QUICKSTART.md#接手发布项目)操作。无需源码、Gradle、重新生成密钥或设置私钥路径。具体参数见 `java -jar $jar docs commands/handoff`。

交接不会自动发布。导入的私钥和 COS 凭据是明文文件，请保护整个项目目录。删除 ZIP、修改口令或撤销 COS 凭据都不能收回已有的签名私钥副本。

## 构建候选

仅在隔离测试项目且需要新密钥时执行 `java -jar $jar keygen --output ./keys`。生产签名使用已授权的独立密钥，私钥、项目缓存和报告不得放入仓库或发布物。

下例使用测试项目的 PEM 文件。已设置 `PACK_PRIVATE_KEY_PATH` 的签名机从 `build` 开始执行，保留原来的私钥路径。

```powershell
$env:PACK_PRIVATE_KEY_PATH = (Resolve-Path ./keys/private-key.pem).Path
java -jar $jar build --target staging --no-external --json
java -jar $jar docs commands/build
```

先将示例地址替换为目标实际订阅目录。默认输出 `dist/staging/` 的清单、签名和内容寻址对象。工作区和输出须能同卷原子移动。已识别 Mod 可通过去掉 `--no-external` 使用平台，需复核自托管授权。auto 按完整订阅地址的已用序号递增，无本地历史时从 1 开始。未发布候选可在相同序号重建。业务内容不变时返回 NO_CHANGES 并保留签名字节，显式 `--allow-unchanged` 可生成新候选。

### 更新加载器版本

同一订阅固定 `pack.id`、`game.minecraft` 和 `game.loader`。如果使用 NeoForge、Forge 或 Fabric，可在 `publisher.toml` 的 `[game]` 中修改 `loader_version`，写入已验证的精确版本。其他加载器仍固定版本。发布前请先让玩家升级到支持换版的启动器，旧启动器会拒绝这次更新。

重新构建后运行 `diff`，核对 `previousLoaderVersion` 和 `loaderVersion`。即使只换加载器也需要更高的 `revision`。回退时把 `loader_version` 改回旧值，按新发布处理，保留 `revision = "auto"` 即可。发布工具不会联网检查目标加载器是否可用或兼容。

## 复验和版本差异

```powershell
java -jar $jar verify --target staging --json
java -jar $jar diff --target staging --json
```

两项检查均不写入项目，无需私钥或游戏输入。verify 默认只检查本地产物，显式 `--remote` 还会下载公开元数据及各文件来源。diff 对比最后可信历史，新增托管体积按摘要去重。baseline 为 NONE 表示没有符合条件的本地历史，无法据此判断线上是否已有发布。inspect dist/staging 可在没有项目时离线预览，默认不验证签名。

## 远程校验与代理

对已发布的候选运行完整检查，按实际目标名和本机端口修改命令。无需代理时省略 `--proxy`。

```powershell
java -jar $jar verify --target staging --remote --proxy http://127.0.0.1:10809 --connect-timeout-seconds 20 --request-timeout-seconds 120 --read-timeout-seconds 300 --json
```

可将经常使用的秒数写入 `publisher.toml`。命令行优先，省略整张表时使用下列默认值。

```toml
[verify]
connect_timeout_seconds = 8
request_timeout_seconds = 30
read_timeout_seconds = 60
```

每项为正整数秒。等待响应头的时限包含建立连接的时间。读取时限从收到响应头开始，限制单个文件的完整读取时间，持续收到数据也不会重新计时。慢速大文件可先调高 `read_timeout_seconds`。这些设置也用于 `publish` 的公开复验和 `status` 的公开查询，COS 上传的超时参数仍在 `[upload]`。

`scan`、`build`、`verify --remote`、`publish` 和 `status` 接受单次有效的 `--proxy http://主机:端口`。按命令作用于平台、COS 和公开下载。代理地址不能带账号、密码、路径、查询参数或片段。HTTPS 目标仍校验证书，离线命令仍不联网。

先看 `errors[0].path` 和 `reason`。例如 `READ_TIMEOUT` 表示响应体读取超时，`HTTP_ERROR` 的消息含状态码。长度或 SHA-256 不符仍以退出码 6 失败，网络失败为 8。发布或状态查询的公开校验问题见 `data.publicError`。排除网络问题后可以直接对原候选重新校验。

## 发布与恢复

确认可读取目标后运行预演。正式发布前检查分发授权、存储路径和签名绑定的公开地址。不同机器向同一目标操作时须协调为单发布者。

~~~powershell
java -jar $jar publish --target staging --dry-run --json
# 仅在获得该目标写入授权后执行下一条
java -jar $jar publish --target staging --json
java -jar $jar status --target staging --json
~~~

模板使用本地 staging/main 和存储复验。STORED 已占用序号，PUBLISHED 表示公开复验通过。退出 10 请检查公开访问并重试原产物。事务中断保留 .publisher 和原候选，按 docs recovery 核对后重试。详见 docs storage/cos、docs publishing。

默认测试使用合成数据。仅在获准向独立开发桶写入时设置 PUBLISHER_TEST_BUCKET、PUBLISHER_TEST_REGION、COS_SECRET_ID、COS_SECRET_KEY，可选 COS_SESSION_TOKEN，运行 `.\gradlew.bat :publisher-cli:cosIntegration`。任务在 publisher-integration/ 下随机生成前缀，保留测试对象且不改变权限。
若该前缀允许匿名读取，设置 `PUBLISHER_TEST_PUBLIC=true`，强制验证首次公开发布、幂等重试、第二版从 STORED 升级到 PUBLISHED、status 及 verify --remote。此模式会输出 Public fixture 后跟公开目录和临时验签公钥，供玩家端测试使用。

详见[配置](../../docs/yanyuge/server-pack/publisher/configuration.md)、[命令](../../docs/yanyuge/server-pack/publisher/commands.md)和[实施计划](../../docs/yanyuge/server-pack/publisher/implementation-plan.md)。
