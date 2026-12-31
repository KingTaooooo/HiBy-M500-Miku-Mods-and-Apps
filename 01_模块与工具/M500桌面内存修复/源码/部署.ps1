param([switch]$NoReboot)
# 编译 -> 安装 -> 修正 LSPosed 里记录的 APK 路径 -> 重启
$ErrorActionPreference = "Stop"
$adb = "C:\Users\KingT\AppData\Local\Android\Sdk\platform-tools\adb.exe"
$py = "C:\Users\KingT\AppData\Local\Doubao\User Data\sandbox_runtime\bases\443d029cf52a32ab98529bf54f395ce1\python\python.exe"
$src = "E:\M500\01_模块与工具\M500桌面内存修复\源码"
$apk = "E:\M500\01_模块与工具\M500桌面内存修复\M500桌面内存修复v1.0.apk"

& "$src\编译脚本.ps1"
& $adb install -r $apk 2>&1 | Select-Object -Last 1

$newPath = ((& $adb shell "pm path com.kingtaooooo.m500lmem") -replace 'package:', '').Trim()
Write-Host "模块路径: $newPath"

# 停掉 LSPosed 守护进程（按 pid，避免 pkill 误伤自身）
& $adb shell "su -c 'P=`$(pidof lspd); if [ -n \"`$P\" ]; then kill `$P; fi; sleep 1; cp /data/adb/lspd/config/modules_config.db /data/local/tmp/mcdb.db; chmod 644 /data/local/tmp/mcdb.db'"
& $adb pull /data/local/tmp/mcdb.db "$env:TEMP\mcdb.db" | Out-Null

$pyCode = @'
import sqlite3, sys
db, newpath = sys.argv[1], sys.argv[2]
c = sqlite3.connect(db)
c.execute("update modules set apk_path=? where module_pkg_name='com.kingtaooooo.m500lmem'", (newpath,))
c.execute("insert or replace into modules_state(module_pkg_name,user_id,enabled,scope_request_blocked) values('com.kingtaooooo.m500lmem',0,1,0)")
c.execute("insert or replace into scope(module_pkg_name,app_pkg_name,user_id) values('com.kingtaooooo.m500lmem','com.android.launcher3',0)")
c.execute("insert or replace into scope(module_pkg_name,app_pkg_name,user_id) values('com.kingtaooooo.m500lmem','com.hiby.widget',0)")
c.execute("insert or replace into scope(module_pkg_name,app_pkg_name,user_id) values('com.kingtaooooo.m500lmem','com.hiby.music',0)")
c.commit()
print(list(c.execute("select * from modules")))
print(list(c.execute("select * from scope")))
c.close()
'@
[IO.File]::WriteAllText("$env:TEMP\patchdb.py", $pyCode.Replace("`r`n", "`n"))
& $py "$env:TEMP\patchdb.py" "$env:TEMP\mcdb.db" $newPath

& $adb push "$env:TEMP\mcdb.db" /data/local/tmp/mcdb2.db | Out-Null
& $adb shell "su -c 'cp /data/local/tmp/mcdb2.db /data/adb/lspd/config/modules_config.db; rm -f /data/adb/lspd/config/modules_config.db-wal /data/adb/lspd/config/modules_config.db-shm; chown root:root /data/adb/lspd/config/modules_config.db; chmod 600 /data/adb/lspd/config/modules_config.db; chcon u:object_r:system_file:s0 /data/adb/lspd/config/modules_config.db'"

if (-not $NoReboot) {
    & $adb reboot
    Start-Sleep -Seconds 45
    & $adb wait-for-device
    Start-Sleep -Seconds 30
    & $adb shell "input keyevent 224"
    Start-Sleep -Seconds 3
    & $adb shell "input swipe 640 1100 640 300 900"
    Start-Sleep -Seconds 3
    & $adb shell "input keyevent 3"
    Write-Host "重启完成"
}
