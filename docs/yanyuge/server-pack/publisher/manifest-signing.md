# 构建、版本与签名

[发布工具索引](../publisher-cli.md) · [v1 字段](../manifest-v1.md) · [验签与公开向量](../security.md) · [发布事务](publishing.md)

## 当前实现（P3–P5）

`keygen --output <目录>` 创建 private-key.pem、public-key.pem，公钥文件可用 SPKI PEM、DER 或标准 Base64。build 在工作锁内构建、签名并复验，将清单摘要写入 `.publisher/candidates/<目标>.sha256`。私有临时目录与输出需要支持同卷原子移动。替换前复验旧目录及归属，未知内容、错误签名或对象损坏时停止。报告的 verified 仅指本地快照，不保证外部文件在线可达。

P5 在工作锁内先检查未完成事务，按完整 URL 读取并复验历史。STORED 与 PUBLISHED 均占用序号，BUILT 不占号。auto 在本地历史为空时从 1 开始。更高的显式序号可跳号。无变化优先复用完整候选，其次复用最新已用序号的签名清单并从当前输入恢复对象。恢复已有目录要求归属记录与历史一致，拒绝改写或额外文件。增量构建复用已验证对象前仍比对输入，避免快速模式遗漏本地变化。

`verify` 独立校验本工具 v1 快照，检查签名、严格 JSON、协议字段和路径、身份、序号及自托管对象，默认不请求远端。`verify --remote` 要求公开清单和签名与本地完全一致，再逐个流式下载去重后的 URL，核对长度和 SHA-256，不跟随重定向。不会写入历史。

## 完整构建（Q46–Q47、Q55–Q57、Q59）

`build --target` 在签名前确定最终公开订阅目录。默认目标由 `publish.target` 选择。公开 URL 与存储连接独立，同一 URL 可更换存储。不同 URL 必须分别生成签名产物。构建无需上传凭据，不能写云端。

显式配置 `pack.id`、`name`、`version` 和 `game.minecraft`、`loader`、`loader_version`。不推断实例、不查版本是否已发行。加载器 patch ID 精确匹配 [GameComponentType](../../../../HMCLCore/src/main/java/org/jackhuang/hmcl/game/GameComponentType.java) 的 `legacyfabric`、`fabric`、`forge`、`cleanroom`、`neoforge`、`liteloader`、`quilt`。

同一订阅固定包 ID、Minecraft 版本和加载器类型。仅 `neoforge`、`forge`、`fabric` 允许通过 `game.loader_version` 指定不同的精确版本，升级和回退都要使用更高的 `revision`。先发支持换版的启动器及发布工具，再发布换版清单。旧启动器会拒绝将已有实例更新到不同的加载器版本。

历史可以乱序读取。[SignedManifest.compatible](../../../../tools/pack-publisher/publisher-core/src/main/java/cn/qwaecd/publisher/core/SignedManifest.java) 只比较固定身份，构建、发布和事务恢复另行检查序号。验证本地候选时，项目配置仍须精确匹配候选加载器版本。只修改加载器也会生成新清单，`diff` 的 `metadata` 包含 `game.loader.version`，`previousLoaderVersion` 和 `loaderVersion` 给出基线与目标版本。

1. 在私有临时目录构建本目标的完整快照。`manifest.json` 包含完整文件集合，`manifest.json.sig` 为独立签名。每个自托管文件原样复制到 `files/sha256/<前两位>/<完整小写摘要>`，来源为 `http` 加该相对路径。相同内容去重，可复用已核验的旧对象。所有本版自托管内容随目录交付，即使远端已存在。只有上传是增量的。
2. 按协议显式生成嵌套 `game.loader.type/version`，不反射序列化玩家端展开模型。固定字段顺序，文件按目标路径、ID 稳定排序，来源按配置优先级。紧凑 UTF-8，无 BOM、缩进和末尾换行。省略缺省字段，禁止以 null 代替。清单上限 4 MiB。一次生成原始字节用于签名、落盘和比对。
3. 独立读取落盘文件，先按外部信任配置验签，再检查协议、身份、序号、路径、每个本地对象大小及 SHA-256。验证成功后替换工具管理的 `dist/<目标>/` 并记录候选。失败保留上次成功产物，不覆盖已有内容且无法确认归属的目录。

## 版本决策（Q48–Q51、Q58、Q114–Q115）

`pack.version` 为手动展示文本，可用 `--version` 在构建命令中指定。根命令 `--version` 显示工具版本。`pack.changelog` 和 `changelog_file` 二选一，`--changelog-file` 可覆盖。UTF-8 原文写入，不自动生成、编辑配置或更新日志。

| 条件 | 行为 |
|---|---|
| 比较业务内容 | 比较身份、名称、游戏组件、展示版本、更新说明、文件增删改、必需属性、策略和来源。排除自动序号和构建时间 |
| 无业务变化 | 返回 `NO_CHANGES`，复用经验证的相同候选，不重签。缺少完整产物时使用已验证历史恢复同一内容，无法恢复则提示重新构建。`--allow-unchanged` 可显式生成新版 |
| 产生新清单 | `publishedAt` 强制使用实际构建时 UTC 时间，不接受覆盖。实际写入和公开复验时间另记历史，发布不重写清单 |
| `revision = "auto"` | 全新订阅从 1 开始，按该完整 URL 的已用序号递增。允许显式指定更高整数跳号。历史缺失不能证明远端为空，发布前必须重新检查 |
| 仅有未写入远端清单的候选 | 允许同序号重建替换。存在未完成事务时先恢复，禁止覆盖恢复所需的候选 |
| 开始写入远端元数据、已存储或已发布 | 序号视为已使用。相同序号只允许相同原始清单字节。哪怕仅构建时间变化也不能复用。回退以旧内容和更高序号重新发布 |

## 密钥与信任（Q60–Q64）

- `keygen --output` 使用 JDK Ed25519 独立生成 PEM 密钥对，私钥 PKCS#8，公钥 X.509 SPKI。输出公钥 DER 的标准 Base64 和 SHA-256 指纹。不覆盖、不打印私钥、不自动改配置或在构建时生成。新钥不会自动获得正式客户端信任。
- `signing.private_key_file` 或 `private_key_env` 二选一，后者提供环境变量名，变量值是路径。仅支持未加密 PKCS#8 PEM/DER，兼容[已有运维脚本](../deployment.md)。由受保护环境管理文件权限。禁止通过参数、配置或环境变量直接传私钥内容。生产私钥不进仓库。
- `trusted_public_keys` 显式列出一个或多个外部可信公钥，兼容客户端 SPKI 编码。`build` 必须签名并用可信公钥复验，不匹配失败。`verify`、`publish` 无需私钥，不信任随包自报的公钥。轮换先让客户端兼信新旧钥，旧快照仍需复验。无独立未签名构建或重签命令。
- 签名输入为 ASCII `YanyugeServer/v1`、LF、完整订阅目录原始 ASCII、LF、清单原始字节，直接签名，无预哈希。保留尾斜杠和显式端口。签名是原始 64 字节。遵守[目录语法](../security.md)，正式环境仅 HTTPS。显式 `development = true` 才允许协议规定的 `http://127.0.0.1:端口/路径/`。开发仍须验签，无跳过 TLS 校验选项。

## 签名密钥交接

`key export`、`key import` 仅供受权签名人本地交接，见[命令示例](../../../../tools/pack-publisher/README.md#交接已有签名密钥)或 `docs commands/key`。均不读取发布配置，不联网，不自动更改信任或分发密钥。发布、验签和上传无需交出私钥。

- 两种固定名称分别为 `public.der`、`private.der` 和 `public-key.pem`、`private-key.pem`。原始字节保留，单文件上限 16 KiB，归档上限 64 KiB。导出和导入均以独立测试消息检查 Ed25519 配对。
- ZIP 注释为 `Yanyuge-Pack-Keys/v1`，公钥在前、私钥在后。两个条目都要求 AES-256 加密。逐项校验中央目录、本地头、内容大小和完整性，不解压任意路径。扫描器在摘要缓存前识别该归档标记，重命名仍会触发脱敏阻塞。篡改或重新打包后的内容不保证能被识别。
- `--prompt` 显式启用隐藏输入，导出时确认两次，不可配合 `--json` 或 `--password-env`。非交互从 `PACK_KEY_ARCHIVE_PASSWORD` 或 `--password-env <变量名>` 取值。导入和导出口令至少 4 个字符，不能全为空白。避免在聊天、参数或配置中传递秘密。归档、口令分开交接。
- 建议导入时始终用 `--fingerprint` 传入独立核实的 SPKI SHA-256 十六进制指纹。指纹不符时在写入前失败。导入和 `keygen` 写入明文私钥，POSIX 文件权限为 `0600`，Windows 设置仅文件所有者可访问的 ACL。请预先保护目录。已有密钥或归档均不覆盖。
- 成功的 `data` 仅含 `fingerprint`、`publicKeyFile` 和 `privateKeyFile`。参数或口令输入错误退出 2，归档、文件、密钥或指纹校验失败退出 6。修改传输口令不撤销已复制的私钥。
