#Requires -Version 7.2
# SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
# Run manually once. No Gradle task invokes this script.
$ErrorActionPreference = 'Stop'
$local = [Environment]::GetFolderPath([Environment+SpecialFolder]::LocalApplicationData)
$directory = Join-Path $local 'Yanyuge-Signing/launcher-rsa-01'
if (Test-Path -LiteralPath $directory) {
    throw "目录已存在，停止生成以免覆盖密钥。请检查 $directory"
}
Write-Host "启动器 RSA-3072 密钥将保存在 $directory"
if ((Read-Host '私钥文件不加密。输入 CREATE 确认生成') -cne 'CREATE') {
    return
}

function Write-NewKeyFile([string] $Name, [byte[]] $Bytes) {
    $file = [IO.File]::Open((Join-Path $directory $Name), [IO.FileMode]::CreateNew, [IO.FileAccess]::Write)
    try {
        $file.Write($Bytes, 0, $Bytes.Length)
    } finally {
        $file.Dispose()
    }
}

New-Item -ItemType Directory -Path $directory | Out-Null
$rsa = [Security.Cryptography.RSA]::Create(3072)
try {
    Write-NewKeyFile 'private.der' ($rsa.ExportPkcs8PrivateKey())
    Write-NewKeyFile 'public.der' ($rsa.ExportSubjectPublicKeyInfo())
} finally {
    $rsa.Dispose()
}
$public = Join-Path $directory 'public.der'
$fingerprint = (Get-FileHash -LiteralPath $public -Algorithm SHA256).Hash.ToLowerInvariant()
Write-Host "仅分享公钥 public.der 和以下指纹，保留 private.der 在本机。"
Write-Output "publicKeySha256=$fingerprint"
