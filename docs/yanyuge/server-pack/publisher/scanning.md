# 目录扫描、Mod 识别与文件策略

[发布工具索引](../publisher-cli.md) · [玩家端管理规则](../mod-management.md) · [路径安全](../security.md)

## 已实现范围（P2–P4）

`scan --offline --json` 使用配置文件所在目录解析路径。输入和 `.publisher/` 必须分离。工作锁覆盖扫描与报告写入，私有目录保留最近 30 份扫描报告及 14 天摘要日志。输入无写入。配置中的签名路径仅用于保护，不打开密钥。实际部署仍需核对分发授权和输入目录内容，扫描无法识别所有形式的秘密。

默认 data 返回项目相对报告路径、候选数、候选总字节、Mod 文件数、排除数和阻塞数。加 `--details` 展开 files、warnings、errors。文件状态为 candidate、excluded 或 blocked。已知私有路径以 `<protected>` 显示。平台选择见[来源规则](sources.md)。FORCE_LOCAL 表示跳过来源选择，EXTERNAL 表示命中，FALLBACK 表示回退，DISABLED 表示禁用。只有 build 复制对象。

按下表顺序选择第一个存在的描述文件，单份元数据最多解压 4 MiB，超过上限按无法识别处理。识别结果记录加载器和顶层 ID。核心扫描器按需使用内容摘要索引和元数据缓存。

## 范围与安全（Q22–Q24、Q32、Q122）

1. 输入相对路径直接作为目标路径，不支持重映射。`input.include` 必须明确列出文件或目录，目录递归，缺失路径报错。配置路径统一用 `/`，重复包含去重，忽略空目录，按相对路径稳定排序。隐藏文件同普通文件处理。
2. `input.exclude` 优先于包含，Glob 的 `*` 匹配单层，`**` 跨任意层级。空发布集合阻止构建，即使协议可表示空快照。
3. 按 [PackPaths](../../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/manifest/PackPaths.java) 核对路径。拒绝绝对路径、盘符、逃逸、空段、Windows 非法或保留名、大小写及父子冲突、符号链接和目录连接。检查启用路径与禁用别名冲突。保护 `modpack.cfg` 及可确定的实例元数据。依赖玩家实际实例名的动态检查仍由客户端执行。
4. 保护账号和启动器数据、存档、日志、截图、崩溃报告、备份、地图及玩家标记。保护当前项目和存储配置、签名私钥、工具密钥目录、工作及输出目录、事务、`.git/` 等版本管理元数据。显式包含受保护路径时报错，递归发现时排除并警告，不输出敏感内容。无法确认归属的疑似私钥等敏感文件阻止默认发布。普通规则不能解除保护。

扫描器在使用缓存前检查[项目交接包](manifest-signing.md#交接发布项目)的内外层 ZIP 标记，重命名后仍按 `SENSITIVE <protected>` 阻塞并隐藏文件名。旧密钥包仍会被拦截，不再提供导入。篡改或重新打包可能使标记失效，交接材料始终要放在输入目录之外。

## 识别与权限（Q25–Q30、Q34、Q118）

`mods.directories` 默认仅 `mods`，可指定多个目录。仅在已包含的这些目录及其子目录中识别扩展名忽略大小写的 `.jar`，不扩大输入范围。排除并报告 `.jar.disabled` 等禁用 Mod，不改名、不据此判可选。其他目录的 JAR 作为普通文件处理。

| 加载器 | 读取的 JAR 内元数据 |
|---|---|
| NeoForge | `META-INF/neoforge.mods.toml` |
| Forge | `META-INF/mods.toml` |
| Fabric | `fabric.mod.json` |
| Quilt | `quilt.mod.json` |
| 旧版 Forge | `mcmod.info` |

优先保证 NeoForge、Forge 识别质量。读取元数据，不执行代码或加载类。提取所有真实顶层 Mod ID，名称、版本和加载器等可选信息放报告。嵌套依赖不独立发布。不判断服务端、客户端属性，不做依赖分析或游戏兼容性检查，由运维验证输入。

缺失元数据、解析失败、ZIP 损坏但原始字节可读时均警告并降级为普通 `other / managed`，跳过平台查询，原样自托管。不得附带 `modIds` 或 `required`，此类文件没有玩家端 Mod 权限保护。读取、摘要或复制失败阻止构建。

`mods.default_required` 默认 true，可修改。`optional` 与 `required` 只按真实 ID 匹配，不按文件名、摘要或平台 ID。未发现的配置 ID 警告。一个 JAR 的 ID 去重稳定排序，任一显式声明适用于整个 JAR，无显式声明才取默认值。同一 ID 或同一 JAR 内声明冲突阻止构建。跨 JAR 重复 ID 列出相关文件并警告。可选 Mod 默认安装，可由玩家禁用。

[HMCL ModManager](../../../../HMCLCore/src/main/java/org/jackhuang/hmcl/addon/mod/ModManager.java) 扫描范围取决于加载器。自定义目录或深层路径可能无法获得管理页权限，给出兼容性提示，默认继续构建，不移动文件或修改玩家端。

## 默认映射（Q31）

| 文件 | kind | policy |
|---|---|---|
| 已识别 Mod | mod | managed |
| `config/**` | config | preserve |
| `defaultconfigs/**` | config | managed |
| `kubejs/**`、`scripts/**` | script | managed |
| `resourcepacks/**` | resourcepack | managed |
| `shaderpacks/**` | shaderpack | managed |
| `options.txt` | config | once |
| 运维准备的初始 `servers.dat` | other | once |
| 其他普通文件 | other | managed |

`managed` 保持受管内容一致，`preserve` 保留玩家修改，`once` 只在首次初始化且不存在时写入。`[[rules]]` 以 `match` 匹配，按声明顺序逐字段覆盖 `kind` 和 `policy`，后者优先。已识别 Mod 固定为 `mod / managed`，禁止用普通规则伪造或绕过身份。
