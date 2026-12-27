# 整合包信任与数据边界

[阶段计划](README.md) · [仓库安全规范](../security.md) · [协议](manifest-v1.md)

## P1、P2 验证顺序

1. 正式环境只用 HTTPS。限制请求超时，检查实际目标及重定向，不能降级到明文。开发配置仅允许明确的本地测试服务使用 HTTP，例如 `http://127.0.0.1:8080/main/`。
2. 取同一订阅目录的 manifest.json 和 manifest.json.sig，先用独立整合包公钥验签，再信任清单内容。缺失、错误密钥、篡改或发布切换期间签名不匹配均拒绝应用。开发测试也验签，独立测试密钥不能成为发行构建信任源。
3. 校验协议、字段、身份、序号、游戏组件和路径。有效签名清单可指定新的 HTTPS 文件域名，不可改写订阅地址。相对文件 URL 限于订阅目录，拒绝借路径或编码逃逸。
4. 按清单长度、SHA-256 验证下载及缓存内容。文件摘要只验证内容，不能替代发布者签名。失败按[交互规则](update.md)处理。

## P2 已实现的传输边界

[PackClient](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackClient.java) 是工作线程上的阻塞接口。首次安装用 `fetch(URI)`，已有实例用 `check(installed)`。两者只返回候选快照，不写实例。后者先复验已安装快照，再取其原始订阅路径，校验包 ID、三个游戏组件及 revision。相同序号只允许完全相同的清单字节，重新签名可以更换。低序号一律拒绝。

[P10](update.md#p10-加载器换版) 仅允许更高发布序号调整 NeoForge、Forge、Fabric 的版本。清单签名覆盖加载器坐标。安装器、处理器及共享依赖沿用 HMCL 的组件来源及校验机制，整合包签名不覆盖这些外部字节。不要通过 `files[]` 下发实例 JSON、主 JAR 或安装脚本来更换加载器。

- 目录格式为小写 https 协议、合法主机、可选端口和至少一段以斜杠结尾的 ASCII 路径。每段以字母、数字、下划线或连字符开头，后续还允许点。无凭据、查询、片段、百分号转义或空段。开发测试工厂可显式允许 `http://127.0.0.1:端口/路径/`。清单里的本地测试文件可用相对 URL。
- 顺序 GET 两个文件，禁用重定向，只接受 200。连接限时 3 秒，两次请求含响应体共享 8 秒，当前不重试。清单上限 4 MiB，签名恰好 64 字节。验证之前不解析清单。P3 才处理清单引用的下载来源。

## v1 签名互操作约定

[PackTrust](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackTrust.java) 使用 JDK Ed25519。按下面顺序直接拼接字节，一次签名，无预哈希、无重新序列化。

1. ASCII 字节 `YanyugeServer/v1` 和一个 LF（0x0A）。
2. 完整订阅目录 URL 的原始 ASCII 拼写（含末尾斜杠、显式端口等）和一个 LF。发布端必须知道客户端使用的公开目录地址。
3. 文件 manifest.json 的全部原始 UTF-8 字节。空白、行尾和末尾换行都影响签名。发布时不要写 BOM。

manifest.json.sig 是原始二进制签名。公钥用 X.509 SubjectPublicKeyInfo DER 的标准 Base64 表示。生产锚点仅来自代码内 RELEASE_KEYS，首代公钥指纹见[部署交接](deployment.md)。密钥列表为空时 production() 会在发请求前失败。发行构建拒绝测试工厂。与启动器自身信任体系分离。生产私钥不进仓库、客户端、日志或样例。

轮换时先发布同时信任新旧公钥的启动器，再切换发布签名。旧快照读取也需验签，移除旧钥前确认在用实例都已成功保存新签名，否则旧快照无法加载。不能仅凭本地文件抵御整个旧配置被离线替换，降级检查基于本地最后一次可信快照。

### 开发构建的测试公钥

- [PackSettings](../../../HMCL/src/main/java/xin/yanyuge/launcher/modpack/subscription/PackSettings.java) 按工作区保存首装选择 `custom` 和明确确认过安装的目录与公钥组合 `approved`。只在包内 `yanyuge.build=development` 时使用。正式版、CI、未知或缺失标记都忽略这项设置，使用默认首装地址和内置公钥。自动化测试使用的独立工厂不向界面开放。
- 「验证订阅」及自定义首装只用当前输入或已保存的那个公钥。目录必须与 CLI 签名地址完全一致，明文仅允许带显式端口的 IPv4 回环地址。保留正式默认目录。只通过可信渠道核对测试公钥指纹，禁止使用生产私钥联调。
- 用户确认安装测试包时登记该目录与公钥，取消确认不登记。恢复默认保留已确认的组合。启动、事务恢复及 Mod 管理仅对原目录使用相应测试公钥。验签时从匹配的公钥推导测试签名者，后续更新必须与已安装快照匹配。即使另装同目录的新测试包，也不能换钥接管原实例。生产公钥轮换规则不变。
- 不接受实例或服务端提供的信任公钥。工作区配置需要本地保护，勿加载来历不明的测试工作区。缺失确认记录时无法重新验证对应测试实例，正式版和 CI 同样不信任测试签名。

### 公开验证向量

目录 `https://packs.example.com/main/`。下列 JSON 只有一行，末尾无换行。公钥和签名由 Node.js 独立生成，只有公钥和签名进入测试。复现验签时将下列签名解码成 64 字节。参见[互操作测试](../../../HMCL/src/test/java/xin/yanyuge/launcher/modpack/subscription/PackSubscriptionTest.java)。

```json
{"schemaVersion":1,"id":"test","name":"Test","version":"v1","revision":1,"game":{"minecraft":"1.20.1","loader":{"type":"forge","version":"47"}},"files":[]}
```

- 公钥 `MCowBQYDK2VwAyEAcXveVLkMqzZT27SglVeDT0DCSwU39LF4VOd7bi0Am7w=`
- 签名 Base64 `FZChUNJ4w8V02XuAlumUURciofJsIVP2D9hzAE0MykH/B569abbYD/W1vIiSwCBt9E4CUvteNKAnTt9rrq4cCA==`

## P3 文件来源

文件下载仅消费已验签清单中的来源及其平台、镜像候选。见[下载边界](architecture.md)。平台直链和 HTTP 来源必须是可公开的 URL，不在清单中放入私密签名参数或访问令牌。HMCL 的通用网络日志可能包含失败地址。仅将脱敏后的条目路径与错误类型用于后续 UI。

## 所有写入、删除及恢复操作

- 仅允许隔离实例运行目录内的合法相对路径。拒绝绝对路径、盘符、网络路径、父目录穿越、重复路径及 Windows 大小写冲突。
- 验证规范化目标和实际父目录，防止符号链接、目录连接逃逸。应用、删除和恢复时重新核对，旧清单也不例外。
- 禁止管理启动器、账号、实例元数据、事务记录、存档、截图、日志、崩溃报告、备份、小地图和玩家标记等个人数据。不得从整合包目录任意扩展到其他实例。
- 弹窗、日志和测试报告移除令牌、凭据、个人路径和私有地址。仅用临时测试目录与合成数据。
