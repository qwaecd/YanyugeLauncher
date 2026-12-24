#Requires -Version 7.2
# SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
# Manual operation only. Keep the pack key separate from the launcher RSA key.
$ErrorActionPreference = 'Stop'
$local = [Environment]::GetFolderPath([Environment+SpecialFolder]::LocalApplicationData)
$directory = Join-Path $local 'Yanyuge-Signing/pack-ed25519-01'
if (Test-Path -LiteralPath $directory) {
    throw "目录已存在，停止生成以免覆盖密钥。请检查 $directory"
}
$jshell = (Get-Command jshell.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
Write-Host "整合包 Ed25519 密钥将保存在 $directory"
if ((Read-Host '私钥文件不加密。输入 CREATE 确认生成') -cne 'CREATE') {
    return
}

# Run one block in the new directory. Never pass key bytes through the shell.
$script = @'
{
    var pair = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    java.nio.file.Files.write(java.nio.file.Path.of("private.der"), pair.getPrivate().getEncoded(), java.nio.file.StandardOpenOption.CREATE_NEW);
    java.nio.file.Files.write(java.nio.file.Path.of("public.der"), pair.getPublic().getEncoded(), java.nio.file.StandardOpenOption.CREATE_NEW);
}
'@
New-Item -ItemType Directory -Path $directory | Out-Null
Push-Location -LiteralPath $directory
try {
    $script | & $jshell --no-startup --execution local -
    if ($LASTEXITCODE -ne 0 -or !(Test-Path -LiteralPath 'public.der' -PathType Leaf)) {
        throw "生成未完成，请检查 $directory 中的文件。"
    }
    $fingerprint = (Get-FileHash -LiteralPath 'public.der' -Algorithm SHA256).Hash.ToLowerInvariant()
    Write-Host '整合包密钥已生成。请保留 private.der，仅交接 public.der 和公钥指纹。'
    Write-Output "packPublicKeySha256=$fingerprint"
} finally {
    Pop-Location
}
