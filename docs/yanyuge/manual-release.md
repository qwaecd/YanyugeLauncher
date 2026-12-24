# Windows 人工发行启动器

在同一 PowerShell 7 窗口按顺序执行。示例版本 `0.1.0` 来自开发基线，正式版本由发行人选定。
整合包走[独立发布流程](server-pack/deployment.md)，不使用本页的 RSA 私钥。

## 1. 确认提交和标签

先审阅所有修改和未跟踪文件，确认新 Java 类、公钥、说明及测试都已纳入经审核的提交。不要提交私钥、玩家数据和构建目录。
按[发布检查单](release.md)复核授权、[许可](licensing.md)、变更记录和日期。使用独立干净检出，在仓库根目录执行。

```powershell
$ErrorActionPreference = 'Stop'
if (!$env:JAVA_HOME -or !(Test-Path -LiteralPath "$env:JAVA_HOME/bin/java.exe")) { throw '请将 JAVA_HOME 指向构建用 JDK' }
$version = '0.1.0'
$tag = "v$version"
$dirty = git status --porcelain --untracked-files=normal
if ($LASTEXITCODE -ne 0 -or $dirty) { throw '请先核对工作区并冻结提交' }
git log -1 --oneline
$localTag = git tag --list $tag
if ($LASTEXITCODE -ne 0 -or $localTag) { throw '本地标签检查失败或已有同名标签' }
$remoteTag = git ls-remote --tags origin "refs/tags/$tag"
if ($LASTEXITCODE -ne 0 -or $remoteTag) { throw '远端标签检查失败或已有同名标签' }
```

确认上面显示的提交就是拟发行提交。首次为该提交创建本地标签时执行下列命令，不自动推送。已有审核过的本地标签重建时，跳过创建并单独核对标签与 HEAD 一致。

```powershell
git tag -a $tag -m "YanyugeLauncher $version" HEAD
if ($LASTEXITCODE -ne 0) { throw '标签创建失败' }
```

## 2. 本机签名并核验

私钥路径仅在当前终端临时设置。不要打开私钥文件复制内容。构建会核对标签、干净工作区、公钥指纹和密钥配对。

```powershell
$key = Join-Path $env:LOCALAPPDATA 'Yanyuge-Signing/launcher-rsa-01/private.der'
if (!(Test-Path -LiteralPath $key -PathType Leaf)) { throw '找不到启动器签名私钥' }
try {
    $env:YANYUGE_SIGNATURE_KEY = $key
    .\gradlew.bat --no-daemon --no-build-cache "-PyanyugeRelease=$tag" :HMCL:makeExecutables
    if ($LASTEXITCODE -ne 0) { throw '签名构建失败，停止发行' }
} finally {
    Remove-Item Env:YANYUGE_SIGNATURE_KEY -ErrorAction SilentlyContinue
}
$name = "YanyugeLauncher-$version"
$libs = (Resolve-Path 'HMCL/build/libs').Path
$jar = Join-Path $libs "$name.jar"
$exe = Join-Path $libs "$name.exe"
foreach ($file in $jar, $exe) {
    & "$env:JAVA_HOME/bin/java.exe" -cp $file xin.yanyuge.launcher.VerifyRelease
    if ($LASTEXITCODE -ne 0) { throw "发行验签失败 $file" }
    Get-FileHash -LiteralPath $file -Algorithm SHA256
}
```

保存此次提交、版本、日期、文件大小、摘要和测试结果。只取明确版本的两个文件，勿上传整个 libs，尤其是历史 dev 和 ci 包。首次发行前在隔离目录运行正式 EXE，检查版本、验签和启动行为。

## 3. 生成清单及更新日志

以下命令在本机创建独立的准备目录，已有目录时停止。后续版本要把旧版日志标题和内容接在新内容之后。

```powershell
$root = 'https://content.yanyuge.qwaecd.cn/launcher'
$stage = Join-Path $libs "manual-$version"
New-Item -ItemType Directory -Path $stage | Out-Null
$hash = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash.ToLowerInvariant()
[ordered]@{
    version = $version
    jar = "$root/releases/$version/$name.jar"
    jarsha256 = $hash
    force = $false
} | ConvertTo-Json | Set-Content -LiteralPath "$stage/stable.json" -Encoding utf8NoBOM
$notes = [Net.WebUtility]::HtmlEncode((Read-Host '请输入本版变更说明'))
"<meta charset='utf-8'><h1 data-version='$version'>$version</h1><p>$notes</p>" |
    Set-Content -LiteralPath "$stage/stable.html" -Encoding utf8NoBOM
$stage
```

## 4. 在 COS 控制台按顺序上传

仅向匿名用户开放相应公开对象的读取权限。保留原有版本文件及上一版元数据副本。切勿公开桶写入权限。

1. 上传 JAR 和 EXE 至 `launcher/releases/<版本号>/`，路径中无 v。上传日志至 `launcher/stable.html`。不可覆盖历史版本的制品。
2. 从公开域名进行匿名 GET 校验。以下使用当前文件夹中的独立准备目录接收副本。

```powershell
function Test-LauncherObject([string]$url, [string]$localFile) {
    $copy = Join-Path $stage ('check-' + [IO.Path]::GetFileName($localFile))
    $reply = Invoke-WebRequest -Uri $url -MaximumRedirection 0 -OutFile $copy -PassThru -Headers @{'Cache-Control'='no-cache'}
    if ($reply.StatusCode -ne 200 -or (Get-FileHash -LiteralPath $copy).Hash -ne (Get-FileHash -LiteralPath $localFile).Hash) {
        throw "公开文件校验失败 $url"
    }
    Write-Host "校验通过 $url"
}
Test-LauncherObject "$root/releases/$version/$name.jar" $jar
Test-LauncherObject "$root/releases/$version/$name.exe" $exe
Test-LauncherObject "$root/stable.html" "$stage/stable.html"
```

3. 上述检查通过后，最后上传 `launcher/stable.json`。清单设为 `application/json`，日志设为 `text/html; charset=utf-8`，两者建议 `Cache-Control: no-cache, must-revalidate`。再次核对清单。

```powershell
Test-LauncherObject "$root/stable.json" "$stage/stable.json"
```

4. 确认同版不重复提示，新版能下载、验签、替换和重启。若计划让玩家首次安装整合包，还应实测 `packs/main/` 的清单、签名、文件下载及进服。仅发布启动器不会自动发布整合包。

异常时停止切换。已切换的可恢复上一份可用清单，首次无旧版时暂停对外提供故障指向。已升级客户端需要更高版本修复，不复用已发布标签。
