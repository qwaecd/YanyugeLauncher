# 整合包发布 CLI 设计与交接

开发构建支持[使用测试实例组包](../../../tools/pack-publisher/QUICKSTART.md#使用测试实例组包)。本机绑定、首轮比较和异常恢复见[组包实例同步](publisher/sync.md#测试组包实例)。

[维护索引](../README.md) · [玩家端进度](README.md) · [清单 v1](manifest-v1.md) · [签名协议](security.md) · [上线与回退](deployment.md)

**CLI P0–P8 已实施。** [独立工程](../../../tools/pack-publisher/README.md)支持配置、扫描、密钥生成、签名构建、平台匹配、缓存、版本管理、独立 verify 和 diff。玩家端已通过独立 JAR 回环验收。`inspect`、`publish`、`status` 已接入。本地目录、COS 存储、事务恢复和回环公开复验已验证。开发桶已验证匿名读取和 STORED 到 PUBLISHED 的同序号复验。详见[实施计划](publisher/implementation-plan.md)。

**人工发布可使用[本机 WebUI](publisher/webui.md)。** 在已有项目或解压后的交接目录中执行 `java -jar pack-publisher.jar web`。单个 JAR 已包含前端资源，支持交接导入、文件选择、签名构建、版本差异、只读预演、确认发布与恢复。自动化继续使用原子命令和 `--json`。[静态原型](publisher/webui/PRODUCT.md)仅供演示。

## 从输入到发布

多人轮流负责同一个目标时，先阅读[团队版本同步](publisher/sync.md)。打开项目时 WebUI 会检查更新，CLI 使用 `sync`。预演和正式发布都校验签名包所基于的版本。应用同步只修改本地工作副本，发布仍单独确认。一次只安排一人发布。

[COS 凭据](publisher/storage.md#cos-凭据来源)可直接写在 `publisher.toml` 或 `publish.storage_config` 引用的文件中，也可继续引用环境变量。每个连接独立选择一种方式。

获准签名和发布的成员可用 [`handoff export` 和 `handoff import`](publisher/manifest-signing.md#交接发布项目) 离线交接一个目标。交接包附带 CLI 和使用说明，加密保存可编辑的输入、配置、签名密钥、实际存储凭据和订阅历史。只负责上传或验签的人员无需私钥。

公开复验的连接、响应头和文件读取超时可[分项配置](publisher/configuration.md#远程校验时限)。联网命令支持单次 HTTP 代理。失败定位、命令示例及机器可读字段见[网络参数与诊断](publisher/commands.md#网络参数与诊断)。

运维准备经过测试的游戏运行目录，显式选择文件范围并负责分发授权。CLI 按原相对路径扫描，优先为可识别的 Mod 查找精确平台直链。其他文件原样自托管。每个目标独立生成完整清单、签名和所有自托管对象。

`build` 只生成产物。运维明确执行 `publish` 后才向本地目录或腾讯云 COS 增量写入。两条命令可以在不同机器执行。HTTP 上传已移出 MVP，清单中的 `http` 下载来源仍然有效。

## 决策索引

以下编号仅属于发布 CLI 访谈，独立于玩家端的 Q 编号和阶段号。各专题已合并最终复核结论，按表中编号可追溯全部 123 项决策。后续实现有变动时同步更新专题和验收记录。

| 维护主题 | 决策编号 | 重点 |
|---|---|---|
| [架构与依赖](publisher/architecture.md) | Q1–Q2、Q6–Q12、Q17、Q123 | 四模块、核心服务、单 JAR、许可 |
| [配置与目录](publisher/configuration.md) | Q3–Q5、Q13–Q16、Q116 | 配置优先级、隔离输入、目标目录 |
| [命令与 Agent 接口](publisher/commands.md) | Q18–Q21、Q53、Q65、Q88–Q100 | 中文文档、JSON、退出码、报告 |
| [扫描与文件策略](publisher/scanning.md) | Q22–Q32、Q34、Q118、Q122 | 路径保护、Mod 身份、异常降级 |
| [来源与缓存](publisher/sources.md) | Q33、Q35–Q45、Q119–Q121 | 精确匹配、离线模式、授权责任 |
| [构建、版本与签名](publisher/manifest-signing.md) | Q46–Q51、Q55–Q64、Q114–Q115 | 完整快照、时间、候选序号、密钥 |
| [存储接口](publisher/storage.md) | Q66–Q77 | Local、COS、增量写入 |
| [发布与恢复](publisher/publishing.md) | Q52、Q54、Q78–Q87、Q117 | 历史、并发、事务、公开复验 |
| [测试与验收](publisher/testing.md) | Q101–Q107 | 离线测试、互操作、最终 JAR |
| [实施计划](publisher/implementation-plan.md) | Q108–Q113 | 独立构建、阶段状态、交付边界 |

协议兼容以客户端实现为准。生产域名、公钥登记和现有手动密钥生成流程见[部署交接](deployment.md)，不作为通用工具默认值。
