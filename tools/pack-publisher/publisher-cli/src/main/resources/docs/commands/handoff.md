# 接手整合包发布项目

**仅供获准签名和发布的成员使用。** 需要 Java 17，无需源码或 Gradle。交接包包含可编辑的文件、整合包签名私钥和所选目标的存储配置。使用 COS 时还包含该连接的实际凭据。只验签或上传已签名产物的同事无需接收交接包。

## 收到 team.zip 后

1. 通过独立可信渠道向发送方确认完整 ZIP 的 SHA-256 和口令。**在解压或运行随包 JAR 前**，在文件所在目录打开 PowerShell，执行以下检查。摘要不符或来源不明时停止。

   ```powershell
   $expected = Read-Host '输入已核实的完整 ZIP 的 SHA-256'
   if ((Get-FileHash -LiteralPath .\team.zip -Algorithm SHA256).Hash -ne $expected) { throw '交接包摘要不符' }
   ```

2. 将外层 ZIP 解压到新的受保护目录，在包含 `pack-publisher.jar`、`README.md` 和 `project.zip` 的目录打开 PowerShell。保留加密的 `project.zip`。推荐运行下面一条命令打开浏览器。

   ```powershell
   java -jar .\pack-publisher.jar web
   ```

   保留终端，选择「导入交接包」，输入交接人另行提供的口令。连接本机页面时如需配对，请用终端当次显示的配对码，不要发给他人。导入后保护整个项目目录。以后打开「已有项目」即可继续。网页中按步骤打包、预演、单独确认发布，完成后点「退出工具」。如需恢复，请先读取原签名包并查看状态。使用网页时跳过下方命令行操作。

   如选择命令行导入，按提示输入口令，输入时不回显。

   ```powershell
   java -jar .\pack-publisher.jar handoff import
   if ($LASTEXITCODE -ne 0) { throw '项目导入失败' }
   Set-Location .\project
   java -jar .\pack-publisher.jar config validate
   ```

   导入默认从当前目录的 `project.zip` 恢复到尚不存在的 `project`。可用 `--output <新目录>` 更改位置。已有可信的同版工具时也可以直接执行 `java -jar .\pack-publisher.jar handoff import --input .\team.zip`。可选的 `--fingerprint <64位十六进制指纹>` 会核对签名公钥的 SHA-256，不能代替对整个 ZIP 的核验。

3. 在导入目录中先运行 `java -jar .\pack-publisher.jar sync`，或在网页中查看团队变更。需要同步时先按 `docs commands/sync` 处理，再编辑 `client/` 和 `publisher.toml`，沿用原签名密钥。逐条执行，任一步失败就停下。

   ```powershell
   java -jar .\pack-publisher.jar build
   java -jar .\pack-publisher.jar diff
   java -jar .\pack-publisher.jar publish --dry-run
   ```

   构建默认会联网查询平台，预演会读取目标存储。核实目标、序号、文件分发权和上传量，确认只有你在向该目标发布并获得写入授权后，单独执行 `java -jar .\pack-publisher.jar publish`。导入不会自动构建或上传。

## 原负责人导出

在签名机的项目目录中使用可执行发行 JAR。将 `production` 换成实际目标，省略 `--target` 时使用 `publish.target`。可用 `--config <文件>` 指定主配置。输出必须是新文件，放在游戏输入、发布目录和仓库之外。

```powershell
java -jar .\pack-publisher.jar handoff export --target production --output .\team.zip
if ($LASTEXITCODE -ne 0) { throw '项目导出失败' }
Get-FileHash -LiteralPath .\team.zip -Algorithm SHA256
```

建议用密码管理器生成至少 16 个字符的长随机口令，不能全为空白。只将完整的 `team.zip` 交给指定接收人，另走可信渠道传递口令和完整 ZIP 的摘要。勿将口令写入命令行、配置或日志。

默认优先读取 `PACK_HANDOFF_PASSWORD`。未设置时，在交互式终端中隐藏输入，导出时确认两次。`--prompt` 强制终端输入，不能与 `--json` 或 `--password-env` 同用。无人值守或使用 `--json` 时通过密钥管理器设置上述变量，也可用 `--password-env <变量名>` 指定其他环境变量。用后清除。

## 交接范围和风险

- 仅交接所选目标。按扫描规则复制可编辑的输入，包括平台匹配的 Mod 原件。导出前核对文件分发权和敏感信息。受保护或排除的文件、旧构建产物、缓存、报告、日志和未完成事务不随包交接。有关联的未完成事务时先按 `docs recovery` 恢复。
- 路径已改为项目相对路径。订阅地址及其本机发布历史随包保留。历史仅反映导出时的状态，已有线上版本却无历史或序号冲突时，请联系原负责人核对。不要删除历史或重新生成密钥。
- 本地连接指向导入项目内的 `staging/`，不会复制原存储站点。COS 环境变量会在导出时解析为实际值。临时令牌过期后需更新凭据。CurseForge API Key 不随包传递，使用该平台时请自行配置相应环境变量。
- **导入后 `secrets/private.der` 和 `secrets/storage.toml` 在磁盘上为明文。** 将整个项目和归档保存在受保护的本地目录，不要放入仓库、游戏输入、同步盘或公开存储。删除归档、修改口令或撤销 COS 凭据都无法撤销已经复制的签名私钥。

## 自动化与诊断

`--json` 成功时的 `data` 包含 `target`、签名公钥 `fingerprint`、本机历史最高已用序号 `revision`（无历史时为 0）和输入文件数 `fileCount`。导出另返回完整 ZIP 的 `archiveSha256`。

退出码 2 表示参数或口令输入错误，3 表示配置错误，4 表示输入扫描失败，6 表示归档、密钥、完整性校验或文件读写失败，7 表示版本冲突，9 表示缺少 COS 凭据，11 表示未完成事务，12 表示工作目录占用。
