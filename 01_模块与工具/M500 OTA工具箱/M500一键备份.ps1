param(
    [string]$Serial = ""
)
# M500 一键备份
# 把 root 侧真正需要保住的东西打包：Magisk 模块目录、模块清单与版本、LSPosed 配置库、
# Magisk su 策略库、自制 App 的 APK、属性快照、电池事件时间线。
# 产物：E:\M500\备份\M500备份_<时间>\ （同时打一份同名 zip）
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

$d = Pick-Device
Write-Output "目标设备：$d"

$stamp = Get-Date -Format "yyyyMMdd_HHmm"
$dir = Join-Path $root "M500备份_$stamp"
New-Item -ItemType Directory -Path $dir -Force | Out-Null
New-Item -ItemType Directory -Path "$dir\apks" -Force | Out-Null

# 1. 基本信息
$info = @()
$info += "备份时间：" + (Get-Date -Format "yyyy-MM-dd HH:mm:ss")
$info += "设备：" + (& $adb -s $d shell getprop ro.product.model).Trim()
$info += "系统：" + (& $adb -s $d shell getprop ro.build.version.release).Trim() + " / " + (& $adb -s $d shell getprop ro.build.display.id).Trim()
$info += "Magisk：" + (& $adb -s $d shell "su -c '/data/adb/magisk/magisk -V'").Trim()
$info += "内核：" + (& $adb -s $d shell "uname -r").Trim()
$info | Set-Content -LiteralPath "$dir\01_设备信息.txt" -Encoding UTF8

# 2. 属性快照
& $adb -s $d shell "getprop" | Set-Content -LiteralPath "$dir\02_属性快照.txt" -Encoding UTF8

# 3. Magisk 模块清单
$cmdModules = 'su -c ''ls -1 /data/adb/modules; echo ---; for m in /data/adb/modules/*; do echo "== $m"; head -8 $m/module.prop 2>/dev/null; [ -e $m/disable ] && echo STATE=DISABLED; [ -e $m/remove ] && echo STATE=REMOVE; done'''
& $adb -s $d shell $cmdModules | Set-Content -LiteralPath "$dir\03_Magisk模块清单.txt" -Encoding UTF8

# 4. 自制 App 与版本
& $adb -s $d shell "pm list packages | grep kingtaooooo" | Set-Content -LiteralPath "$dir\04_自制App清单.txt" -Encoding UTF8
$pkgNames = (& $adb -s $d shell "pm list packages | grep kingtaooooo") -replace "package:", "" | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" }
foreach ($p in $pkgNames) {
    $path = (& $adb -s $d shell "pm path $p" 2>$null | Select-String "base.apk" | ForEach-Object { ($_ -split ":")[1] }) | Select-Object -First 1
    if ($path) {
        & $adb -s $d pull $path "$dir\apks\$p.apk" 2>$null | Out-Null
    }
}

# 5. 模块目录与 LSPosed 配置（tar 打包）
& $adb -s $d shell "su -c 'cd /data/adb && tar -czf /data/local/tmp/m500_modules.tgz modules; tar -czf /data/local/tmp/m500_lspd.tgz lspd/config 2>/dev/null; ls -l /data/local/tmp/m500_modules.tgz'" | Out-Null
& $adb -s $d pull /data/local/tmp/m500_modules.tgz "$dir\05_Magisk模块目录.tgz" | Out-Null
& $adb -s $d pull /data/local/tmp/m500_lspd.tgz "$dir\06_LSPosed配置.tgz" 2>$null | Out-Null
& $adb -s $d shell "su -c 'rm -f /data/local/tmp/m500_modules.tgz /data/local/tmp/m500_lspd.tgz'"

# 6. Magisk su 策略库（恢复后不用再挨个点授权）
& $adb -s $d shell "su -c 'cp -f /data/adb/magisk.db /data/local/tmp/m500_magisk.db; chmod 644 /data/local/tmp/m500_magisk.db'" | Out-Null
& $adb -s $d pull /data/local/tmp/m500_magisk.db "$dir\07_Magisk策略库.db" | Out-Null
& $adb -s $d shell "su -c 'rm -f /data/local/tmp/m500_magisk.db'"

# 7. 电池时间线
& $adb -s $d shell "su -c 'tail -1000 /data/adb/m500logs/电池时间线.log'" | Set-Content -LiteralPath "$dir\08_电池时间线.txt" -Encoding UTF8

# 8. 打包
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zipPath = Join-Path $root "M500备份_$stamp.zip"
if (Test-Path -LiteralPath $zipPath) { Remove-Item -LiteralPath $zipPath -Force }
[System.IO.Compression.ZipFile]::CreateFromDirectory($dir, $zipPath, [System.IO.Compression.CompressionLevel]::Optimal, $false)

Write-Output ""
Write-Output "备份完成"
Write-Output "  目录：$dir"
Write-Output "  压缩：$zipPath"
Write-Output ""
Get-ChildItem -LiteralPath $dir | Select-Object Name, Length | Format-Table -AutoSize
