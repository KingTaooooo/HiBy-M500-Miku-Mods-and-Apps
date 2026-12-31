# LSPosed 重启后验证（2026-12-29 重写）
# 为什么重写：旧版用 "su -c `"$Cmd`"" 传参，PowerShell 会先把 $(cut ...)/$(pidof ...) 当自己的子表达式执行，
#   导致注入检测、uptime 解析全部算错（第 33 行 Cannot convert 就是这原因）。
# 现在改成：写设备端 sh 文件 -> push -> 执行 -> 解析 KEY=VALUE 输出，PowerShell 不参与任何 $() 展开。
#
# 背景：2026-12-29 device 重启后 zygote 侧无 LSPosed 注入，lspd 走 "dex2oat mode: bind mount" 路径必崩
#   （SIGSEGV/SEGV_ACCERR，pc=lr=sp=linker64+0x14a9e0）。内置 Zygisk 未加载 LSPosed so（zygote 无 lspbridge socket）。
# 处置：关闭 Magisk 内置 Zygisk（zygisk=0），装 Zygisk Next 1.5.3（modules_update/zygisksu），需重启生效。
# 用户手动重启后跑本脚本，一次看全：Zygisk Next 是否接管、LSPosed 是否注入、lspd 是否稳定、模块是否替换。

param(
    [string]$Adb     = 'C:\Users\KingT\AppData\Local\Android\Sdk\platform-tools\adb.exe',
    [string]$Serial  = '?',
    [int]$WaitSeconds = 0
)

$ErrorActionPreference = 'Stop'

# ---------- 等设备回来 ----------
if ($WaitSeconds -gt 0) {
    Write-Host "等待设备回来（最多 $WaitSeconds 秒）..." -ForegroundColor Cyan
    $deadline = (Get-Date).AddSeconds($WaitSeconds)
    while ((Get-Date) -lt $deadline) {
        $d = & $Adb devices 2>$null | Select-String -Pattern '\tdevice$'
        if ($d) { Write-Host "  已连上" -ForegroundColor Green; break }
        Start-Sleep -Seconds 4
    }
}

# ---------- 设备端探针 ----------
$probe = @'
#!/system/bin/sh
echo "UP=$(cut -d. -f1 /proc/uptime)"
echo "NOW=$(date +%s)"
Z=$(pidof zygote64)
echo "ZYGOTE_PID=${Z:-none}"
[ -n "$Z" ] && echo "ZYGOTE_INJ=$(grep -ic lsposed /proc/$Z/maps 2>/dev/null)"
[ -n "$Z" ] && echo "ZYGOTE_ZN=$(grep -ic 'libzn_loader\|libzygisk' /proc/$Z/maps 2>/dev/null)"
echo "ZYGISKD_CNT=$(ps -A -o PID,NAME 2>/dev/null | grep -ci '[z]ygiskd')"
echo "ZYGISKD_LINE=$(ps -A -o PID,NAME 2>/dev/null | grep -i '[z]ygiskd' | head -2 | tr '\n' ';')"
echo "ZN_MOD=$(grep -m1 '^version=' /data/adb/modules/zygisksu/module.prop 2>/dev/null)"
echo "ZN_DIR=$( [ -d /data/adb/modules/zygisksu ] && echo modules || echo none )"
echo "ZN_UPD=$( [ -d /data/adb/modules_update/zygisksu ] && echo pending || echo none )"
echo "ZN_CTX=$(ls /data/adb/zygisksu/ 2>/dev/null | tr '\n' ',' )"
echo "ZN_UNIX=$(cat /proc/net/unix 2>/dev/null | grep -ci 'zygisk')"
echo "LSPD_CNT=$(ps -A -o PID,NAME 2>/dev/null | grep -ci '[l]spd')"
echo "LSPD_LINE=$(ps -A -o PID,NAME 2>/dev/null | grep -i '[l]spd' | head -1)"
echo "LSP_MOD=$(grep -m1 '^version=' /data/adb/modules/zygisk_lsposed/module.prop 2>/dev/null)"
echo "LSP_UPD=$( [ -d /data/adb/modules_update/zygisk_lsposed ] && echo pending || echo none )"
echo "ZYG_SW=$(magisk --sqlite "SELECT value FROM settings WHERE key='zygisk'" 2>/dev/null)"
echo "LSP_UNIX=$(cat /proc/net/unix 2>/dev/null | grep -ci 'lsp')"
echo "CRASH_TOTAL=$(ls /data/adb/lspd/log/daemon-*-crash-*.log 2>/dev/null | wc -l)"
echo "CRASH_LATEST=$(ls -t /data/adb/lspd/log/daemon-*-crash-*.log 2>/dev/null | head -1)"
SS=$(pidof system_server)
[ -n "$SS" ] && echo "SS_INJ=$(grep -ic lsposed /proc/$SS/maps 2>/dev/null)"
UI=$(pidof com.android.systemui)
[ -n "$UI" ] && echo "UI_INJ=$(grep -ic lsposed /proc/$UI/maps 2>/dev/null)"
echo "END=1"
'@

$tmp = Join-Path $env:TEMP ("lsp_probe_" + [guid]::NewGuid().ToString('N').Substring(0, 8) + ".sh")
[IO.File]::WriteAllText($tmp, ($probe -replace "`r`n", "`n"), (New-Object Text.UTF8Encoding($false)))
& $Adb -s $Serial push $tmp /data/local/tmp/_lsp_probe.sh | Out-Null
$raw = (& $Adb -s $Serial shell 'su -c "sh /data/local/tmp/_lsp_probe.sh; rm -f /data/local/tmp/_lsp_probe.sh"' 2>&1) -join "`n"
Remove-Item $tmp -Force

# ---------- 解析 ----------
$kv = @{}
foreach ($line in ($raw -split "`n")) {
    if ($line -match '^([A-Z_]+)=(.*)$') { $kv[$Matches[1]] = $Matches[2].Trim() }
}
if (-not $kv.ContainsKey('END')) {
    Write-Host "探针未跑完，原始输出：" -ForegroundColor Red
    Write-Host $raw
    return
}

function N { param($k, $d = -1) if ($kv.ContainsKey($k) -and $kv[$k] -match '^-?\d+$') { [int]$kv[$k] } else { $d } }
function S { param($k, $d = '') if ($kv.ContainsKey($k)) { $kv[$k] } else { $d } }

$rows = [System.Collections.Generic.List[object]]::new()

# 1) 开机时刻
$upSec = N 'UP' 0; $nowEp = [int64](N 'NOW' 0)
$bootAt = if ($nowEp -gt 0) { (Get-Date '1970-01-01').AddSeconds($nowEp - $upSec).ToLocalTime() } else { $null }
$rows.Add([pscustomobject]@{ 项目 = '开机时刻'; 值 = if ($bootAt) { $bootAt.ToString('yyyy-MM-dd HH:mm:ss') } else { '未知' }; 判定 = if ($upSec -lt 900) { '刚重启' } else { "已运行 $([math]::Round($upSec/60)) 分钟" } })

# 2) Zygisk Next 是否接管
$znCnt = N 'ZYGISKD_CNT' 0
$rows.Add([pscustomobject]@{ 项目 = 'Zygisk Next 守护'; 值 = "zygiskd $znCnt 个  $(S 'ZYGISKD_LINE')"; 判定 = if ($znCnt -gt 0) { 'OK 已启动' } else { 'FAIL 未启动' } })
$rows.Add([pscustomobject]@{ 项目 = 'Zygisk Next 模块'; 值 = "$(S 'ZN_MOD')  目录=$(S 'ZN_DIR') 待替换=$(S 'ZN_UPD')"; 判定 = if ((S 'ZN_MOD') -match '1\.5\.3' -and (S 'ZN_DIR') -eq 'modules') { 'OK 已生效' } else { '未生效（重启后才 merge）' } })
$rows.Add([pscustomobject]@{ 项目 = 'zygote 里的 Zygisk Next'; 值 = "$(S 'ZYGOTE_ZN') 条映射"; 判定 = if ((N 'ZYGOTE_ZN' 0) -gt 0) { 'OK 已注入' } else { 'FAIL 未注入' } })
$rows.Add([pscustomobject]@{ 项目 = 'Zygisk Next socket/上下文'; 值 = "unix=$(S 'ZN_UNIX')  ctx=$(S 'ZN_CTX')"; 判定 = if ((N 'ZN_UNIX' 0) -gt 0 -or (S 'ZN_CTX') -ne '') { 'OK' } else { 'WARN 无' } })

# 3) LSPosed 注入（最关键）
$inj = N 'ZYGOTE_INJ' -1
$rows.Add([pscustomobject]@{ 项目 = 'zygote 注入 LSPosed'; 值 = "$inj 条映射（zygote pid=$(S 'ZYGOTE_PID')）"; 判定 = if ($inj -gt 0) { 'OK' } else { 'FAIL 仍未注入' } })
$lspUnix = N 'LSP_UNIX' 0
$rows.Add([pscustomobject]@{ 项目 = 'lspbridge socket'; 值 = "$lspUnix 条"; 判定 = if ($lspUnix -gt 0) { 'OK 桥接已建立' } else { 'FAIL 无桥接' } })

# 4) lspd 守护
$lspdCnt = N 'LSPD_CNT' 0
$rows.Add([pscustomobject]@{ 项目 = 'lspd 守护进程'; 值 = if ($lspdCnt -gt 0) { (S 'LSPD_LINE') } else { '不在' }; 判定 = if ($lspdCnt -gt 0) { 'OK' } else { 'FAIL' } })

# 5) 崩溃日志（区分本次开机前后）
$crashTotal = N 'CRASH_TOTAL' 0
$crashLatest = S 'CRASH_LATEST'
$latestTime = $null
if ($crashLatest -match 'crash-(\d{10,})') { $latestTime = (Get-Date '1970-01-01').AddSeconds([int64]$Matches[1]).ToLocalTime() }
$newCrash = ($latestTime -and $bootAt -and $latestTime -gt $bootAt)
$rows.Add([pscustomobject]@{ 项目 = 'lspd 崩溃日志'; 值 = "累计 $crashTotal 份$(if($latestTime){'，最新 ' + $latestTime.ToString('HH:mm:ss')})"; 判定 = if ($newCrash) { 'FAIL 本次开机后仍崩' } elseif ($crashTotal -gt 0) { 'OK 均为历史（重启前）' } else { 'OK 无崩溃' } })

# 6) 系统进程注入
$ssInj = N 'SS_INJ' -1; $uiInj = N 'UI_INJ' -1
$rows.Add([pscustomobject]@{ 项目 = 'system_server / SystemUI'; 值 = "system_server=$(if($ssInj -ge 0){$ssInj}else{'-'})  SystemUI=$(if($uiInj -ge 0){$uiInj}else{'-'})"; 判定 = if ($ssInj -gt 0 -or $uiInj -gt 0) { 'OK' } else { 'WARN 看具体作用域' } })

# 7) 状态位
$rows.Add([pscustomobject]@{ 项目 = '内置 Zygisk 开关'; 值 = "$(S 'ZYG_SW')"; 判定 = if ((S 'ZYG_SW') -eq '0') { 'OK 已让位' } else { 'WARN 仍为 1' } })
$rows.Add([pscustomobject]@{ 项目 = 'LSPosed 模块'; 值 = "$(S 'LSP_MOD')  待替换=$(S 'LSP_UPD')"; 判定 = if ((S 'LSP_UPD') -eq 'none') { 'OK 已替换' } else { '待确认' } })

$rows | Format-Table -AutoSize -Wrap

# ---------- 结论 ----------
$fail = @($rows | Where-Object { $_.判定 -like 'FAIL*' })
$warn = @($rows | Where-Object { $_.判定 -like 'WARN*' })
if ($fail.Count -eq 0) {
    Write-Host "`n结论：Zygisk Next 接管 + LSPosed 注入 + lspd 存活，全部到位。" -ForegroundColor Green
    Write-Host "下一步：& pwsh -NoProfile -File 'E:\M500\01_模块与工具\M500全栈自检.ps1' -SkipInject" -ForegroundColor Green
} else {
    Write-Host "`n结论：$($fail.Count) 项 FAIL —— " -ForegroundColor Red
    foreach ($f in $fail) {
        $hint = switch -Wildcard ($f.项目) {
            '*Zygisk Next 守护*' { 'zygiskd 没起来，看 /cache/magisk.log 里 zygisksu 的 post-fs-data 输出' }
            '*zygote 里的 Zygisk Next*' { '注入失败，多半是内核 ptrace 受限或 ROM 不兼容' }
            '*注入 LSPosed*' { 'Zygisk Next 没加载 LSPosed so，看 /data/adb/zygisksu/ 日志' }
            '*lspbridge*' { '桥接没建立，等同未注入' }
            '*lspd*' { '若 zygote 已注入而 lspd 仍崩，查最新 crash log 偏移' }
            default { '按项目名对应排查' }
        }
        Write-Host "  - $($f.项目)：$hint" -ForegroundColor Yellow
    }
}
if ($warn.Count -gt 0) { Write-Host "`n另有 $($warn.Count) 项 WARN（不阻断）" -ForegroundColor Yellow }
