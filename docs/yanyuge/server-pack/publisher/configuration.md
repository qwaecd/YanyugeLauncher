# 配置、输入与工作目录

[发布工具索引](../publisher-cli.md) · [扫描](scanning.md) · [存储](storage.md)

## 项目配置（Q3–Q5、Q13–Q15）

每个整合包一份 `publisher.toml`。默认在当前工作目录查找，也可用 `--config` 指定。`init` 生成带说明的模板。相对路径以声明它的配置文件所在目录为基准。输入是普通游戏运行目录，无需 Minecraft 本体、启动器实例描述或特定启动器。运维提供明确的包含范围。

使用 `config_version = 1`。未知字段、必填项缺失、类型错误和规则冲突均报错，尽量一次列全，附字段路径及可用行列号。禁止静默迁移或改写已有配置。显式 CLI 参数优先于项目配置，再使用默认值。可覆盖输入、输出、展示版本、更新说明文件和目标。不能覆盖构建时间或关闭路径保护、签名验证。环境变量只按配置引用提供凭据或密钥文件路径。

存储定义可内联，也可以由 `publish.storage_config` 引用共享 `storage.toml`。两处同名存储定义冲突时报错。目标名、存储连接名、存储前缀、公开地址分开。多个项目可共用连接。构建不访问存储，发布无需读取私钥。

COS 连接可[直接填写凭据或引用环境变量](storage.md#cos-凭据来源)。配置解析完成后，凭据单独保存在进程内，配置树只保留字段名和 `***`。扫描、构建及配置展示均使用脱敏后的配置树。COS 凭据环境变量仅在打开选中连接或[导出该目标的交接包](manifest-signing.md#交接发布项目)时读取。主配置和共享文件均受扫描保护，不能指定为 `pack.changelog_file` 或 `--changelog-file`。

P1 的 `config validate`、`config show` 子命令后可用 `--input`、`--output`、`--version`、`--changelog-file`、`--target` 临时覆盖。展示路径以项目配置目录为基准，共享连接的相对 root 按声明文件换算。凭据引用、私钥路径、绝对路径和更新说明正文会遮盖。启用 CurseForge 且未配置 API Key 环境变量名时给出警告，`--strict` 下失败。不读取变量值，不检查文件存在性（配置文件本身除外）、实际目录隔离、链接或存储可达性。

P4 来源检查方式和缓存有效期字段见[来源规则](sources.md)。`config validate` 与 `config show` 保持只读，实际的来源查询发生在 scan 或 build。

## 远程校验时限

可选 `[verify]` 用于 `verify --remote`、`publish` 公开复验及 `status` 的公开元数据查询。所有值为 1 到 2147483647 之间的整数秒，命令行覆盖优先。无需升级配置格式，上传 SDK 仍使用 `[upload]` 的独立参数。

| TOML 字段 | 临时覆盖 | 默认秒数 | 范围 |
| --- | --- | --- | --- |
| `connect_timeout_seconds` | `--connect-timeout-seconds` | 8 | 建立新连接 |
| `request_timeout_seconds` | `--request-timeout-seconds` | 30 | 从请求开始到收到响应头，包含连接时间 |
| `read_timeout_seconds` | `--read-timeout-seconds` | 60 | 收到响应头后读取单个完整响应体，持续收到数据不会续期 |

这些参数也可用于 `config validate` 和 `config show`。例如大文件在收到 HTTP 200 后仍触发读取超时，可将 `verify.read_timeout_seconds` 提高至 300。[命令示例](commands.md#网络参数与诊断)展示了临时覆盖及代理用法。

## 字段组合示意

以下为 P1 模板示例，文件和环境变量名称仅为占位。[实际模板](../../../../tools/pack-publisher/publisher-cli/src/main/resources/publisher.toml)由 init 创建。运行 `docs config-schema --json` 查看字段、默认值及条件说明。根字段 `development` 默认 false，设为 true 才允许带端口的开发回环 HTTP 地址。也可把示例中的 `[storage.local]` 移到共享文件，在 `[publish]` 下指定 `storage_config = "../storage.toml"`。

~~~toml
config_version = 1

[pack]
id = "example"
name = "示例整合包"
version = "1.0.0"
revision = "auto"

[game]
minecraft = "1.21.1"
loader = "neoforge"
loader_version = "21.1.233"

[input]
root = "./client"
include = ["mods", "config", "kubejs"]
exclude = ["mods/*.disabled", "**/*.bak"]

[mods]
directories = ["mods"]
default_required = true
optional = ["example_optional"]
required = []

[[rules]]
match = "config/example.toml"
policy = "managed"

[sources]
providers = ["modrinth", "curseforge"]
strategy = "all"
force_local = ["mods/internal/**"]

[sources.modrinth]
enabled = true

[sources.curseforge]
enabled = true
api_key_env = "CURSEFORGE_API_KEY"

[output]
directory = "./dist"

[signing]
private_key_env = "PACK_PRIVATE_KEY_PATH"
trusted_public_keys = ["./keys/public-key.pem"]

[publish]
target = "staging"

[targets.staging]
storage = "local"
prefix = "main/"
public_url = "https://packs.example.com/main/"
verification = "storage"

[storage.local]
type = "local"
root = "./staging"
~~~

## 目录隔离（Q16、Q116）

目录均可配置。输入只读，发布工具私有数据属于运维项目，不写入 HMCL 或玩家数据目录。以目标名隔离构建，以完整公开 URL 隔离订阅历史。目标名称不得使路径越出输出根。

~~~text
项目/
  publisher.toml
  client/                       只读运行目录
  dist/
    staging/                    单个目标可独立迁移
      manifest.json
      manifest.json.sig
      files/sha256/
    production/                 独立清单、签名和文件
  .publisher/
    cache/                      可再生
    history/                    长期保存
    transactions/               未完成发布的恢复依据
    temp/                       临时构建
    logs/
    reports/
~~~

仅单个目标的清单、签名及清单引用的对象可上传。不得把整个项目、工作目录或密钥作为发布源。输出替换规则见[构建](manifest-signing.md)，日志生命周期见[命令](commands.md)。
