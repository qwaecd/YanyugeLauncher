# 发行配置与构建

编辑 [distribution.properties](distribution.properties) 管理程序名、仓库、应用标识及开发版本。
同步 HMCL 时将 upstreamCommit 与[基准清单](../docs/yanyuge/upstream-changes.md)一并更新。
启动器使用项目维护者提供的 [yanyuge.png](../HMCL/src/main/resources/yanyuge/yanyuge.png) 作为正式图标原稿。[图标工具](tools/windows-branding/README.md)在构建时生成窗口、Windows EXE 和 Linux 安装包的图标。
发布工具继续使用[团队 SVG](../HMCL/src/main/resources/yanyuge/yanyuge-mark.svg)，复制自 `yanyuge-web/public/brand/black/yanyuge-mark.svg`。源文件未注明单独许可，对外分发前按[合规清单](../docs/yanyuge/licensing.md)核对授权。

首页和标题栏使用同一官网仓库的本地资源，随包放在 [yanyuge](../HMCL/src/main/resources/yanyuge/) 下，无需访问官网。
原文件未标注单独的分发许可，发行前一并核对。

| 启动器资源 | 官网来源 | 处理 |
| --- | --- | --- |
| `yanyuge-horizontal.svg` | `public/brand/black/yanyuge-horizontal.svg` | 为兼容 JavaFX SVG 解码器，显式写出位移的第二个参数 0，并在路径上声明原有的奇偶填充规则。标题中的非 ASCII 字符使用 XML 数字字符引用，避免 fxsvgimage 按系统默认编码转码时破坏 UTF-8。保留原图形、配色与比例 |
| `yanyuge-horizontal-white.svg` | `public/brand/white/yanyuge-horizontal.svg` | 默认深色首页的透明底暖白横标，兼容处理同上 |
| `yanyuge-mark-white.svg` | `public/brand/white/yanyuge-mark.svg` | 默认深色标题栏的透明底暖白徽标，显式声明奇偶填充规则并转义标题。系统窗口和 EXE 图标不变 |
| `lake.webp` | `public/scenery/8.webp` | 原文件，展示时按窗口大小居中裁切 |
| `curious-fox.svg` | `src/ui/EmptyState.tsx` 中的 `CuriousFox` | 从 JSX 提取 SVG，使用官网朱砂红替代 CSS 变量，保留原路径 |

## 开发与 CI

使用 JDK 17+、Git 和 Node.js 22（含 npm），在仓库根目录运行下列 PowerShell 命令。

```powershell
.\gradlew.bat :HMCL:test --tests xin.yanyuge.launcher.DistributionTest
.\gradlew.bat :HMCL:makeExecutables
```

在 `HMCL/build/libs` 查找 JAR、EXE、SH 及校验文件。默认版本为 `0.3.3-dev.<短提交>`，
CI 使用 `0.3.3-ci.<短提交>`。工作区改动不会改变提交号。两者都不签名，不自动升级。
保留上游微软、离线、外置账号入口。微软登录需自有 `MICROSOFT_AUTH_ID`。
该 ID 与 `CURSEFORGE_API_KEY` 会打包到客户端，使用前确认分发权限。

## 首次生成启动器密钥

仅由发行人在仓库根目录用 PowerShell 7.2+ 手动运行
`pwsh -NoProfile -File .\yanyuge\tools\New-LauncherSigningKey.ps1`。
检查显示的目录后输入 `CREATE`。脚本在当前用户的本地应用数据目录下新建
`Yanyuge-Signing/launcher-rsa-01`，生成 RSA-3072 密钥对。目录已存在时停止，
中断后先检查已有文件，勿删除或覆盖原密钥。日常构建和后续发行不重复生成。

`private.der` 是未加密的 PKCS#8 DER 私钥，仅在本机保管。只交接 `public.der` 和脚本输出的
`publicKeySha256` 供登记。脚本不会修改发行配置或启动构建。整合包使用独立的 Ed25519 密钥。

## 受控发行

1. 在受保护的发布环境保管 RSA PKCS#8 DER 私钥。只将对应的 X.509 DER 公钥保存到
   `HMCL/src/main/resources/yanyuge/public.der`，将其小写 SHA-256 填入 `publicKeySha256`。
   当前已登记启动器 RSA-3072 公钥和指纹，首次正式签名构建仍待验证。后续发行复用原密钥。
2. 在独立干净检出中核对团队授权的 `vX.Y.Z` 标签及提交，配置环境变量
   `YANYUGE_SIGNATURE_KEY` 指向仓库外的私钥路径。勿将密钥交给 GitHub Actions。
3. 仅在获准发行后运行 `.\gradlew.bat --no-daemon --no-build-cache -PyanyugeRelease=vX.Y.Z :HMCL:makeExecutables`，
   替换示例标签。要求非 CI 环境且标签指向 HEAD。签名后由独立 JVM 调用客户端验签，再生成外壳。
4. 正式分发以 EXE 和 JAR 为主，先完成[发布](../docs/yanyuge/release.md)和[许可](../docs/yanyuge/licensing.md)检查。
   JAR 内部签名不含 Windows Authenticode。此任务不推送、不上传、不切换更新元数据。
