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

历史可以乱序读取。[SignedManifest.compatible](../../../../tools/pack-publisher/publisher-core/src/main/java/cn/qwaecd/publisher/core/snapshot/SignedManifest.java) 只比较固定身份，构建、发布和事务恢复另行检查序号。验证本地候选时，项目配置仍须精确匹配候选加载器版本。只修改加载器也会生成新清单，`diff` 的 `metadata` 包含 `game.loader.version`，`previousLoaderVersion` 和 `loaderVersion` 给出基线与目标版本。

1. 在私有临时目录构建本目标的完整快照。`manifest.json` 包含完整文件集合，`manifest.json.sig` 为独立签名。每个自托管文件原样复制到 `files/sha256/<前两位>/<完整小写摘要>`，来源为 `http` 加该相对路径。相同内容去重，可复用已核验的旧对象。所有本版自托管内容随目录交付，即使远端已存在。只有上传是增量的。
2. 按协议显式生成嵌套 `game.loader.type/version`，不反射序列化玩家端展开模型。固定字段顺序，文件按目标路径、ID 稳定排序，来源按配置优先级。紧凑 UTF-8，无 BOM、缩进和末尾换行。省略缺省字段，禁止以 null 代替。清单上限 4 MiB。一次生成原始字节用于签名、落盘和比对。
3. 独立读取落盘文件，先按外部信任配置验签，再检查协议、身份、序号、路径、每个本地对象大小及 SHA-256。验证成功后替换工具管理的 `dist/<目标>/` 并记录候选。失败保留上次成功产物，不覆盖已有内容且无法确认归属的目录。

## 版本决策（Q48–Q51、Q58、Q114–Q115）

`pack.version` 为手动展示文本，可用 `--version` 在构建命令中指定。根命令 `--version` 显示工具版本。`pack.changelog` 和 `changelog_file` 二选一，`--changelog-file` 可覆盖。UTF-8 原文写入，不自动生成、编辑配置或更新日志。

| 条件 | 行为 |
|---|---|
| 比较业务内容 | 比较身份、名称、游戏组件、展示版本、更新说明、文件增删改、必需属性、策略和来源。排除自动序号、构建时间及 `baseManifestSha256`。未发布候选只能在所基于的版本一致时复用 |
| 无业务变化 | 返回 `NO_CHANGES`，复用经验证的相同候选，不重签。缺少完整产物时使用已验证历史恢复同一内容，无法恢复则提示重新构建。`--allow-unchanged` 可显式生成新版 |
| 产生新清单 | `publishedAt` 强制使用实际构建时 UTC 时间，不接受覆盖。实际写入和公开复验时间另记历史，发布不重写清单 |
| `revision = "auto"` | 全新订阅从 1 开始，按该完整 URL 的已用序号递增。允许显式指定更高整数跳号，仍须符合[团队版本检查](sync.md)。已采用的工作版本落后于本机可信历史时先同步 |
| 仅有未写入远端清单的候选 | 允许同序号重建替换。存在未完成事务时先恢复，禁止覆盖恢复所需的候选 |
| 开始写入远端元数据、已存储或已发布 | 序号视为已使用。相同序号只允许相同原始清单字节。哪怕仅构建时间变化也不能复用。回退以旧内容和更高序号重新发布 |

## 密钥与信任（Q60–Q64）

- `keygen --output` 使用 JDK Ed25519 独立生成 PEM 密钥对，私钥 PKCS#8，公钥 X.509 SPKI。输出公钥 DER 的标准 Base64 和 SHA-256 指纹。不覆盖、不打印私钥、不自动改配置或在构建时生成。新钥不会自动获得正式客户端信任。
- `signing.private_key_file` 或 `private_key_env` 二选一，后者提供环境变量名，变量值是路径。仅支持未加密 PKCS#8 PEM/DER，兼容[已有运维脚本](../deployment.md)。由受保护环境管理文件权限。禁止通过参数、配置或环境变量直接传私钥内容。生产私钥不进仓库。
- `trusted_public_keys` 显式列出一个或多个外部可信公钥，兼容客户端 SPKI 编码。`build` 必须签名并用可信公钥复验，不匹配失败。`verify`、`publish` 无需私钥，不信任随包自报的公钥。轮换先让客户端兼信新旧钥，旧快照仍需复验。无独立未签名构建或重签命令。
- 签名输入为 ASCII `YanyugeServer/v1`、LF、完整订阅目录原始 ASCII、LF、清单原始字节，直接签名，无预哈希。保留尾斜杠和显式端口。签名是原始 64 字节。遵守[目录语法](../security.md)，正式环境仅 HTTPS。显式 `development = true` 才允许协议规定的 `http://127.0.0.1:端口/路径/`。开发仍须验签，无跳过 TLS 校验选项。

## 交接发布项目

`handoff export` 和 `handoff import` 仅用于在受保护的签名环境之间交接完整发布权限，不再提供旧版单独的密钥导入导出命令。保留 `keygen` 用于新项目。只验签或上传已有候选时无需私钥。见[操作示例](../../../../tools/pack-publisher/README.md#交接发布项目)、[命令契约](commands.md)及随包 `docs commands/handoff`。

### 导出内容

导出选定一个目标，在工作锁内检查未完成事务、签名密钥、输入和历史。外层 ZIP 含可执行的 `pack-publisher.jar`、`README.md` 和加密的 `project.zip`。后者用一个 AES-256 加密条目保护以下项目内容，使用 `handoff import` 恢复。

| 项目路径 | 恢复内容 |
| --- | --- |
| `publisher.toml` | 仅保留所选目标和关联连接，输入和构建输出改为 `./client`、`./dist`。保留原订阅地址、游戏组件、版本及扫描和来源规则。若引用更新说明文件，复制为 `changelog.txt` |
| `client/` | 按扫描规则选出的可编辑文件，含平台匹配的 Mod 原件和配置要求的目录。导出前复核授权和敏感信息。排除旧产物、缓存、日志和报告 |
| `secrets/private.der`、`secrets/public-0.der` 等 | 与可信公钥之一配对的 Ed25519 私钥和配置中的可信公钥。按项目相对路径引用，接手时无需设置原私钥路径变量 |
| `secrets/storage.toml` | 仅所选连接。COS 凭据按[配置来源](storage.md#cos-凭据来源)取实际值，临时令牌过期后手动更新。CurseForge API Key 不随包交接。`local` 根目录改为项目下 `staging/`，不复制站点 |
| `.publisher/history/` | 仅所选完整订阅地址的历史清单、签名和发布记录。`SYNCED`、`STORED` 和 `PUBLISHED` 都对应已用序号。新本地站点保留序号和比较基线，不沿用原目标已写入站点的标记 |

[归档实现](../../../../tools/pack-publisher/publisher-core/src/main/java/cn/qwaecd/publisher/core/handoff/HandoffArchive.java)使用 `Yanyuge-Pack-Handoff/v1` 标记内外两层 ZIP。`project.bin` 是内层唯一加密条目，依次保存格式标记、文件数及每个文件的项目相对路径、长度和原始字节。导入检查允许的相对路径和重复文件，读取到条目末尾完成认证后再复核配置、密钥和历史。直接导入外层 ZIP 时只取 `project.zip`，不执行其中的 JAR。

交接数据含元数据最多 100,000 个文件，原始文件总量上限 64 GiB，单份非输入文件上限 4 MiB。[已验证的历史材料](../../../../tools/pack-publisher/publisher-core/src/main/java/cn/qwaecd/publisher/core/handoff/HandoffMaterial.java)合计上限 128 MiB。超限时停止，不截断历史或跳过文件。

### 接收与复核

1. 由密码管理器生成长随机口令。归档与口令分开传递。接收人从独立可信渠道取得并核对完整 ZIP 的 SHA-256 后才能解压及运行随包 JAR。可用 `--fingerprint` 额外校验签名公钥 SPKI DER 的 SHA-256 十六进制指纹。交接不改变启动器信任。
2. 导入只创建新项目。私钥和存储配置以明文落盘，POSIX 文件权限为 `0600`，Windows 设置仅文件所有者可访问的 ACL。请预先保护目录。交接包和导入项目均不得进入仓库、玩家整合包、同步盘或公开存储。撤销 COS 凭据、删除 ZIP 或修改口令均不能撤销已恢复的私钥。
3. 交接仅反映导出时的本地状态，不联网、不自动签发新清单或上传。导入后复核实际文件、策略和加载器版本，只有与最新可信历史匹配时才能直接采用该版本。继续编辑前用 [`sync`](sync.md) 核对真实站点。若有未完成事务，先在原工作目录[恢复](publishing.md)。
