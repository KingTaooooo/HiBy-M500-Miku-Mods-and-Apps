# M500 签名自检 —— 核对自制 APK 与构建脚本是否统一用 AOSP 公开 testkey
# 用法：pwsh -File "E:\M500\01_模块与工具\M500签名自检.ps1"
#       可选 -Root <工程根> -Quiet
param(
    [string]$Root = "E:\M500",
    [switch]$Quiet
)

$ErrorActionPreference = "Continue"
$TESTKEY_SHA1 = "61ED377E85D386A8DFEE6B864BD85B0BFAA5AF81"
$KEYDIR = Join-Path $Root "01_模块与工具\签名密钥"

# 外部 APK（原厂 / 第三方 / 刷机包）：不属于自制产物，只列出不判错
$externalHints = @("04_固件分析", "03_刷机备份", "相机APK备份", "lib_backup", "\system\priv-app\", "Telecom")

function Get-ApkSignerSha1 {
    param([string]$Path)
    Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
    try {
        $z = [System.IO.Compression.ZipFile]::OpenRead($Path)
        $e = $z.Entries | Where-Object { $_.FullName -match '^META-INF/[^/]+\.(RSA|DSA|EC)$' } | Select-Object -First 1
        if (-not $e) { $z.Dispose(); return "" }
        $ms = New-Object System.IO.MemoryStream
        $s = $e.Open(); $s.CopyTo($ms); $s.Dispose(); $z.Dispose()
        $c = New-Object System.Security.Cryptography.X509Certificates.X509Certificate2 -ArgumentList (, $ms.ToArray())
        return $c.Thumbprint
    } catch {
        return "ERR"
    }
}

$problems = 0
$warnings = 0
$checked = 0
$skipped = 0

if (-not $Quiet) { Write-Host "[1/2] 核对 APK 签名..." -ForegroundColor Yellow }
$rows = @()
Get-ChildItem -Path $Root -Recurse -Filter *.apk -ErrorAction SilentlyContinue | ForEach-Object {
    $f = $_.FullName
    $isExternal = $false
    foreach ($h in $externalHints) { if ($f -like "*$h*") { $isExternal = $true; break } }
    $sha1 = Get-ApkSignerSha1 -Path $f
    $ok = ($sha1 -eq $TESTKEY_SHA1)
    if ($isExternal) {
        $skipped++
        $rows += [pscustomobject]@{ 级别 = "外部"; 签名 = $sha1; 文件 = $f }
    } else {
        $checked++
        if ($ok) {
            $rows += [pscustomobject]@{ 级别 = "OK"; 签名 = $sha1; 文件 = $f }
        } else {
            $problems++
            $rows += [pscustomobject]@{ 级别 = "问题"; 签名 = $sha1; 文件 = $f }
        }
    }
}

if (-not $Quiet) { Write-Host "[2/2] 核对构建脚本里的签名命令..." -ForegroundColor Yellow }
$scriptRows = @()
Get-ChildItem -Path $Root -Recurse -Include *.ps1, *.bat, *.cmd, *.sh -ErrorAction SilentlyContinue | ForEach-Object {
    $sf = $_.FullName
    if ($sf -like "*M500签名自检.ps1") { return }
    $n = 0
    Get-Content -LiteralPath $sf -ErrorAction SilentlyContinue | ForEach-Object {
        $n++
        $line = $_
        if ($line -match 'apksigner(\.bat)?["\s]+sign' -or $line -match '^\s*.*apksigner.*\ssign\s') {
            $bad = ($line -match 'm500\.p12' -or $line -match '\.jks' -or $line -match '--ks\s')
            if ($bad) {
                $problems++
                $scriptRows += [pscustomobject]@{ 级别 = "问题"; 位置 = "$sf`:$n"; 内容 = $line.Trim() }
            }
        }
    }
}

$badApk = $rows | Where-Object { $_.级别 -eq "问题" }
$badScript = $scriptRows

if (-not $Quiet) {
    Write-Host ""
    Write-Host "=== 签名不一致的自制 APK ===" -ForegroundColor Cyan
    if ($badApk) { $badApk | ForEach-Object { Write-Host ("  {0}  {1}" -f $_.签名, $_.文件) -ForegroundColor Red } }
    else { Write-Host "  无" -ForegroundColor Green }
    Write-Host ""
    Write-Host "=== 构建脚本里非 testkey 的签名命令 ===" -ForegroundColor Cyan
    if ($badScript) { $badScript | ForEach-Object { Write-Host ("  {0}`n    {1}" -f $_.位置, $_.内容) -ForegroundColor Red } }
    else { Write-Host "  无" -ForegroundColor Green }
    Write-Host ""
}

Write-Host ("=== 汇总：核对自制 APK {0} 个（跳过外部 {1} 个），问题 {2} 项，警告 {3} 项 ===" -f $checked, $skipped, $problems, $warnings) -ForegroundColor $(if ($problems -gt 0) { "Red" } else { "Green" })
Write-Host ("统一签名证书 SHA-1：{0}（AOSP testkey）" -f $TESTKEY_SHA1) -ForegroundColor DarkGray

if ($problems -gt 0) { exit 1 } else { exit 0 }
