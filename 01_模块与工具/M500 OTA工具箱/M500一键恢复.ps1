param(
    [string]$Backup = "",
    [string]$Serial = ""
)
# M500 一键恢复（OTA / 刷机后使用：先刷好固件、装回 Magisk 并 root，再跑这个脚本）
# 做四件事：
#   1) 现有 /data/adb/modules 先改名备份，再把备份里的模块目录解回去
#   2) 重新安装备份里保存的自制 App
#   3) 给这些 App 重新写入 Magisk 的 su 授权（policy=2），省得一个个点弹窗
#   4) 打印重启提示；重启后打开「M500 自检」逐项核对
$ErrorActionPreference = "Stop"
$adb = "C:\Users\KingT\AppData\Local\Android\Sdk\platform-tools\adb.exe"
$root = "E:\M500\备份"

function Pick-Device {
    $list = & $adb devices | Select-String "device$" | ForEach-Object { ($_ -split "\s+")[0] }
    if ($Serial -ne "") { return $Serial }
    foreach ($s in $list) {
        $m = (& $adb -s $s shell getprop ro.product.model 2>$null).Trim()
        if ($m -eq "M500_MIKU_4G") { return $s }
    }
    if ($list.Count -eq 1) { return $list[0] }
    throw "没找到 M500（可用 -Serial 指定 adb 序列号）"
}

if ($Backup -eq "") {
    $latest = Get-ChildItem -LiteralPath $root -Directory -Filter "M500备份_*" |
        Sort-Object Name -Descending | Select-Object -First 1
    if ($null -eq $latest) { throw "$root 下没有备份目录" }
    $Backup = $latest.FullName
}
if (-not (Test-Path -LiteralPath $Backup)) { throw "备份目录不存在：$Backup" }
Write-Output "使用备份：$Backup"

$d = Pick-Device
Write-Output "目标设备：$d"

$id = (& $adb -s $d shell "su -c id" 2>$null).Trim()
if ($id -notmatch "uid=0") { throw "设备还没有 root（先装 Magisk 并重启一次，再跑本脚本）" }

# ---- 1. Magisk 模块 ----
$tgz = Join-Path $Backup "05_Magisk模块目录.tgz"
if (Test-Path -LiteralPath $tgz) {
    $stamp = Get-Date -Format "yyyyMMdd_HHmmss"
    Write-Output "1) 恢复 Magisk 模块…"
    & $adb -s $d shell "su -c 'mv /data/adb/modules /data/adb/modules.bak_$stamp 2>/dev/null; mkdir -p /data/adb'" | Out-Null
    & $adb -s $d push $tgz /data/local/tmp/m500_modules.tgz | Out-Null
    $out = & $adb -s $d shell "su -c 'cd /data/adb && tar -xzf /data/local/tmp/m500_modules.tgz && rm -f /data/local/tmp/m500_modules.tgz && ls -1 /data/adb/modules | head -20'"
    Write-Output ($out -join "`n")
    Write-Output "   旧模块目录已改名保留：/data/adb/modules.bak_$stamp"
} else {
    Write-Output "1) 备份里没有模块压缩包，跳过"
}

# ---- 2. 自制 App ----
$apkDir = Join-Path $Backup "apks"
if (Test-Path -LiteralPath $apkDir) {
    Write-Output "2) 安装自制 App…"
    Get-ChildItem -LiteralPath $apkDir -Filter *.apk | ForEach-Object {
        Write-Output ("   " + $_.Name)
        & $adb -s $d install -r $_.FullName | Select-Object -Last 1
    }
} else {
    Write-Output "2) 备份里没有 apk 目录，跳过"
}

# ---- 3. su 授权 ----
Write-Output "3) 写入 su 授权…"
& $adb -s $d shell "su -c 'pm list packages | grep kingtaooooo'" | Out-Null
$pkgs = (& $adb -s $d shell "pm list packages | grep kingtaooooo") -replace "package:", "" | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" }
foreach ($p in $pkgs) {
    $line = (& $adb -s $d shell "cmd package list packages -U | grep $p`$") -join " "
    $uid = ($line -replace ".*uid:", "") -replace "\D.*", ""
    if ($uid -ne "") {
        & $adb -s $d shell "su -c 'magisk --sqlite ""INSERT OR REPLACE INTO policies (uid,policy,until,logging,notification) VALUES ($uid,2,0,1,1);""'" | Out-Null
        Write-Output "   $p  uid=$uid 已授权"
    }
}

# ---- 4. 时间线历史 ----
$tl = Join-Path $Backup "08_电池时间线.txt"
if (Test-Path -LiteralPath $tl) {
    Write-Output "4) 归档旧的电池时间线（只作参考，不覆盖当前记录）…"
    & $adb -s $d push $tl /data/local/tmp/m500_tl_bak.txt | Out-Null
    & $adb -s $d shell "su -c 'mkdir -p /data/adb/m500logs; cp -f /data/local/tmp/m500_tl_bak.txt /data/adb/m500logs/电池时间线_备份归档.txt; rm -f /data/local/tmp/m500_tl_bak.txt'" | Out-Null
}

Write-Output ""
Write-Output "恢复完成。请重启设备，重启后："
Write-Output "  1) 打开「M500 自检」确认模块、LSPosed、充电判据、界面电池状态都通过"
Write-Output "  2) 若 LSPosed 里模块显示未启用，去 LSPosed 管理器勾一次作用域"
