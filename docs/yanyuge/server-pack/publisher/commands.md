# CLI、Agent 文档与诊断

[发布工具索引](../publisher-cli.md) · [配置](configuration.md) · [发布恢复](publishing.md)

## 命令契约（Q18–Q21、Q53、Q65、Q88、Q100）

P2 已实现离线 `scan`，支持 `--config`、`--input`、`--offline`、`--no-external`、`--details` 和公共选项。P4 已增加平台查询及 `--refresh`，默认允许联网，离线检查须显式指定。退出码 4 表示扫描失败，12 表示工作目录已占用。失败时若已生成报告，仍返回 data.report。内置 `docs commands/scan` 提供示例。

P1 已实现根帮助和版本、`init`、`config validate`、`config show` 及 `docs`。内置主题包括 `agent-guide`、`commands/init`、`commands/config`、`config-schema` 和 `json`。配置命令使用退出码 0–3，JSON 的 status 为 SUCCESS 或 FAILED。build 复用已签名内容时返回 NO_CHANGES，success 为 true，退出码为 0。完整离线指南见 `docs agent-guide`。

P3、P4 已实现 `keygen --output <目录>` 和 `build`，详见 `docs commands/keygen` 和 `docs commands/build`。构建支持输入、输出、版本、说明文件、目标覆盖及扫描来源选项、`--fast`、`--details`。5 表示构建失败，6 表示密钥或完整性错误。

P5 已实现 `build --allow-unchanged`、`verify [--remote]` 和 `diff`。两个只读命令支持 `--config`、`--target`、`--output` 及公共选项。校验沿用项目配置，可以省略私钥字段，不访问输入目录或平台凭据。退出码 7 表示版本或身份冲突，8 表示远端访问失败，11 表示有待处理事务。命令帮助见 `docs commands/verify` 和 `docs commands/diff`。

P6–P8 支持 `inspect <目录> [--public-key <文件> --public-url <目录地址>]`，两项验签参数必须同时出现或同时省略。publish、status 与 verify 共用目标和输出覆盖参数，要求本地候选及可信公钥。status 成功表示查询完成，需单独检查 storageState、publicState、pendingTransaction。publish --dry-run 只读，正式发布返回 STORED 或 PUBLISHED。退出 10 时保留 data 和 publicPending。

以下是 `java -jar pack-publisher-0.3.0.jar <命令>` 接口。无参数显示中文帮助，支持根及子命令 `--help`、根 `--version`。仅显式运行 `web` 才会启动浏览器，项目交接可提示输入口令。参数缺失或歧义明确失败。每项外部写入须由对应操作显式触发。

| 命令 | 行为与边界 |
|---|---|
| `web [--no-open] [--config <文件>] [--input <交接包>] [--output <新目录>] [--target <目标>] [--instance <实例或游戏目录>] [--proxy <地址>]` | [本机交互界面](webui.md)，监听回环随机端口。`--no-open` 不自动打开浏览器。`--input` 与 `--output` 仅用于交接。`--instance` 预选查找范围，仍需在网页确认。拒绝 `--json`、`--strict` 与 `--quiet`。正常关闭返回 0，启动失败返回 1，任务结果在页面内显示 |
| `instance [--target <目标>] [--input <实例目录> 或 --unbind]` | [本机组包实例](sync.md#测试组包实例)。默认查看。`--input` 校验并绑定，`--unbind` 恢复项目原输入。JSON 返回 `bound`，识别出实例时另有 `name`、`version`、文本 `revision`。实例冲突退出 7，原因码以 `SYNC_INSTANCE_` 开头 |
| `init` | 生成 `publisher.toml` 项目模板 |
| `config validate` | 只检查语法、字段、类型及规则冲突 |
| `config show` | 显示合并默认值和参数后的脱敏配置。两个 config 命令均不联网、不验证真实凭据、不改配置，无 set/delete |
| `sync [--target <目标>] [--input <目录>]` | [比较本机和团队版本](sync.md)。默认只读。`--plan <摘要> --detail <编号>` 按需对比配置。`--apply --plan <摘要> [--resolve "1=local,3=remote"]` 备份后更新本机。`--restore <备份编号>` 离线撤销或恢复，不能与应用或对比混用 |
| `scan [--target <目标>]` | 扫描、分类、查询来源，输出候选表和排除原因。组包实例要用目标公钥验签，无需私钥 |
| `build` | [构建并签名](manifest-signing.md)，可用 `--target`、`--input`、`--version`、`--changelog-file`、`--fast`、`--allow-unchanged`。扫描及构建的来源开关见[来源规则](sources.md) |
| `inspect <目录>` | 无需项目即可离线查看清单结构、身份、版本、游戏组件、文件与 Mod 分类、体积、来源及签名状态。默认标明未验证，给定可信公钥和公开目录时可验签。未验证内容不进入可信历史 |
| `verify` | 从磁盘独立复验签名、清单及文件，报告未验范围。`--remote` 可核对线上内容 |
| `diff` | 离线对比当前构建与已同步或已发布的可信清单，列出版本、序号、增删改、策略与来源变化、预计新增托管体积，不改配置 |
| `publish` | 仅发布已有产物或恢复同一事务。`--target` 选目标，`--dry-run` 只读预演。两者均核对新候选基于的清单与目标当前签名清单 |
| `status` | 只读检查目标、版本差异、可访问性和未完成事务 |
| `keygen --output <目录>` | 显式生成独立签名密钥，见[密钥要求](manifest-signing.md) |
| `handoff export [--target <目标>] --output <文件.zip>` | 读取项目并导出一个目标，省略目标时使用 `publish.target`。接受 `--config`，输出文件必须不存在 |
| `handoff import [--input <文件.zip>] [--output <新目录>] [--fingerprint <SHA-256>]` | 默认从 `project.zip` 恢复到 `./project`，也可直接读取完整交接包。拒绝覆盖目录。可选核对签名公钥指纹。见[交接约定](manifest-signing.md#交接发布项目) |
| `docs` | 离线查看内置中文文档，不要求配置或网络 |

`sync --json` 在 `data.state` 区分 `EMPTY`、`UNTRACKED`、`CURRENT`、`UPDATE`、`DETAIL`、`SYNCED`、`RECOVERY` 和 `RESTORED`。检查结果包含 `plan`、`entries` 和 `conflicts` 时，按 `entries[].index` 逐项指定 `CONFLICT` 的处理。`baseRevision` 和 `remoteRevision` 使用十进制字符串。`--proxy` 作用于 COS 与外部模组下载，三个验证超时参数作用于外部下载。`SYNC_REQUIRED`、`SYNC_CHANGED`、`SYNC_CONFLICT`、`SYNC_RECOVERY` 和路径冲突使用退出码 7。详细示例见 `docs commands/sync`、`docs json`。

两条交接命令均离线运行。显式 `--password-env <变量名>` 指定口令来源，`--prompt` 强制隐藏输入，与 `--json` 和 `--password-env` 互斥。两项均省略时优先读取 `PACK_HANDOFF_PASSWORD`，未设置且处于非 JSON 交互终端时才提示输入。口令至少 16 个字符，不能全为空白。

交接成功的 `data` 含 `target`、签名公钥 `fingerprint`、本机历史最高已用序号 `revision`（无历史为 0）和候选输入数 `fileCount`。导出另返回完整 ZIP 的 `archiveSha256`。参数或口令输入错误退出 2，配置错误 3，扫描失败 4，交接校验或文件读写失败 6，版本冲突 7，COS 凭据缺失 9，未完成事务 11，工作目录占用 12。

## 网络参数与诊断

```powershell
java -jar $jar verify --target dev --remote --proxy http://127.0.0.1:10809 --connect-timeout-seconds 20 --request-timeout-seconds 120 --read-timeout-seconds 300 --json
```

`--proxy http://主机:端口` 可放在根命令或对应子命令后，不能重复。按需传给 `scan` 和 `build` 的平台匹配与探测、`verify --remote` 的所有公开请求、`publish` 和 `status` 的 COS SDK 及公开请求。仅支持无认证 HTTP 代理，禁止用户信息、额外路径、查询和片段。不写入配置、报告或全局 JVM 属性。未设置时沿用客户端默认行为，离线扫描和构建仍不联网。本地 `verify` 不接受网络选项。

[三个时限](configuration.md#远程校验时限)分开配置。远程复验在第一个失败文件处停止，保留原退出码。终端和 `errors[].message` 给出相对路径和具体说明，`errors[].path`、`errors[].reason` 便于自动化处理。

| 退出码 | 原因 | 处理 |
| --- | --- | --- |
| 8 | `CONNECT_TIMEOUT`、`REQUEST_TIMEOUT`、`READ_TIMEOUT` | 分别核对连接、等待响应头、读取完整响应体的时限 |
| 8 | `CONNECT_FAILED`、`DNS_ERROR`、`TLS_ERROR`、`REQUEST_FAILED`、`READ_FAILED` | 检查代理端口、域名解析、证书和网络中断情况 |
| 8 | `HTTP_ERROR` | 按消息里的实际 HTTP 状态码检查地址、权限或重定向 |
| 6 | `SIZE_MISMATCH`、`SHA256_MISMATCH` | 对照已验签清单检查对象是否缺失字节、过长或内容损坏 |

`publish` 公开复验重试耗尽时仍保留 STORED 和退出码 10，`status` 仍按 `publicState` 区分不可访问和未通过验证。两者在 `data.publicError` 中暴露同一组脱敏字段。状态查询收到无法验签或解析的公开元数据时使用 `INVALID_METADATA`。

## 输出与错误（Q89–Q94）

简体中文提示、帮助与说明，英文命令、参数、配置键、错误码及 JSON 字段。MVP 不引入多语言框架。正常结果和帮助写 stdout，进度、警告、诊断及调试日志写 stderr。`--quiet` 隐藏普通进度，`--verbose` 展示文件过程，`--debug` 仅增加脱敏诊断，`--no-color` 关闭颜色。重定向时自动禁用颜色与动态进度。

stdout 和 stderr 共用本次命令的编码。直接查看帮助、`docs` 和普通结果时使用 Java 检测到的控制台字符集。没有控制台（例如标准输出接到管道或文件）或指定 `--json` 时，两路均使用 UTF-8，参数解析失败也遵循此规则。配置文件、内置文档和报告仍使用 UTF-8。PowerShell 输入和输出编码不一致时见[团队上手指南](../../../../tools/pack-publisher/QUICKSTART.md#首次准备)。

所有业务命令支持 `--json`，stdout 仅一个 JSON 文档。外层 `schemaVersion` 从 1 开始，与配置和清单独立演进。统一返回 `command`、`success`、`status`、`exitCode`、`durationMs`、命令专有 `data`（失败可为 null）、`warnings` 和 `errors`。错误包含稳定英文 `code`、中文 `message`、布尔 `retryable`，如 `REMOTE_REVISION_CONFLICT`。参数或配置解析失败也尽量使用相同结构。

| 退出码 | 类别 | 退出码 | 类别 |
|---|---|---|---|
| 0 | 成功、无变化、已发布 | 1 | 意外内部异常 |
| 2 | 命令参数 | 3 | 配置 |
| 4 | 输入或扫描 | 5 | 构建 |
| 6 | 签名、验签或完整性 | 7 | 版本或发布冲突 |
| 8 | 网络或存储访问 | 9 | 认证或权限 |
| 10 | 写入完成，必要复验未通过 | 11 | 需处理未完成事务 |
| 12 | 工作目录占用 | 130 | 可正常响应的用户中断 |

默认业务警告不改变成功退出码。`--strict` 将可升级的业务警告视为失败，适用于未知 JAR、缺平台配置、平台回退、未发现的可选 ID、重复 ID、过期缓存等。尽量汇总独立的配置、路径、文件读取错误。元数据失败和平台异常按文件降级。验签失败及版本冲突立即停止相关操作，认证失败停止相关上传，重试耗尽不提交清单。

## 报告与隐私（Q95–Q97）

`scan`、`build` 生成逐文件 JSON 报告。记录相对路径、类型、大小、SHA-256、ID、必需属性、策略、平台结果和缓存命中、托管或排除原因、警告、阻塞项、数量和字节汇总。控制台默认汇总，JSON 默认给摘要和报告位置，`--details` 展开完整记录。

私有工作目录下 `logs/` 默认按日保存 14 天，`reports/` 中扫描及构建报告各保留最近 30 次，发布报告长期保留，成功历史永久保存，未完成事务保留至恢复。只清理能确认归属的运行日志及临时报告。帮助、文档、纯只读检查默认不创建工作目录或持久化日志。

所有输出、异常堆栈及 SDK 诊断均脱敏，包括调试模式。不得泄露私钥、COS SecretId/SecretKey/Session Token、平台 API Key、Authorization、私有 URL 参数、账号或玩家数据。优先项目相对路径，避免不必要的本机绝对路径。

## JAR 内文档（Q18–Q20、Q98–Q99）

根帮助明确指向 `docs agent-guide`。`docs` 列目录，`docs <主题>` 按主题读取，`docs commands/build` 查单命令，`docs --all` 输出全部。随版本打包中文 Markdown，覆盖索引、快速开始、Agent 指南、配置、筛选、Mod、外部来源、签名、本地与 COS、发布、恢复、JSON、错误码及各命令。

Agent 指南从检查版本与配置开始，说明扫描阻塞项、构建、校验、差异预览、检查已有授权、单独发布及复验的步骤，逐项写明参数、示例、前置条件、副作用、成功判据及错误恢复。文档不授予生产操作权限。

`docs config-schema --json` 提供 `configVersion` 和字段列表，每项含 `path`、`type`、`required`、适用的 `default` 及中文 `description`。尽量与解析器、`init` 模板共用字段定义。
