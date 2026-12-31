# 自检灵敏度验证（故障注入 / mutation testing 的落地版）
#
# 做的事：故意往设备上注入 5 种真实、可自动恢复的故障，然后跑 M500 自检 App，
#        读它落盘的结果文本，逐项比对「该抓的是不是抓到了」「不该报的是不是没报」，
#        最后自动恢复现场并复跑一次确认回到全绿。
#
# 为什么需要它：检查项存在 ≠ 检查项有效。业界用 mutation testing 衡量测试集的
# 真实杀伤力（注入小故障看能否被发现，没被发现的就是盲区）。这个脚本就是那套
# 思路在这台机器上的可执行版本。
#
# 用法：
#   .\自检灵敏度验证.ps1                # 完整流程（注入→验证→恢复→复验）
#   .\自检灵敏度验证.ps1 -RestoreOnly   # 只恢复现场（上次中断、设备状态不对时用）
#   .\自检灵敏度验证.ps1 -NoRestore     # 只注入不恢复（手动排查用，记得随后 -RestoreOnly）
#   .\自检灵敏度验证.ps1 -SkipVerify    # 跳过最后的复验复跑

param(
    [string]$Adb    = 'C:\Users\KingT\AppData\Local\Android\Sdk\platform-tools\adb.exe',
    [string]$Serial = '?',
    [int]$WaitSeconds = 16,
    [switch]$RestoreOnly,
    [switch]$NoRestore,
    [switch]$SkipVerify
)

$ErrorActionPreference = 'Stop'
$enc = New-Object System.Text.UTF8Encoding($false)

$PKG      = 'com.kingtaooooo.m500.selfcheck'
$ACT      = "$PKG/.SelfCheckActivity"
$REPORT   = '/data/local/tmp/.selfcheck_last.txt'
$TIMELINE = '/data/adb/m500logs/电池时间线.log'

function A { param([string[]]$a) & $Adb -s $Serial @a }
function DJ {
    param([string]$cmd)
    $o = A @('shell', "su -c `"$cmd`"")
    if ($null -eq $o) { return '' }
    return (($o -join "`n")).Trim()
}

# 跑「会拉起常驻守护」的设备端脚本时不能用普通调用：子进程继承 stdout，
# adb shell 永远不返回（这台机器的老毛病）。改成后台起 adb + 轮询状态文件，
# 脚本写了 DONE 就 Kill 掉那个 adb 进程。
function Invoke-SuDetached {
    param([string]$Cmd, [string]$StateFile, [int]$TimeoutSec = 30)
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $Adb
    $psi.Arguments = "-s `"$Serial`" shell su -c `"$Cmd`""
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $p = [System.Diagnostics.Process]::Start($psi)
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $done = $false
    while ($sw.Elapsed.TotalSeconds -lt $TimeoutSec) {
        Start-Sleep -Milliseconds 500
        $t = (A @('shell', "su -c `"cat $StateFile 2>/dev/null`"") -join '')
        if ($t -match 'DONE') { $done = $true; break }
    }
    try { if (-not $p.HasExited) { $p.Kill() } } catch { }
    return $done
}

# ---------------------------------------------------------------- 设备端脚本

$injectSh = @'
#!/system/bin/sh
# 故障注入：5 种真实可恢复的故障，用来验证自检 App 的检出率
TS=$1
L=/data/local/tmp/inject_state.txt
: > $L

# 1) 模块被禁用（stability_fix 是一次性模块，禁用不影响正在运行的东西）
touch /data/adb/modules/m500_stability_fix/disable
echo "1 disable: $(ls /data/adb/modules/m500_stability_fix/disable 2>/dev/null)" >> $L

# 2) kill 掉 chgstate 整个进程组，制造「目录在但没在干活」
n=0
for pid in $(ps -A -o PID,ARGS | awk '/service\.sh/ {print $1}'); do
  c=$(readlink /proc/$pid/cwd 2>/dev/null)
  case "$c" in */m500_chgstate) kill -9 $pid 2>/dev/null; n=$((n+1)) ;; esac
done
echo "2 killed chgstate procs: $n" >> $L

# 3) 白名单应用被别人设成 ignore
cmd appops set com.ss.android.ugc.aweme RUN_ANY_IN_BACKGROUND ignore
echo "3 aweme: $(cmd appops get com.ss.android.ugc.aweme RUN_ANY_IN_BACKGROUND | head -1)" >> $L

# 4) 模块目录里留一个备份残留
touch /data/adb/modules/m500_audio_rate/service.sh.bak
echo "4 bak: $(ls /data/adb/modules/m500_audio_rate/service.sh.bak)" >> $L

# 5) 电池时间线推到 96 小时前（超过 72h 阈值）。toybox 的 date 不认 "96 hours ago"，
#    所以由 PC 端算好 MMDDhhmm 传进来。
T="/data/adb/m500logs/电池时间线.log"
[ -n "$TS" ] && touch -t "$TS" "$T"
echo "5 timeline age_h: $(( ($(date +%s) - $(stat -c %Y "$T")) / 3600 ))" >> $L

echo DONE
'@

$restoreSh = @'
#!/system/bin/sh
# 撤销故障注入，恢复现场
L=/data/local/tmp/restore_state.txt
: > $L

rm -f /data/adb/modules/m500_stability_fix/disable
echo "1 disable removed: $([ -e /data/adb/modules/m500_stability_fix/disable ] && echo NO || echo yes)" >> $L

cmd appops set com.ss.android.ugc.aweme RUN_ANY_IN_BACKGROUND allow
echo "3 aweme: $(cmd appops get com.ss.android.ugc.aweme RUN_ANY_IN_BACKGROUND | head -1)" >> $L

rm -f /data/adb/modules/m500_audio_rate/service.sh.bak
echo "4 bak removed: $([ -e /data/adb/modules/m500_audio_rate/service.sh.bak ] && echo NO || echo yes)" >> $L

T="/data/adb/m500logs/电池时间线.log"
touch "$T"
echo "5 timeline age_h: $(( ($(date +%s) - $(stat -c %Y "$T")) / 3600 ))" >> $L

DST=/data/adb/modules/m500_chgstate
# 幂等：已经在跑就不再启动。这个脚本会被反复执行（-RestoreOnly 救场），
# 不判一下就会把守护重复拉起（实测跑两次变成 6 个进程）。
n=0
for pid in $(ps -A -o PID,ARGS | awk '/service\.sh/ {print $1}'); do
  c=$(readlink /proc/$pid/cwd 2>/dev/null)
  case "$c" in */m500_chgstate) n=$((n+1)) ;; esac
done
if [ "$n" -gt 0 ]; then
  echo "2 chgstate already running: $n（未重复启动）" >> $L
else
  rm -f "$DST/.running"
  ( cd "$DST" && setsid sh ./service.sh >/dev/null 2>&1 </dev/null & )
  sleep 3
  n=0
  for pid in $(ps -A -o PID,ARGS | awk '/service\.sh/ {print $1}'); do
    c=$(readlink /proc/$pid/cwd 2>/dev/null)
    case "$c" in */m500_chgstate) n=$((n+1)) ;; esac
  done
  echo "2 chgstate procs back: $n" >> $L
fi
echo DONE
'@

function Push-DeviceScripts {
    $d = Join-Path $env:TEMP 'scsens'
    New-Item -ItemType Directory -Force $d | Out-Null
    $pi = Join-Path $d 'inject.sh'
    $pr = Join-Path $d 'restore.sh'
    [IO.File]::WriteAllText($pi, ($injectSh  -replace "`r`n", "`n"), $enc)
    [IO.File]::WriteAllText($pr, ($restoreSh -replace "`r`n", "`n"), $enc)
    A @('push', $pi, '/data/local/tmp/') | Out-Null
    A @('push', $pr, '/data/local/tmp/') | Out-Null
}

# ---------------------------------------------------------------- 自检 App 驱动

function Invoke-SelfCheck {
    # 必须 force-stop：am start 对已在栈顶的 Activity 只做「提到前台」，不会重跑检查
    A @('shell', "am force-stop $PKG") | Out-Null
    Start-Sleep -Milliseconds 600
    A @('shell', "am start -n $ACT") | Out-Null
    Start-Sleep -Seconds $WaitSeconds
}

function Read-Report {
    $local = Join-Path $env:TEMP 'selfcheck_last.txt'
    Remove-Item $local -ErrorAction SilentlyContinue
    A @('pull', $REPORT, $local) 2>&1 | Out-Null
    if (-not (Test-Path $local)) { throw "拉不到 $REPORT —— App 可能没跑起来或没拿到 root" }
    $lines = Get-Content -LiteralPath $local -Encoding UTF8
    Remove-Item $local -ErrorAction SilentlyContinue
    $map = @{}
    $meta = @{}
    foreach ($l in $lines) {
        if ($l -match '^(TIME|SUMMARY)=(.*)$') { $meta[$Matches[1]] = $Matches[2]; continue }
        if ($l -match '^(OK|WARN|FAIL)\|([^|]+)\|(.*)$') {
            $map[$Matches[2]] = [pscustomobject]@{ Level = $Matches[1]; Detail = $Matches[3] }
        }
    }
    return [pscustomobject]@{ Meta = $meta; Items = $map }
}

# ---------------------------------------------------------------- 主流程

if (-not (Test-Path $Adb)) { throw "找不到 adb：$Adb" }
$state = (A @('get-state') -join '').Trim()
if ($state -ne 'device') { throw "adbd 状态是「$state」不是 device，先确认 USB/无线连接" }

Push-DeviceScripts

if ($RestoreOnly) {
    Invoke-SuDetached -Cmd 'sh /data/local/tmp/restore.sh' -StateFile '/data/local/tmp/restore_state.txt' | Out-Null
    $st = (DJ "cat /data/local/tmp/restore_state.txt") -split "`n"
    Write-Host "恢复结果：" -ForegroundColor Cyan
    $st | Where-Object { $_.Trim() } | ForEach-Object { Write-Host "  $_" }
    DJ "rm -f /data/local/tmp/inject.sh /data/local/tmp/restore.sh /data/local/tmp/inject_state.txt /data/local/tmp/restore_state.txt" | Out-Null
    exit 0
}

# 记下原来的常亮设置，结束时还原
$stayOrig = (A @('shell', 'settings get global stay_on_while_plugged_in') -join '').Trim()
A @('shell', 'settings put global stay_on_while_plugged_in 7') | Out-Null

# 唤醒并解锁：单发 WAKEUP + 一次快滑不够，按本机实测的顺序来
A @('shell', 'input keyevent 224') | Out-Null
Start-Sleep -Milliseconds 900
A @('shell', 'wm dismiss-keyguard') | Out-Null
Start-Sleep -Milliseconds 1300
A @('shell', 'input swipe 360 1150 360 320 400') | Out-Null
Start-Sleep -Milliseconds 1200

# ---- 注入
$ts = (Get-Date).AddHours(-96).ToString('MMddHHmm')
Write-Host "`n[1/4] 注入 5 种故障（时间线时间戳 $ts）..." -ForegroundColor Yellow
DJ "sh /data/local/tmp/inject.sh $ts" | Out-Null
$inj = (DJ "cat /data/local/tmp/inject_state.txt") -split "`n"
$inj | Where-Object { $_.Trim() } | ForEach-Object { Write-Host "      $_" -ForegroundColor DarkGray }

# ---- 验证
Write-Host "[2/4] 跑自检 App，读结果..." -ForegroundColor Yellow
Invoke-SelfCheck
$r = Read-Report
Write-Host ("      检查时间 {0}｜{1}" -f $r.Meta['TIME'], $r.Meta['SUMMARY']) -ForegroundColor DarkGray

$expect = @(
    [pscustomobject]@{ Name = 'Magisk 模块';       Level = 'FAIL'; Must = 'm500_stability_fix'; What = '模块被禁用（touch disable）' }
    [pscustomobject]@{ Name = '模块进程活性';      Level = 'FAIL'; Must = 'm500_chgstate';       What = '守护进程被杀（目录还在）' }
    [pscustomobject]@{ Name = '后台限制白名单';    Level = 'FAIL'; Must = 'ss.android.ugc.aweme';What = '白名单应用被设 ignore' }
    [pscustomobject]@{ Name = '模块目录整洁';      Level = 'WARN'; Must = 'service.sh.bak';     What = '模块目录留备份残留' }
    [pscustomobject]@{ Name = '电池事件时间线';    Level = 'WARN'; Must = '72';                 What = '时间线 96 小时没更新' }
)

$rows = @()
$hit = 0
foreach ($e in $expect) {
    $got = $r.Items[$e.Name]
    $ok = $false
    if ($got) {
        $ok = ($got.Level -eq $e.Level) -and ($got.Detail -like "*$($e.Must)*")
    }
    if ($ok) { $hit++ }
    $rows += [pscustomobject]@{
        注入的故障 = $e.What
        检查项     = $e.Name
        期望       = $e.Level
        实际       = if ($got) { $got.Level } else { '（缺项）' }
        结论       = if ($ok) { '抓到' } else { '漏检' }
    }
}
Write-Host "`n检出情况：" -ForegroundColor Cyan
$rows | Format-Table -AutoSize | Out-String | Write-Host

# 其余检查项应当全部 OK，报了就说明误报
$fp = @()
foreach ($k in $r.Items.Keys) {
    if ($expect.Name -contains $k) { continue }
    if ($r.Items[$k].Level -ne 'OK') { $fp += "$k=$($r.Items[$k].Level)" }
}
$others = $r.Items.Count - $expect.Count
Write-Host ("检出率 {0}/{1}；其余 {2} 项误报 {3} 项{4}" -f `
    $hit, $expect.Count, $others, $fp.Count, $(if ($fp.Count) { '（' + ($fp -join '、') + '）' } else { '' })) -ForegroundColor $(if ($hit -eq $expect.Count -and $fp.Count -eq 0) { 'Green' } else { 'Red' })

# ---- 恢复
if (-not $NoRestore) {
    Write-Host "[3/4] 恢复现场..." -ForegroundColor Yellow
    Invoke-SuDetached -Cmd 'sh /data/local/tmp/restore.sh' -StateFile '/data/local/tmp/restore_state.txt' | Out-Null
    $rs = (DJ "cat /data/local/tmp/restore_state.txt") -split "`n"
    $rs | Where-Object { $_.Trim() } | ForEach-Object { Write-Host "      $_" -ForegroundColor DarkGray }

    if (-not $SkipVerify) {
        Write-Host "[4/4] 复跑一次，确认回到全绿..." -ForegroundColor Yellow
        Invoke-SelfCheck
        $r2 = Read-Report
        $bad = @()
        foreach ($k in $r2.Items.Keys) { if ($r2.Items[$k].Level -ne 'OK') { $bad += "$k=$($r2.Items[$k].Level)" } }
        Write-Host ("      {0}｜{1}" -f $r2.Meta['TIME'], $r2.Meta['SUMMARY']) -ForegroundColor DarkGray
        if ($bad.Count -eq 0) {
            Write-Host "      复验：全部通过，现场干净" -ForegroundColor Green
        } else {
            Write-Host ("      复验：仍有未通过项 —— {0}" -f ($bad -join '、')) -ForegroundColor Red
        }
    }
} else {
    Write-Host "`n[3/4] 已跳过恢复（-NoRestore）。排查完请执行：.\自检灵敏度验证.ps1 -RestoreOnly" -ForegroundColor Red
}

# ---- 收尾：还原常亮设置、熄屏、清设备端临时文件
$stayBack = if ($stayOrig -match '^\d+$') { $stayOrig } else { '0' }
A @('shell', "settings put global stay_on_while_plugged_in $stayBack") | Out-Null
A @('shell', 'input keyevent KEYCODE_HOME') | Out-Null
DJ "rm -f /data/local/tmp/inject.sh /data/local/tmp/restore.sh /data/local/tmp/inject_state.txt /data/local/tmp/restore_state.txt" | Out-Null
A @('shell', 'input keyevent KEYCODE_SLEEP') | Out-Null
Remove-Item (Join-Path $env:TEMP 'scsens') -Recurse -Force -ErrorAction SilentlyContinue
Write-Host "`n完成。" -ForegroundColor Cyan
