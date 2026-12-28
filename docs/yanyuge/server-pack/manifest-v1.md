# 清单协议 v1

[阶段计划](README.md) · [安全约束](security.md) · [发布端](publisher-cli.md)

每个订阅目录独立提供 `manifest.json` 和 `manifest.json.sig`。客户端只获取此路径当前的完整快照，不查询版本列表，不依赖中间增量包。以下为结构示意，域名、ID、摘要、大小和组件版本均为占位示例，不能用于真实安装。

```json
{
  "schemaVersion": 1,
  "id": "yanyuge-main",
  "name": "烟雨阁",
  "version": "1.3.2",
  "revision": 32,
  "publishedAt": "2026-12-21T08:00:00Z",
  "changelog": "调整客户端配置",
  "game": {
    "minecraft": "1.20.1",
    "loader": { "type": "forge", "version": "47.3.0" }
  },
  "files": [
    {
      "path": "mods/example.jar",
      "kind": "mod",
      "modIds": ["example", "example_api"],
      "required": true,
      "policy": "managed",
      "size": 123456,
      "sha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
      "sources": [
        {
          "type": "modrinth",
          "projectId": "example",
          "versionId": "exampleVersion",
          "url": "https://cdn.example.com/example.jar"
        },
        { "type": "curseforge", "projectId": 123456, "fileId": 7654321 }
      ]
    },
    {
      "path": "config/example.toml",
      "kind": "config",
      "policy": "preserve",
      "size": 2048,
      "sha256": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
      "sources": [
        { "type": "http", "url": "files/sha256/bb/bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb" }
      ]
    }
  ]
}
```

## 字段约定

| 字段 | 类型与规则 |
|---|---|
| schemaVersion | 整数，首版仅接受 1。未知协议拒绝安装或更新。 |
| id | 非空字符串，首次安装后稳定，后续须与本地绑定一致。 |
| name、version | 非空字符串，分别为初始实例名与展示版本。版本名自由命名，不做语义比较。 |
| revision | 整数，每个订阅路径独立递增。相同序号代表同次发布。 |
| baseManifestSha256 | 可选，64 位小写十六进制。[发布工具](publisher/sync.md)用它记录所基于的原始签名清单字节的 SHA-256。字段一并签名，首发或旧清单可省略。玩家端仍直接验签并读取当前完整快照，无需下载上一版 |
| publishedAt、changelog | 可选，分别为带时区的时间字符串和更新说明。 |
| game | 必填。minecraft、loader.type 和 loader.version 均为非空字符串。固定前两项。仅 neoforge、forge、fabric 允许在更高 revision 指定另一精确版本，允许回退。不解析 latest 等浮动标签。 |
| files | 文件对象数组，代表发布方管理的完整目标集合。移除操作由客户端比较上一次清单推导。 |

| 文件字段 | 约束 |
|---|---|
| path | 相对实例游戏运行目录的路径，使用正斜杠。按[路径规则](security.md)检查。 |
| kind | mod、config、resourcepack、shaderpack、script、other。 |
| modIds、required | mod 文件使用非空字符串数组及布尔值。多个 ID 共享一个文件的必需属性。发布端默认必需。非 Mod 无需填写。 |
| policy | managed、preserve、once，发布端按[策略表](mod-management.md)生成显式值。 |
| size、sha256 | 非负整数字节数及 64 位十六进制 SHA-256 字符串。 |
| sources | 非空来源数组。所有候选对应完全相同的文件内容。 |

| 来源 type | 来源对象 |
|---|---|
| modrinth | 字符串 projectId、versionId，可附精确文件 url。 |
| curseforge | 整数 projectId、fileId，可附精确文件 url。 |
| http | 必填 url，允许订阅目录下相对路径或完整 HTTPS 地址。开发例外见安全约束。 |

相对地址 `files/sha256/ab/…` 以实例订阅目录为基准。例如 `https://packs.example.com/main/` 下的文件解析到 `https://packs.example.com/main/files/sha256/ab/…`。完整地址可指向其他文件域名。文件 URL 不改变订阅关系。

## P1 已实现的解析入口

[PackManifestParser.parse(String)](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/manifest/PackManifestParser.java) 接收一份 JSON 文本，返回[不可变快照](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/manifest/PackManifest.java)，不访问文件或网络。失败抛出 `IllegalArgumentException`，字段错误包含位置，例如 `$.files[0].sources[0].url`。直接调用记录构造器只复制集合，不代替协议校验。

- 只接受单个严格 JSON 文档。拒绝重复键和超过 16 层的嵌套。额外字段不进入模型。可选字段缺省时省略，已提供的已知字段不能为 null。时间使用 ISO 8601 带偏移量格式。
- revision 和 size 使用非负 long，CurseForge ID 使用正 int。整数不接受小数、指数或字符串。摘要统一转为小写。空 files 可表达空快照，来源和 Mod ID 列表不得为空。
- loader.type 按 HMCL 的组件 patch ID 精确查找，只接受加载器。P1 不联网验证具体版本是否发布。Mod 必须使用 managed，非 Mod 不携带 modIds 或 required。模型把 loader 展开为组件类型和版本，不能直接将模型反射序列化当作发布清单。
- [路径检查](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/manifest/PackPaths.java)拒绝父目录、空段、Windows 非法名称、保留位置、大小写及文件与目录冲突。平台直链要求绝对 HTTPS 地址。相对 HTTP 来源禁止目录逃逸、编码分隔符和嵌套转义。URL 不含用户信息和片段。

P1 只做文本和结构检查。P2 已实现[签名格式和互操作向量](security.md)、身份与序号比较及请求限制。后续写入前仍须结合实际实例路径检查链接、动态元数据和玩家数据保护范围。
