# 整合包发布工具的本机 WebUI

[发布工具索引](../publisher-cli.md) · [团队上手指南](../../../../tools/pack-publisher/QUICKSTART.md) · [烟雨阁设计规范](../../YANYUGE-DESIGN.md)

## 启动

操作测试包时，先[核对测试项目](sync.md#测试组包实例)。在「选择文件」页点「选择组包实例」，原生目录选择器可选实例、`versions` 或游戏目录。服务只核对所选实例或版本目录的直接子项，页面只收到匹配的实例名、安装版本和临时编号。绑定前重新验签，切换后清空文件选择和预演。无桌面选择器时可用 `web --instance <目录>` 指定查找范围，或直接沿用 CLI 绑定。正式默认订阅不显示此入口。

在项目目录运行 `java -jar pack-publisher.jar web`。需要 Java 17 和浏览器。新构建的 JAR 带版本号，交接包内使用固定名称 `pack-publisher.jar`。已获授权的接收人应先独立核对整个交接包的来源和 SHA-256，再运行随包工具。

```powershell
java -jar .\pack-publisher.jar web
java -jar .\pack-publisher.jar web --config .\project\publisher.toml --target staging
java -jar .\pack-publisher.jar web --no-open --input .\project.zip --output .\my-project
```

上述命令任选其一。默认打开浏览器。`--no-open` 仅显示本机地址与配对码，适合手工选择浏览器。`--proxy` 与 [publish](commands.md) 使用相同规则，只作用于本次服务。关闭标签页不会中止任务，请保留终端，用「退出工具」在空闲时正常关闭。终端强制中断后须先检查发布状态。

## 一次发布

参考 HMCL 的[导出向导](../../../../HMCL/src/main/java/org/jackhuang/hmcl/ui/export/ExportWizardProvider.java)和[文件选择页](../../../../HMCL/src/main/java/org/jackhuang/hmcl/ui/export/ModpackFileSelectionPage.java)，保留信息预填、按目录勾选和逐步检查。生成烟雨阁 v1 签名目录。

1. **接手项目。** 默认识别当前目录的 `publisher.toml`、`project.zip` 和导入目录内的 `publisher.toml`。用 Java 文件窗口选择其他文件。导入[交接包](manifest-signing.md#交接发布项目)时输入交接口令，可另填公钥指纹。默认在交接包旁新建 `project`，选择其他存放位置时在选定目录内新建 `project`。已有目录不会覆盖。导入后的私钥与存储配置在磁盘上为明文。
2. **同步并选择文件。** 打开项目时只读检查目标存储上的签名版本。有更新时先「查看变更」，按[同步规则](sync.md)处理冲突，确认后备份并重扫。若已有签名包，可选择「读取签名包」或「准备新版本」。文件列表限于项目声明的[扫描范围](scanning.md)，可搜索路径和模组 ID，查看排除原因。组选择对所有匹配项生效，包括未显示的分页。「允许停用」的模组随包安装。刷新、同步、重扫或切换项目会丢失未打包的编辑。正式写入成功后，本机按已采用的签名快照延续文件选择和安装方式。
3. **打包并签名。** 默认按[项目设置](sources.md)查询平台，也可强制刷新、离线复用缓存或全部自托管。签名后与本机可信历史比较增删改、加载器版本、文件来源和安装方式。无基线时全列为新增，仍需预演核对远端。
4. **预演和发布。** 预演只读目标，按内容去重列出要上传的文件。检查目标、订阅地址、序号、分发许可和其他发布人，再单独确认发布。正式写入由原发布器完成，网页不会自行访问平台、签名或上传。
5. **验证与恢复。** [发布与恢复](publishing.md)区分仅存储成功、公开验证待完成和公开验证通过。正式发布的公开复验只下载清单、签名和自托管文件。独立完整复验会下载所有来源，不登记发布成功。

| 遇到的情况 | 如何继续 |
|---|---|
| 找不到系统文件窗口 | 交接包、项目配置、导入位置和组包实例共用选择器。窗口打开时短暂置顶并请求一次焦点。若系统限制前台切换，可从任务栏找回，或在网页点「取消选择」保留之前的文件和位置。无桌面时可在项目或交接包目录中启动工具 |
| 页面断开或关掉 | 同一服务内重连只读取状态，不重发写请求。进程重启后打开原项目，选择原目标并读取签名包 |
| 输入或本地产物变化 | 停止本次操作，重扫输入或重新读取产物，重新核对范围和差异 |
| 上传中断或存在匹配的未完成事务 | 保留 `.publisher` 和原签名包，先查看状态，再用原包预演和确认。已完成的对象可直接复用 |
| 已存储，公开验证待完成 | 解决公开地址的访问、缓存或内容问题，沿用原包和原序号预演并确认发布 |
| 同事已提交新版 | 回到「检查项目更新」，核对双方更改并确认同步，重新打包。不能通过更高序号绕过检查 |
| 同步中断或选错版本 | 恢复同步前文件或撤销上次同步。先另存同步后继续编辑的文件，已发布的团队版本保持不变 |
| 模组同步冲突 | 查看 Mod ID、冲突来源和各版本相对路径，按[同步指南](../../../../tools/pack-publisher/QUICKSTART.md#同步团队版本)处理后点「检查项目更新」。重复发生在团队或共同版本时先与发布人核对 |
| 验签异常、远端清单丢失或无法确认的事务 | 停止写入，保留项目、产物和历史，联系原发布人核实。界面不提供跳过验签或强制覆盖入口 |

## 实现边界

- [独立工程](../../../../tools/pack-publisher/README.md)使用 Java 17、Picocli、Gson 和 [JDK HttpServer](https://docs.oracle.com/en/java/javase/17/docs/api/jdk.httpserver/com/sun/net/httpserver/HttpServer.html)。[WebServer](../../../../tools/pack-publisher/publisher-cli/src/main/java/cn/qwaecd/publisher/cli/web/WebServer.java)只提供内置资源、状态与固定操作。文件路径来自启动参数、配置或 Java 桌面选择器，[浏览器文件输入框](https://developer.mozilla.org/en-US/docs/Web/HTML/Reference/Elements/input/file)无法提供本机绝对路径。无桌面时用 `--config`、`--input` 或 `--output` 指定。
- [WebFlow](../../../../tools/pack-publisher/publisher-cli/src/main/java/cn/qwaecd/publisher/cli/web/WebFlow.java)按会话串行执行任务。客户端使用 `GET /api/state` 读取当前序号和脱敏视图，任务期间只返回进度。`POST /api/<操作>` 要求同源 JSON 和当前序号，受理返回 202，忙碌或旧序号返回 409。等待本机文件窗口时允许按当前序号提交 `cancel-picker`，只能放弃本次选择。页面只轮询进度，不重试提交。扫描显示实际路径，匹配与上传显示已知计数。
- `WebBuild` 保留扫描和替换条件，`WebSync` 保存同步计划及备份编号，`WebRelease` 从复验结果记录候选摘要，将预演计划与确认码一起保存并一次消费。页面只接收展示副本。预演后执行状态查询、切换目标或提交失败都需重新预演，轮询进度不会消耗确认。
- 「打开所在文件夹」在本地冲突列表调用 `POST /api/reveal-mod`，提交当前页面序号和文件编号 `id`（组号和文件序号从零开始，如 `0:1`）。在扫描列表调用 `POST /api/reveal-file`，提交当前页面序号、`scanId` 和从零开始的原始整表 `index`。定位不重扫、不改变勾选。未勾选、停用和按规则排除的普通文件也可定位，受保护路径、目录和缺失条目不提供按钮。
- 两个定位入口均由服务端重新核对项目、输入范围和普通文件，拒绝网页提交路径。Windows 使用资源管理器选中文件，其他桌面优先使用 JDK 定位接口，不支持时只打开父目录并提示。无桌面隐藏按钮。
- [WebSelection](../../../../tools/pack-publisher/publisher-cli/src/main/java/cn/qwaecd/publisher/cli/web/WebSelection.java)将勾选映射到原扫描索引，拒绝重复、越界、受保护条目和非模组的安装方式。构建在工作锁内复查候选、选择范围与文件内容。配置保留在 Java 侧，页面不回写 TOML。
- CLI 与网页通过 [ReleaseTarget](../../../../tools/pack-publisher/publisher-cli/src/main/java/cn/qwaecd/publisher/cli/project/ReleaseTarget.java) 共用候选复验、目标和存储连接。[Publication](../../../../tools/pack-publisher/publisher-core/src/main/java/cn/qwaecd/publisher/core/publish/Publication.java)在首次写入前比对预演和持锁重算的计划，包含目标、实际位置、订阅地址、校验方式、签名包、远端清单与签名摘要、恢复标记及待上传对象集合。确认只用一次，其他操作会使其失效。同目标跨机操作仍需人工协调。
- 服务只绑定 `127.0.0.1` 的随机端口。每次启动重新配对，核对精确 Host、写请求 Origin 和[防跨站请求伪造令牌](https://cheatsheetseries.owasp.org/cheatsheets/Cross-Site_Request_Forgery_Prevention_Cheat_Sheet.html)。浏览器打开后清除地址片段，仅在当前标签页的会话存储保留配对凭证。接口拒绝跨域读取，禁止任意文件浏览和命令串。口令不写入日志或浏览器存储，私钥和云凭据不发给网页。不要共享配对码或转发本机端口。

## 界面与构建

[前端](../../../../tools/pack-publisher/webui/src)采用团队网站使用的 React、TypeScript、Vite、CSS Modules。仅独立工程的构建机需要 Node.js 和 npm。[Vite 构建产物](https://vite.dev/guide/build.html)通过 `processResources` 进入 Shadow JAR，运行时无需 Node.js、外部字体或 CDN。HMCL 根构建不依赖 npm。项目模板、密钥生成、交接导出和自动化仍通过 CLI 操作。

色彩与字号集中在 `tokens.css`。`controls.tsx` 和对应样式统一 C 款品牌入口、普通按钮、浮动标签、口令显隐、下拉、三态勾选、页签、确认框和进度。五步进度与文件目录行是本工具的组合设计，复用规范中的定位色、像素勾、分隔和操作尺寸。窗口缩小时按步骤变为单列。G2 横标、紧凑徽标、湖景和狐狸取自现有烟雨阁资源。来源与对外分发前的授权核对见[发行配置](../../../../yanyuge/README.md)。

## 验证与维护

在 `tools/pack-publisher` 运行 `.\gradlew.bat build`。`check` 包含 Java 测试与 `:publisher-cli:testWeb`。详见[验收矩阵](testing.md)。手工测试需使用临时目录、合成文件和测试密钥。覆盖首次导入、已有包、选择与搜索、切换目标、预演和发布确认、刷新、断线、重启、键盘焦点、窄窗、长文件名与错误定位。检查页面请求、日志和包内资源，避免附带敏感数据。

[原型演示](webui/PRODUCT.md)仍可单独试用。演示仅使用内存示例，不随正式 JAR 分发。
