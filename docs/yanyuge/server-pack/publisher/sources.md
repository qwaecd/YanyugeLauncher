# 外部来源、自托管与缓存

[发布工具索引](../publisher-cli.md) · [扫描规则](scanning.md) · [清单来源格式](../manifest-v1.md)

## P4 实现与配置

`scan` 和 `build` 默认允许联网。可在模板的 `[sources]` 中设置 `verification = "metadata"`（或 `"probe"`，额外 HEAD 探测），`success_ttl_days = 30` 和 `miss_ttl_hours = 24`。时效为非负整数。为避免带入临时访问参数，当前仅保留无查询串、无用户信息与片段的 HTTPS 直链。探测不携带平台凭据，不跟随重定向。

`--offline` 不发请求也不执行探测，`--no-external` 还会跳过来源缓存，两者都不与 `--refresh` 同用。检查报告中每个候选的 platforms、digestCached 和 metadataCached。localBytes、fallbackBytes 按文件汇总，构建的 objects 是去重后自托管对象数。P5 的 `verify --remote` 可对已上线的完整快照和外部来源做下载核验。

## 逐文件选择（Q33、Q35–Q42、Q119、Q121）

只查询已识别的 Mod。普通文件、资源包、光影、脚本和降级 JAR 直接自托管。匹配 `sources.force_local` 的 Glob 时跳过平台和来源缓存，仍保留原有身份及策略。运维人员负责核对输入及回退文件的分发授权，尤其在平台故障导致自托管量激增时复查报告。CLI 不维护许可证名单，不设全局授权开关，不逐项询问。不能分发的素材由运维排除。

`sources.providers` 默认按 Modrinth、CurseForge 排列，可独立启停。`strategy = "all"` 默认收集所有有效来源，`first` 按序取得第一个有效来源后停止。清单按配置稳定排列。[玩家端下载](../architecture.md)自行调度，优先 Modrinth、CurseForge，再尝试 HTTP，CLI 无法强制改变此顺序。

| 平台 | 精确识别 |
|---|---|
| [Modrinth](../../../../HMCLCore/src/main/java/org/jackhuang/hmcl/addon/repository/ModrinthRemoteAddonRepository.java) | 本地 SHA-1 查询 `version_file`，逐个核对同版本文件的摘要和大小，记录项目 ID、版本 ID 和精确文件 URL。不能直接取第一项 |
| [CurseForge](../../../../HMCLCore/src/main/java/org/jackhuang/hmcl/addon/repository/CurseForgeRemoteAddonRepository.java) | 计算平台指纹，查询 `exactMatches`，再核对大小及可用摘要，记录项目 ID、文件 ID 和平台实际返回的 URL。空地址不能拼接 CDN URL |

[上游导出任务](../../../../HMCLCore/src/main/java/org/jackhuang/hmcl/modpack/modrinth/ModrinthModpackExportTask.java)只作流程参考。必须确认是同一文件，保留可公开的精确 HTTPS 直链。禁止私有签名参数、按名称模糊匹配、按 Mod ID 猜测或自动换成最新版。平台查找用的摘要不替代清单 SHA-256。

独立读取 `sources.curseforge.api_key_env` 所指环境变量，不提取 HMCL 凭据。缺失时整次任务汇总警告一次，逐文件报告仍记录原因，其他平台照常查询。有效缓存优先。某平台未命中、限流、异常、超时、无配置或无可靠直链不影响其他平台和文件。至少一个有效来源时不复制备用对象，否则逐文件回退自托管，报告原因、数量及新增体积。

## 验证及离线行为（Q37、Q42）

- 默认 `metadata` 核对平台元数据和 URL，不承诺链接实时可达。`probe` 额外探测可访问性。`verify --remote` 可做 `full` 验证，下载并比较长度和 SHA-256，临时内容不进入发布目录，可缓存验证结果。线上与离线已验、未验范围分开报告。
- `--offline` 禁止联网，可用已过期的成功来源但标明未复验，未命中自托管。`--no-external` 禁用平台查询及来源缓存，全部自托管。两者均保留构建签名及本地验证。
- `scan --refresh` 和 `build --refresh` 强制刷新来源。发布阶段不重新选源。

## 缓存与快速模式（Q43–Q45、Q120）

`.publisher/cache/` 下使用版本化 JSON，文件属性索引与按 SHA-256 分片的 `metadata/`、`sources/` 分开。改名后可复用相同字节的结果。无数据库、无凭据。损坏时重算，删除缓存不影响发布历史。

| 记录 | 默认有效期 |
|---|---|
| 平台成功来源 | 30 天 |
| 明确未匹配或无直链 | 24 小时 |
| 网络失败、超时、限流 | 不长期缓存 |
| 凭据缺失 | 不缓存 |
| Mod 元数据 | 内容和解析器版本不变时长期有效 |

来源有效期可配置。默认完整读取计算摘要，仍可复用平台及解析缓存。`build --fast` 仅在扫描和解析阶段按路径、大小、修改时间复用摘要。复制自托管对象时重新核实摘要，不一致则失效并重新处理。仅使用外部来源时，同大小同修改时间的内容变化可能漏检，必须提示。快速模式不能绕过签名或发布完整性校验。
