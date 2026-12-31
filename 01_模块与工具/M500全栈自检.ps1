<#
M500 全栈自检 v1.0

一条命令跑完四段，出一份可归档的报告：

  段 1 静态：模块源码层面（shellcheck / 换行 / BOM / module.prop / 版本一致 / 硬编码路径 / 备份残留 / sepolicy）
  段 2 状态：设备端 14 项（跑自检 App，读它落盘的文本，不靠截图）
  段 3 功能：不看进程在不在，看活儿干没干成 ——
           调优 13 个内核值是否还在模块声明的值上、充电物理属性与 sysfs 是否一致、
           亮屏时网络有没有被漏放、电池时间线能不能解析、zram 是否在用、Doze 是否开着
  段 4 注入：故意弄坏 5 处，看段 2 能不能抓到（检出率），自动恢复并复验

为什么分这四段：静态只能说明「写对了」，状态只能说明「东西在」，功能才能说明「真的管用」，
注入才能说明「前几段抓得住」。四段都过，才算这机器是健康的。

用法：
  pwsh -File .\M500全栈自检.ps1                # 全跑
  pwsh -File .\M500全栈自检.ps1 -SkipInject     # 跳过故障注入（快，约 1 分钟）
  pwsh -File .\M500全栈自检.ps1 -SkipStatic     # 只查设备侧

产出：
  E:\M500\01_模块与工具\自检报告\M500自检报告_yyyyMMdd_HHmm.md
  E:\M500\01_模块与工具\自检报告\自检趋势.csv   （每次追加一行，用来看有没有慢慢劣化）
#>

param(
    [string]$Adb    = 'C:\Users\KingT\AppData\Local\Android\Sdk\platform-tools\adb.exe',
    [string]$Serial = '?',
    [string]$Root   = 'E:\M500\01_模块与工具',
    [string]$ReportDir = 'E:\M500\01_模块与工具\自检报告',
    [int]$WaitSeconds = 16,
    [switch]$SkipStatic,
    [switch]$SkipState,
    [switch]$SkipFunc,
    [switch]$SkipContract,
    [switch]$SkipInject
)

$ErrorActionPreference = 'Stop'
$enc = New-Object System.Text.UTF8Encoding($false)
$PKG    = 'com.kingtaooooo.m500.selfcheck'
$ACT    = "$PKG/.SelfCheckActivity"
$REPORT = '/data/local/tmp/.selfcheck_last.txt'

function A { param([string[]]$a) & $Adb -s $Serial @a }
function DJ {
    param([string]$cmd)
    $o = A @('shell', "su -c `"$cmd`"")
    if ($null -eq $o) { return '' }
    return (($o -join "`n")).Trim()
}

$t0 = Get-Date
New-Item -ItemType Directory -Force $ReportDir | Out-Null

if (-not (Test-Path $Adb)) { throw "找不到 adb：$Adb" }

# 设备选择：优先 USB（插着线最稳），其次无线端点；命令行显式 -Serial 且连得上时不动它。
function Resolve-M500 {
    $list = (& $Adb devices) | Select-String '\s+device$' | ForEach-Object { ($_ -split '\s+')[0] }
    $usb = @($list | Where-Object { $_ -notmatch ':' })
    $net = @($list | Where-Object { $_ -match ':' })
    foreach ($t in ($usb + $net)) {
        $m = (& $Adb -s $t shell getprop ro.product.model 2>$null) -join ''
        if ($m -match 'M500') { return $t }
    }
    return $null
}

$state = (A @('get-state') -join '').Trim()
if ($state -ne 'device') {
    $auto = Resolve-M500
    if ($auto) {
        Write-Host "「$Serial」连不上，自动改用 $auto" -ForegroundColor Yellow
        $Serial = $auto
        $state = (A @('get-state') -join '').Trim()
    }
}
if ($state -ne 'device') { throw "adbd 状态是「$state」不是 device" }

# ============================================================ 段 1 静态
$sec1 = [ordered]@{}
if (-not $SkipStatic) {
    Write-Host "[1/5] 静态：模块源码..." -ForegroundColor Yellow
    $sc = Join-Path $Root '模块自检.ps1'
    if (Test-Path $sc) {
        $out = & pwsh -NoProfile -File $sc -Root $Root 2>&1 | ForEach-Object { "$_" }
        $line = $out | Select-String '=== 汇总：(\d+) 项需处理 / (\d+) 项警告 / (\d+) 项提示 ==='
        if ($line) {
            $sec1.问题 = [int]$line.Matches[0].Groups[1].Value
            $sec1.警告 = [int]$line.Matches[0].Groups[2].Value
            $sec1.提示 = [int]$line.Matches[0].Groups[3].Value
        } else {
            $sec1.问题 = -1; $sec1.警告 = -1; $sec1.提示 = -1
        }
        $sec1.明细 = $out
        Write-Host ("      问题 {0} / 警告 {1} / 提示 {2}" -f $sec1.问题, $sec1.警告, $sec1.提示) -ForegroundColor DarkGray
    } else {
        $sec1.问题 = -1; $sec1.警告 = -1; $sec1.提示 = -1
        $sec1.明细 = @("找不到 模块自检.ps1")
        Write-Host "      找不到 模块自检.ps1，本段跳过" -ForegroundColor Red
    }
}

# ============================================================ 段 1b 签名
# 自制 APK 一律 AOSP 公开 testkey；构建脚本里若又写回 m500.p12 / 自建 jks，
# 打出来的包与已装版本签名不符，-r 覆盖安装会报"应用未安装"。这里一并卡住。
$secS = [ordered]@{}
if (-not $SkipStatic) {
    Write-Host "[1b] 签名：自制 APK 与构建脚本..." -ForegroundColor Yellow
    $sg = Join-Path $Root 'M500签名自检.ps1'
    if (Test-Path $sg) {
        $so = & pwsh -NoProfile -File $sg -Root $Root -Quiet 2>&1 | ForEach-Object { "$_" }
        $sl = $so | Select-String '=== 汇总：核对自制 APK (\d+) 个（跳过外部 (\d+) 个），问题 (\d+) 项'
        if ($sl) {
            $secS.核对 = [int]$sl.Matches[0].Groups[1].Value
            $secS.跳过 = [int]$sl.Matches[0].Groups[2].Value
            $secS.问题 = [int]$sl.Matches[0].Groups[3].Value
            Write-Host ("      核对 {0} 个，问题 {1} 项" -f $secS.核对, $secS.问题) -ForegroundColor DarkGray
        } else {
            $secS.核对 = -1; $secS.问题 = -1
        }
        $secS.明细 = $so
    } else {
        $secS.核对 = -1; $secS.问题 = -1
        $secS.明细 = @("找不到 M500签名自检.ps1")
        Write-Host "      找不到 M500签名自检.ps1，本段跳过" -ForegroundColor Red
    }
}

# ============================================================ 设备唤醒（段 2/3 需要）
$stayOrig = (A @('shell', 'settings get global stay_on_while_plugged_in') -join '').Trim()
A @('shell', 'settings put global stay_on_while_plugged_in 7') | Out-Null
A @('shell', 'input keyevent 224') | Out-Null
Start-Sleep -Milliseconds 900
A @('shell', 'wm dismiss-keyguard') | Out-Null
Start-Sleep -Milliseconds 1300
A @('shell', 'input swipe 360 1150 360 320 400') | Out-Null
Start-Sleep -Milliseconds 1200

# ============================================================ 段 2 状态
$sec2 = [ordered]@{}
if (-not $SkipState) {
    Write-Host "[2/5] 状态：跑自检 App..." -ForegroundColor Yellow
    A @('shell', "am force-stop $PKG") | Out-Null
    Start-Sleep -Milliseconds 600
    A @('shell', "am start -n $ACT") | Out-Null
    Start-Sleep -Seconds $WaitSeconds
    $local = Join-Path $env:TEMP 'full_last.txt'
    Remove-Item $local -ErrorAction SilentlyContinue
    A @('pull', $REPORT, $local) 2>&1 | Out-Null
    if (Test-Path $local) {
        $lines = Get-Content -LiteralPath $local -Encoding UTF8
        Remove-Item $local -ErrorAction SilentlyContinue
        $sec2.时间 = ($lines | Where-Object { $_ -match '^TIME=' }) -replace '^TIME=', ''
        $sec2.汇总 = ($lines | Where-Object { $_ -match '^SUMMARY=' }) -replace '^SUMMARY=', ''
        $sec2.项 = @()
        foreach ($l in $lines) {
            if ($l -match '^(OK|WARN|FAIL)\|([^|]+)\|(.*)$') {
                $sec2.项 += [pscustomobject]@{ 等级 = $Matches[1]; 名称 = $Matches[2]; 详情 = $Matches[3] }
            }
        }
        $ok = ($sec2.项 | Where-Object { $_.等级 -eq 'OK' }).Count
        $wn = ($sec2.项 | Where-Object { $_.等级 -eq 'WARN' }).Count
        $fl = ($sec2.项 | Where-Object { $_.等级 -eq 'FAIL' }).Count
        $sec2.通过 = $ok; $sec2.注意 = $wn; $sec2.异常 = $fl
        Write-Host ("      {0}（通过 {1} / 注意 {2} / 异常 {3}）" -f $sec2.汇总, $ok, $wn, $fl) -ForegroundColor DarkGray
    } else {
        $sec2.通过 = -1; $sec2.注意 = -1; $sec2.异常 = -1
        $sec2.汇总 = '拉不到结果文本'
        Write-Host "      拉不到 $REPORT" -ForegroundColor Red
    }
}

# ============================================================ 基线对比
# 单次全绿说明不了什么，"这次和上次全绿比，有没有哪项退化了"才说明问题。
# 基线只在全绿时刷新，所以任何一次退化都会被下一次运行照出来。
$secB = $null
$baseFile = Join-Path $ReportDir '自检基线.json'
if ($sec2.项 -and $sec2.项.Count -gt 0) {
    $curLv = [ordered]@{}
    foreach ($i in $sec2.项) { $curLv[$i.名称] = $i.等级 }
    $curNum = [ordered]@{}
    $get = { param($n) $sec2.项 | Where-Object { $_.名称 -eq $n } | Select-Object -First 1 }
    $md = & $get 'Magisk 模块'
    $cvd = & $get '模块契约值'
    $whd = & $get '后台限制白名单'
    $apd = & $get '自制 App'
    if ($md -and $md.详情 -match '(\d+) 个模块') { $curNum['模块总数'] = [int]$Matches[1] }
    if ($md -and $md.详情 -match '(\d+) 个启用且带契约') { $curNum['受检模块'] = [int]$Matches[1] }
    if ($cvd -and $cvd.详情 -match '契约断言 (\d+) 条') { $curNum['契约断言'] = [int]$Matches[1] }
    if ($whd -and $whd.详情 -match '白名单 (\d+) 个') { $curNum['白名单应用'] = [int]$Matches[1] }
    if ($apd -and $apd.详情 -match '现扫到 (\d+) 个') { $curNum['自制App'] = [int]$Matches[1] }

    $newBad = @(); $newItems = @(); $numChg = @(); $baselineTime = ''
    $lvRank = @{ 'OK' = 0; 'WARN' = 1; 'FAIL' = 2 }
    if (Test-Path -LiteralPath $baseFile) {
        try {
            $old = Get-Content -LiteralPath $baseFile -Raw -Encoding UTF8 | ConvertFrom-Json
            $baselineTime = $old.time
            foreach ($k in $curLv.Keys) {
                $p = $old.items.PSObject.Properties[$k]
                $olv = if ($p) { [string]$p.Value } else { '' }
                if ($olv -eq '') {
                    # 新增的检查项不是退化。它本次不合格的话会自己让"异常"计数变红，不用在这里算。
                    $newItems += $k
                } elseif ($lvRank[$olv] -lt $lvRank[$curLv[$k]]) {
                    $newBad += "$k（$olv → $($curLv[$k])）"
                }
            }
            foreach ($pn in $old.items.PSObject.Properties.Name) {
                if (-not $curLv.Contains($pn)) { $newItems += "$pn（本次没有这一项）" }
            }
            foreach ($k in $curNum.Keys) {
                $p = $old.numbers.PSObject.Properties[$k]
                if ($p -and [int]$p.Value -ne $curNum[$k]) { $numChg += "$k：$($p.Value) → $($curNum[$k])" }
            }
        } catch {
            $newBad += "基线文件读不了（$($_.Exception.Message)），本次按无基线处理"
        }
    }
    $secB = [pscustomobject]@{
        有基线 = ($baselineTime -ne ''); 基线时间 = $baselineTime
        新增异常 = $newBad; 新增项 = $newItems; 已恢复 = @(); 数字变化 = $numChg
    }
    if ($secB.有基线) {
        if ($newBad.Count -eq 0 -and $numChg.Count -eq 0 -and $newItems.Count -eq 0) {
            Write-Host "      与基线一致，没有退化" -ForegroundColor DarkGray
        } else {
            foreach ($x in $newBad) { Write-Host "        退化：$x" -ForegroundColor Red }
            foreach ($x in $numChg) { Write-Host "        数字变化：$x" -ForegroundColor Yellow }
            foreach ($x in $newItems) { Write-Host "        新增检查项（不算退化）：$x" -ForegroundColor DarkGray }
        }
    } else {
        Write-Host "      还没有基线，这次全绿的话就建立基线" -ForegroundColor DarkGray
    }
    # 只在全绿时刷新基线，否则退化就被"记住"成正常了
    if ($sec2.异常 -eq 0 -and $sec2.注意 -eq 0) {
        $obj = [ordered]@{ time = $sec2.时间; items = $curLv; numbers = $curNum }
        [IO.File]::WriteAllText($baseFile, ($obj | ConvertTo-Json -Depth 6), (New-Object Text.UTF8Encoding($false)))
    }
}

# ============================================================ 段 3 功能
$sec3 = $null
if (-not $SkipFunc) {
    Write-Host "[3/5] 功能：看活儿干没干成..." -ForegroundColor Yellow
    $probeSh = @'
#!/system/bin/sh
echo "SWAPPINESS=$(cat /proc/sys/vm/swappiness 2>/dev/null)"
echo "VFS=$(cat /proc/sys/vm/vfs_cache_pressure 2>/dev/null)"
echo "DIRTY=$(cat /proc/sys/vm/dirty_ratio 2>/dev/null)"
echo "DIRTYBG=$(cat /proc/sys/vm/dirty_background_ratio 2>/dev/null)"
echo "DIRTYEXP=$(cat /proc/sys/vm/dirty_expire_centisecs 2>/dev/null)"
echo "DIRTYWB=$(cat /proc/sys/vm/dirty_writeback_centisecs 2>/dev/null)"
echo "WMSF=$(cat /proc/sys/vm/watermark_scale_factor 2>/dev/null)"
echo "MFK=$(cat /proc/sys/vm/min_free_kbytes 2>/dev/null)"
echo "GOV0=$(cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null)"
echo "GOV4=$(cat /sys/devices/system/cpu/cpu4/cpufreq/scaling_governor 2>/dev/null)"
echo "SCHED=$(cat /sys/block/mmcblk0/queue/scheduler 2>/dev/null)"
echo "RA=$(cat /sys/block/mmcblk0/queue/read_ahead_kb 2>/dev/null)"
echo "NR=$(cat /sys/block/mmcblk0/queue/nr_requests 2>/dev/null)"
echo "ZRAM=$(cat /sys/block/zram0/disksize 2>/dev/null)"
echo "ZALGO=$(cat /sys/block/zram0/comp_algorithm 2>/dev/null)"
echo "SWAP=$(cat /proc/swaps 2>/dev/null | tail -1 | awk '{print $4}')"
echo "CHG_PROP=$(getprop sys.m500.chg_online)"
echo "CHG_TS=$(cat /sys/class/power_supply/tcpm-source-psy-7-0022/online 2>/dev/null)"
echo "CHG_CH=$(cat /sys/class/power_supply/mp2731-charger/online 2>/dev/null)"
echo "WIFI=$(settings get global wifi_on 2>/dev/null)"
echo "MOBILE=$(settings get global mobile_data 2>/dev/null)"
echo "MKEYS=$(settings list global 2>/dev/null | grep -E '^mobile_data[0-9]+=' | tr '\n' ' ')"
echo "SCREEN=$(dumpsys power 2>/dev/null | grep -m1 mWakefulness | sed 's/.*=//')"
TL=/data/adb/m500logs/电池时间线.log
echo "TL_LINES=$(wc -l < "$TL" 2>/dev/null)"
echo "TL_LAST=$(tail -1 "$TL" 2>/dev/null | grep -c '容量=')"
DI=$(dumpsys deviceidle 2>/dev/null | grep -m1 'mLightEnabled=')
echo "DOZE=$DI"
'@
    $pd = Join-Path $env:TEMP 'fullprobe.sh'
    [IO.File]::WriteAllText($pd, ($probeSh -replace "`r`n", "`n"), $enc)
    A @('push', $pd, '/data/local/tmp/') | Out-Null
    $raw = DJ 'sh /data/local/tmp/fullprobe.sh'
    Remove-Item $pd -ErrorAction SilentlyContinue

    $kv = @{}
    foreach ($l in ($raw -split "`n")) {
        if ($l -match '^([A-Z0-9_]+)=(.*)$') { $kv[$Matches[1]] = $Matches[2].Trim() }
    }

    $chgReal = if ($kv['CHG_TS']) { $kv['CHG_TS'] } else { $kv['CHG_CH'] }
    $expect = @(
        @{ K = 'SWAPPINESS'; Want = '160';   What = 'vm.swappiness' }
        @{ K = 'VFS';        Want = '60';    What = 'vfs_cache_pressure' }
        @{ K = 'DIRTY';      Want = '10';    What = 'dirty_ratio' }
        @{ K = 'DIRTYBG';    Want = '5';     What = 'dirty_background_ratio' }
        @{ K = 'DIRTYEXP';   Want = '1500';  What = 'dirty_expire_centisecs' }
        @{ K = 'DIRTYWB';    Want = '250';   What = 'dirty_writeback_centisecs' }
        @{ K = 'WMSF';       Want = '50';    What = 'watermark_scale_factor' }
        @{ K = 'MFK';        Want = '32768'; What = 'min_free_kbytes' }
        @{ K = 'GOV0';       Want = 'schedutil'; What = 'cpu0 governor' }
        @{ K = 'GOV4';       Want = 'schedutil'; What = 'cpu4 governor' }
        @{ K = 'SCHED';      Want = '[mq-deadline]'; What = 'mmcblk0 IO 调度器' }
        @{ K = 'RA';         Want = '512';   What = 'read_ahead_kb' }
        @{ K = 'NR';         Want = '128';   What = 'nr_requests' }
        @{ K = 'ZALGO';      Want = '[lz4]'; What = 'zram 压缩算法' }
    )

    $rows = @()
    $pass = 0
    foreach ($e in $expect) {
        $got = [string]$kv[$e.K]
        $okFlag = $got.Contains([string]$e.Want)
        if ($okFlag) { $pass++ }
        $rows += [pscustomobject]@{ 断言 = $e.What; 期望 = $e.Want; 实际 = $got; 结果 = if ($okFlag) { 'PASS' } else { 'FAIL' } }
    }
    # zram 容量必须大于 0
    $zramOk = ([int64]$kv['ZRAM'] -gt 0)
    if ($zramOk) { $pass++ }
    $rows += [pscustomobject]@{ 断言 = 'zram 容量'; 期望 = '>0'; 实际 = $kv['ZRAM']; 结果 = if ($zramOk) { 'PASS' } else { 'FAIL' } }
    # swap 在用
    $swapOk = ($kv['SWAP'] -match '^\d+$') -and ([int64]$kv['SWAP'] -gt 0)
    if ($swapOk) { $pass++ }
    $rows += [pscustomobject]@{ 断言 = 'swap 已挂载'; 期望 = '>0 KB'; 实际 = $kv['SWAP']; 结果 = if ($swapOk) { 'PASS' } else { 'FAIL' } }
    # 充电物理属性与 sysfs 一致（chgstate 的成果）
    $chgOk = ($kv['CHG_PROP'] -eq $chgReal) -and ($chgReal -ne '')
    if ($chgOk) { $pass++ }
    $rows += [pscustomobject]@{ 断言 = 'chg_online 属性=sysfs'; 期望 = $chgReal; 实际 = $kv['CHG_PROP']; 结果 = if ($chgOk) { 'PASS' } else { 'FAIL' } }
    # 亮屏时网络必须是开的（netsleep 不留残）
    $wifiOk = if ($kv['SCREEN'] -eq 'Awake') { $kv['WIFI'] -eq '1' } else { $true }
    if ($wifiOk) { $pass++ }
    $rows += [pscustomobject]@{ 断言 = '亮屏时 WiFi 开着'; 期望 = '1（亮屏）'; 实际 = "$($kv['WIFI'])（$($kv['SCREEN'])）"; 结果 = if ($wifiOk) { 'PASS' } else { 'FAIL' } }
    # 亮屏且移动数据开关是开的时候，每张卡自己的 mobile_data<N> 必须也跟着开。
    # 熄屏断网 v3.9 的 bug 就是只写回全局键、卡内键留在 0，看着开着实际断着。
    $mKeyOff = @(($kv['MKEYS'] -split '\s+') | Where-Object { $_ -match '=0$' })
    $mdOk = if ($kv['SCREEN'] -eq 'Awake' -and $kv['MOBILE'] -eq '1') { $mKeyOff.Count -eq 0 } else { $true }
    if ($mdOk) { $pass++ }
    $rows += [pscustomobject]@{ 断言 = '移动数据开关全局与卡内一致'; 期望 = '无 =0 的卡内键'; 实际 = "全局=$($kv['MOBILE'])，卡内=$($kv['MKEYS'])"; 结果 = if ($mdOk) { 'PASS' } else { 'FAIL' } }
    # 时间线可解析
    $tlOk = ([int]$kv['TL_LINES'] -gt 0) -and ($kv['TL_LAST'] -eq '1')
    if ($tlOk) { $pass++ }
    $rows += [pscustomobject]@{ 断言 = '时间线可解析（末行含容量）'; 期望 = '行数>0 且末行有效'; 实际 = "行数 $($kv['TL_LINES'])，末行有效 $($kv['TL_LAST'])"; 结果 = if ($tlOk) { 'PASS' } else { 'FAIL' } }
    # Doze
    $dozeOk = ($kv['DOZE'] -match 'mLightEnabled=true') -and ($kv['DOZE'] -match 'mDeepEnabled=true')
    if ($dozeOk) { $pass++ }
    $rows += [pscustomobject]@{ 断言 = 'Doze 浅睡+深睡都开'; 期望 = 'true/true'; 实际 = $kv['DOZE']; 结果 = if ($dozeOk) { 'PASS' } else { 'FAIL' } }

    $sec3 = [pscustomobject]@{ 通过 = $pass; 总数 = $rows.Count; 项 = $rows }
    Write-Host ("      功能断言 {0}/{1} 通过" -f $pass, $rows.Count) -ForegroundColor $(if ($pass -eq $rows.Count) { 'DarkGray' } else { 'Red' })
    foreach ($r in ($rows | Where-Object { $_.结果 -ne 'PASS' })) {
        Write-Host ("        FAIL {0}：期望 {1}，实际 {2}" -f $r.断言, $r.期望, $r.实际) -ForegroundColor Red
    }
}

# ============================================================ 段 3.5 契约
# 这一段不认识任何具体模块：它只读每个模块目录里的 selftest.conf，
# 按里面的声明去查。以后新增模块，只要带一份 conf，这里自动纳入，不用改代码。
$secC = $null
if (-not $SkipContract) {
    Write-Host "[3.5/5] 契约：按模块自己的声明查..." -ForegroundColor Yellow
    $collectSh = @'
#!/system/bin/sh
# 契约文件位置：优先 /data/adb/selftest.d/<模块id>.conf（模块目录之外），
# 回退模块目录内的 selftest.conf（兼容未迁移的旧部署）。
# 为什么必须搬出模块目录：Zygisk Next 启动时会校验自己模块目录的文件完整性，
# 目录里多一个它不认识的 selftest.conf 就直接写 .abort_msg "Module files corrupted" 并拒绝注入，
# 整台机器的 Xposed 全瘫（2026-12-29 实测踩过）。
CONFS=""
for f in /data/adb/selftest.d/*.conf; do
  [ -f "$f" ] || continue
  CONFS="$CONFS
$f"
done
for f in /data/adb/modules/*/selftest.conf; do
  [ -f "$f" ] || continue
  id=$(basename $(dirname "$f"))
  [ -f "/data/adb/selftest.d/$id.conf" ] && continue
  CONFS="$CONFS
$f"
done
for f in $CONFS; do
  echo "#CONF|$f"
  cat "$f"
done
echo "#MODS"
for d in /data/adb/modules/*/; do
  d=${d%/}
  dis=0; [ -e "$d/disable" ] && dis=1
  rem=0; [ -e "$d/remove" ] && rem=1
  echo "M|$d|$dis|$rem"
done
echo "#DATA"
PATHS=$(for f in $CONFS; do
  [ -f "$f" ] || continue
  grep -E '^(check|fresh)=' "$f" 2>/dev/null | sed 's/^[a-z]*=//' | cut -d= -f1
  grep -E '^prop=' "$f" 2>/dev/null | sed 's/^prop=//' | cut -d= -f2
  grep -E '^exists=' "$f" 2>/dev/null | sed 's/^exists=//'
done | sort -u)
for p in $PATHS; do
  [ -z "$p" ] && continue
  # 先取 mtime（exists 只看它）；内容只取前 4KB 并滤掉控制字符与 | 号。
  # znctx 这类二进制运行时文件里既有 NUL 也有 |，直接 cat 会把 V| 行冲断，
  # 表现为「文件明明在却报不存在」，而且每次开机内容都不同、时好时坏（实踩）。
  t=$(stat -c %Y "$p" 2>/dev/null)
  v=$(head -c 4000 "$p" 2>/dev/null | tr -d '\000\001\002\003\004\005\006\007\010\013\014\016\017\020\021\022\023\024\025\026\027\030\031\032\033\034\035\036\037' | tr -d '|\n\r' | tr -d ' ')
  echo "V|$p|$t|$v"
done
echo "#PROPS"
for n in $(for f in $CONFS; do
  [ -f "$f" ] || continue
  grep -E '^prop=' "$f" 2>/dev/null | sed 's/^prop=//' | cut -d= -f1
done | sort -u); do
  [ -z "$n" ] && continue
  echo "P|$n|$(getprop $n)"
done
echo "#PROCS"
# cwd 不可靠：守护被手动/工具以 cd / 方式拉起时 cwd=/，但 cmdline 里一定带模块路径，
# 所以两个字段都采，匹配时任一命中即算（与 App v2.4 的口径一致）。
for pid in $(ps -A -o PID,ARGS 2>/dev/null | awk '/service\.sh/ {print $1}'); do
  c=$(readlink /proc/$pid/cwd 2>/dev/null)
  pp=$(awk '{print $4}' /proc/$pid/stat 2>/dev/null)
  cl=$(tr '\0' ' ' < /proc/$pid/cmdline 2>/dev/null)
  echo "S|$c|$pid|$pp|$cl"
done
echo "#MISC"
echo "NOW=$(date +%s)"
echo "LSPD=$(ps -A -o ARGS 2>/dev/null | grep -c '[l]spd')"
# 通用进程名计数：managed 类型的 proc= 不能硬编码，换框架（LSPosed→Vector，lspd→vectord）后要能自动跟上
echo "PNAMES=$(ps -A -o NAME 2>/dev/null | tail -n +2 | sort | uniq -c | sed 's/^ *\([0-9]*\) *\(.*\)/\2=\1/' | tr '\n' ';')"
echo "PORT5555=$(ss -ltn 2>/dev/null | grep -c ':5555')"
'@
    $cp = Join-Path $env:TEMP 'conf_collect.sh'
    [IO.File]::WriteAllText($cp, ($collectSh -replace "`r`n", "`n"), $enc)
    A @('push', $cp, '/data/local/tmp/') | Out-Null
    $raw = DJ 'sh /data/local/tmp/conf_collect.sh'
    $raw = $raw -replace "`r", ''
    # v3.1：契约条数变多以后，设备端采集会把 `#CONF|` 标记直接粘在上一行末尾
    # （该行没有换行符），于是出现 fresh=...=168#CONF|/path 这种值，
    # 转 int 时抛 InvalidArgument、整个契约段崩掉。先在所有标记前补换行再逐行解析。
    $raw = $raw -replace '#CONF\|', "`n#CONF|"
    Remove-Item $cp -ErrorAction SilentlyContinue

    $confs = [ordered]@{}
    $mods = @{}
    $vals = @{}
    $pvals = @{}
    $plist = @()
    $misc = @{}
    $cur = $null
    foreach ($l in ($raw -split "`n")) {
        if ($l -match '^#CONF\|(.+)$') {
            $cf = $Matches[1]
            # 键必须是 conf 文件自身：契约现在多数放在 /data/adb/selftest.d/ 同一个目录里，
            # 用所在目录做键会让 11 个模块互相覆盖塌成 1 个（已踩）
            $cur = @{ key = @{}; checks = @(); fresh = @(); props = @(); exists = @(); port = $null; conf = $cf }
            $confs[$cf] = $cur
            continue
        }
        if ($l -match '^#(MODS|DATA|PROPS|PROCS|MISC)$') { $cur = $null; continue }
        if ($l -match '^M\|([^|]*)\|(\d)\|(\d)$') { $mods[$Matches[1]] = @{ dis = $Matches[2]; rem = $Matches[3] }; continue }
        # mtime 放在值前面：值可能是整个脚本内容，里面本来就有 | 号
        if ($l -cmatch '^V\|([^|]*)\|(\d*)\|(.*)$') { $vals[$Matches[1]] = @{ t = $Matches[2]; v = $Matches[3] }; continue }
        if ($l -match '^P\|([^|]*)\|(.*)$') { $pvals[$Matches[1]] = $Matches[2]; continue }
        if ($l -match '^S\|([^|]*)\|(\d+)\|(\d*)\|?(.*)$') { $plist += [pscustomobject]@{ cwd = $Matches[1]; pid = [int]$Matches[2]; ppid = $Matches[3]; cmd = $Matches[4] }; continue }
        # 注意：PowerShell 的 -match 默认不区分大小写，conf 行必须用 -cmatch，
        # 否则 id= / kind= / check= 这些会被下面的 MISC 分支抢走（踩过一次）
        if ($cur -ne $null -and $l -cmatch '^([a-z.]+)=(.+)$') {
            $k = $Matches[1]; $v = $Matches[2]
            switch ($k) {
                'check'  { $p, $w = $v -split '=', 2; $cur.checks += @{ path = $p; want = $w } }
                'fresh'  { $p, $h = $v -split '=', 2; $cur.fresh += @{ path = $p; hours = [int]$h } }
                'prop'   { $n, $p = $v -split '=', 2; $cur.props += @{ name = $n; path = $p } }
                'exists' { $cur.exists += $v }
                'port'   { $cur.port = $v }
                default  { $cur.key[$k] = $v }
            }
            continue
        }
        if ($l -cmatch '^([A-Z0-9]+)=(.+)$') { $misc[$Matches[1]] = $Matches[2] }
    }

    # 通用进程名计数：PNAMES 形如 "name=count;name=count;"，解析成表给 managed/proc= 用
    $pnCount = @{}
    if ($misc['PNAMES']) {
        foreach ($seg in ($misc['PNAMES'] -split ';')) {
            if ($seg -match '^(.+)=(\d+)$') { $pnCount[$Matches[1]] = [int]$Matches[2] }
        }
    }
    $nowEpoch = if ($misc['NOW']) { [int64]$misc['NOW'] } else { [int64]((Get-Date).ToUniversalTime() - [datetime]'1970-01-01').TotalSeconds }
    $crows = @()
    $cpass = 0; $cfail = 0; $cwarn = 0
    foreach ($cfPath in $confs.Keys) {
        $c = $confs[$cfPath]
        $cDir = $cfPath.Substring(0, $cfPath.LastIndexOf('/'))
        $id = if ($c.key['id']) { $c.key['id'] } else { Split-Path -Leaf $cDir }
        # 契约在模块目录里（旧部署）就用那个目录；在 /data/adb/selftest.d/ 下就按 id 找回模块目录
        $dir = if ($mods.ContainsKey($cDir)) { $cDir } else { "/data/adb/modules/$id" }
        $nm = if ($c.key['name']) { $c.key['name'] } else { $id }
        $kind = if ($c.key['kind']) { $c.key['kind'] } else { 'oneshot' }
        $wantProcs = if ($c.key['procs']) { [int]$c.key['procs'] } else { 1 }

        # 目录在不在 / 被没被禁用
        if (-not $mods.ContainsKey($dir)) {
            $crows += [pscustomobject]@{ 模块 = $nm; 检查 = '模块目录'; 期望 = '存在'; 实际 = '缺失'; 结果 = 'FAIL' }
            $cfail++; continue
        }
        if ($mods[$dir].rem -eq '1') {
            $crows += [pscustomobject]@{ 模块 = $nm; 检查 = '启用状态'; 期望 = '启用'; 实际 = '待删除'; 结果 = 'FAIL' }
            $cfail++
        } elseif ($mods[$dir].dis -eq '1') {
            # 用户主动禁用是合法状态，不算故障，但必须点名——口径与 App 一致
            $crows += [pscustomobject]@{ 模块 = $nm; 检查 = '启用状态'; 期望 = '启用'; 实际 = '已禁用（用户选择，跳过运行态检查）'; 结果 = 'WARN' }
            $cwarn++
            continue
        }

        # 进程
        if ($kind -eq 'daemon') {
            # cwd 命中 或 cmdline 里带该模块目录，任一即可（cwd 只在开机正常拉起时可靠）
            # 口径必须排除「启动层包装进程」：`sh -c cd <模块目录> && setsid sh ...` 这种包装层
            # 命令行里也带模块路径，原来会被当成模块实例——实测它还会顶替真正的主进程（它本人
            # ppid=1，于是"开机自起"全绿，而真守护的父正是它，手工拉起时重启就不在了）。
            # 判据 = 命令行带模块目录（或 cwd 在模块目录）且不是 sh -c 包装层。
            $isWrap = { param($c) $c -and ($c -match '^(busybox\s+)?(/system/bin/)?sh\s+-c\b') }
            $mine = @($plist | Where-Object {
                -not (& $isWrap $_.cmd) -and
                ($_.cwd -eq $dir -or ($_.cmd -and $_.cmd.Contains("$dir/")))
            })
            $ids = @($mine | ForEach-Object { $_.pid })
            $mains = @($mine | Where-Object { $ids -notcontains $_.ppid })
            # v3.1：原来是 -ge，只发现得了「一个都没有」，发现不了「跑了两份」。
            # 实测 m500_autodirect 出现过开机拉起（绝对路径）与手工拉起（相对路径）两个实例
            # 并行监听 Telecom，插一次耳机被掐流两次、续播两次，而自检全绿。
            # daemon 必须恰好 N 个主进程。
            $ok = ($mains.Count -eq $wantProcs)
            if ($ok) { $cpass++ } else { $cfail++ }
            $mainIds = ($mains | ForEach-Object { $_.pid }) -join ','
            $crows += [pscustomobject]@{ 模块 = $nm; 检查 = '守护主进程'; 期望 = "$wantProcs 个"; 实际 = "$($mains.Count) 个（pid $mainIds；含子进程共 $($mine.Count)）"; 结果 = if ($ok) { 'PASS' } else { 'FAIL' } }

            # 主进程是否"开机自起"（PPID=1）。手工 setsid 拉起的实例 PPID 是 adb/su 的父 shell，
            # 上面那条照样全绿，但重启后就不在了——本轮真出过「模块目录在、日志停在上次开机、
            # 进程一个没有」的静默失效，只有这一条能一眼认出"它不是开机自己起来的"。
            $notBoot = @($mains | Where-Object { $_.ppid -ne 1 })
            if ($mains.Count -gt 0 -and $notBoot.Count -gt 0) {
                $pp = ($mains | ForEach-Object { "$($_.pid)/ppid=$($_.ppid)" }) -join ','
                $cwarn++
                $crows += [pscustomobject]@{ 模块 = $nm; 检查 = '开机自起'; 期望 = 'PPID=1'; 实际 = "$pp（手工拉起，重启后可能不在）"; 结果 = 'WARN' }
            } else {
                $cpass++
                $crows += [pscustomobject]@{ 模块 = $nm; 检查 = '开机自起'; 期望 = 'PPID=1'; 实际 = if ($mains.Count -eq 0) { '无主进程' } else { '全部 PPID=1' }; 结果 = 'PASS' }
            }
        } elseif ($kind -eq 'managed' -and $c.key['proc']) {
            $pn = $c.key['proc']
            $cnt = if ($pnCount.ContainsKey($pn)) { $pnCount[$pn] } elseif ($pn -eq 'lspd' -and $misc['LSPD']) { [int]$misc['LSPD'] } else { 0 }
            $ok = $cnt -gt 0
            if ($ok) { $cpass++ } else { $cfail++ }
            $crows += [pscustomobject]@{ 模块 = $nm; 检查 = "托管进程 $pn"; 期望 = '>0'; 实际 = "$cnt"; 结果 = if ($ok) { 'PASS' } else { 'FAIL' } }
        }

        # exists
        foreach ($p in $c.exists) {
            $has = $vals.ContainsKey($p) -and ($vals[$p].t -ne '')
            if ($has) { $cpass++ } else { $cfail++ }
            $crows += [pscustomobject]@{ 模块 = $nm; 检查 = "存在 $(Split-Path -Leaf $p)"; 期望 = '存在'; 实际 = if ($has) { '存在' } else { '不存在' }; 结果 = if ($has) { 'PASS' } else { 'FAIL' } }
        }

        # check 值
        foreach ($ck in $c.checks) {
            $got = if ($vals.ContainsKey($ck.path)) { [string]$vals[$ck.path].v } else { '' }
            $want = [string]$ck.want
            $ok = if ($want.StartsWith('~')) { $got.Contains($want.Substring(1)) } else { $got -eq $want }
            if ($ok) { $cpass++ } else { $cfail++ }
            $crows += [pscustomobject]@{ 模块 = $nm; 检查 = Split-Path -Leaf $ck.path; 期望 = $want; 实际 = if ($got -eq '') { '空' } else { $got }; 结果 = if ($ok) { 'PASS' } else { 'FAIL' } }
        }

        # fresh 新鲜度
        foreach ($fr in $c.fresh) {
            $t = if ($vals.ContainsKey($fr.path)) { $vals[$fr.path].t } else { '' }
            if ($t -eq '') {
                $crows += [pscustomobject]@{ 模块 = $nm; 检查 = "新鲜度 $(Split-Path -Leaf $fr.path)"; 期望 = "≤$($fr.hours)h"; 实际 = '文件不存在'; 结果 = 'FAIL' }
                $cfail++
            } else {
                $ageH = [math]::Round(($nowEpoch - [int64]$t) / 3600, 1)
                $ok = ($ageH -le $fr.hours)
                if ($ok) { $cpass++ } else { $cfail++ }
                $crows += [pscustomobject]@{ 模块 = $nm; 检查 = "新鲜度 $(Split-Path -Leaf $fr.path)"; 期望 = "≤$($fr.hours)h"; 实际 = "$ageH 小时前"; 结果 = if ($ok) { 'PASS' } else { 'FAIL' } }
            }
        }

        # prop 一致性（属性 == sysfs 真值）
        foreach ($pp in $c.props) {
            $gotProp = [string]$pvals[$pp.name]
            $gotNode = if ($vals.ContainsKey($pp.path)) { [string]$vals[$pp.path].v } else { '' }
            $ok = ($gotNode -ne '') -and ($gotProp -eq $gotNode)
            if ($ok) { $cpass++ } else { $cfail++ }
            $crows += [pscustomobject]@{ 模块 = $nm; 检查 = $pp.name; 期望 = "=$gotNode（sysfs）"; 实际 = $gotProp; 结果 = if ($ok) { 'PASS' } else { 'FAIL' } }
        }

        # 端口
        if ($c.port) {
            $pk = "PORT$($c.port)"
            $cnt = if ($misc.ContainsKey($pk)) { [int]$misc[$pk] } else { -1 }
            if ($cnt -lt 0) {
                $crows += [pscustomobject]@{ 模块 = $nm; 检查 = "端口 $($c.port)"; 期望 = '监听'; 实际 = '未实现该端口的采集'; 结果 = 'SKIP' }
            } else {
                $ok = $cnt -gt 0
                if ($ok) { $cpass++ } else { $cfail++ }
                $crows += [pscustomobject]@{ 模块 = $nm; 检查 = "端口 $($c.port)"; 期望 = '监听'; 实际 = if ($ok) { '在听' } else { '没在听' }; 结果 = if ($ok) { 'PASS' } else { 'FAIL' } }
            }
        }
    }

    $secC = [pscustomobject]@{ 模块数 = $confs.Count; 通过 = $cpass; 失败 = $cfail; 跳过 = $cwarn; 项 = $crows }
    $skipTxt = if ($cwarn -gt 0) { " / 跳过 $cwarn" } else { '' }
    Write-Host ("      {0} 个模块：通过 {1} / 失败 {2}{3}" -f $confs.Count, $cpass, $cfail, $skipTxt) -ForegroundColor $(if ($cfail -eq 0) { 'DarkGray' } else { 'Red' })
    foreach ($r in ($crows | Where-Object { $_.结果 -eq 'FAIL' })) {
        Write-Host ("        FAIL {0} / {1}：期望 {2}，实际 {3}" -f $r.模块, $r.检查, $r.期望, $r.实际) -ForegroundColor Red
    }
    DJ "rm -f /data/local/tmp/conf_collect.sh" | Out-Null
}

# 还原常亮（段 4 会自己再设一次并还原）
$stayBack = if ($stayOrig -match '^\d+$') { $stayOrig } else { '0' }
A @('shell', "settings put global stay_on_while_plugged_in $stayBack") | Out-Null

# ============================================================ 段 4 注入
$sec4 = $null
if (-not $SkipInject) {
    Write-Host "[5/5] 注入：从契约派生用例，看前几段抓不抓得住..." -ForegroundColor Yellow
    # 优先用注入矩阵（用例从 selftest.conf 派生，每轮随机，可复现）；没有就退回老的 5 项手工版
    $matrix = Join-Path $Root '自检注入矩阵.ps1'
    $sens = Join-Path $Root '自检灵敏度验证.ps1'
    $runner = if (Test-Path -LiteralPath $matrix) { $matrix } elseif (Test-Path -LiteralPath $sens) { $sens } else { $null }
    if ($runner) {
        $so = & pwsh -NoProfile -File $runner -Adb $Adb -Serial $Serial -ReportDir $ReportDir 2>&1 | ForEach-Object { "$_" }
        $hitLine = $so | Select-String '应检出 (\d+) / 检出 (\d+) / 误报 (\d+) / 恢复 (\S+)'
        if (-not $hitLine) { $hitLine = $so | Select-String '检出率 (\d+)/(\d+).*误报 (\d+) 项' }
        if ($hitLine) {
            $m = $hitLine.Matches[0]
            $sec4 = [pscustomobject]@{
                检出  = [int]$m.Groups[1].Value
                应检出 = [int]$m.Groups[2].Value
                误报  = [int]$m.Groups[3].Value
                恢复  = $(if ($m.Groups.Count -ge 5) { $m.Groups[4].Value } else { '-' })
                明细  = $so
            }
            Write-Host ("      检出 {0}/{1}，误报 {2}，恢复 {3}" -f $sec4.检出, $sec4.应检出, $sec4.误报, $sec4.恢复) -ForegroundColor DarkGray
        } else {
            $sec4 = [pscustomobject]@{ 检出 = -1; 应检出 = -1; 误报 = -1; 恢复 = '-'; 明细 = $so }
            Write-Host "      注入脚本输出里没找到结论行" -ForegroundColor Red
        }
    } else {
        Write-Host "      找不到 自检注入矩阵.ps1 / 自检灵敏度验证.ps1，本段跳过" -ForegroundColor Red
    }
}

# ============================================================ 报告
$now = Get-Date
$stamp = $now.ToString('yyyyMMdd_HHmm')
$firmware = (A @('shell', 'getprop ro.build.display.id') -join '').Trim()
$batt = (A @('shell', 'dumpsys battery | grep -m1 level') -join '').Trim()

$overall = 'PASS'
$reasons = @()
if ($sec1.Count -gt 0 -and $sec1.问题 -gt 0) { $overall = 'FAIL'; $reasons += "静态有 $($sec1.问题) 项需处理" }
elseif ($sec1.Count -gt 0 -and $sec1.问题 -eq -1) { $overall = 'FAIL'; $reasons += '静态段没跑出结果' }
if ($secS.Count -gt 0 -and $secS.问题 -gt 0) { $overall = 'FAIL'; $reasons += "签名不一致 $($secS.问题) 项" }
elseif ($secS.Count -gt 0 -and $secS.问题 -eq -1) { $overall = 'FAIL'; $reasons += '签名段没跑出结果' }
if ($sec2.Count -gt 0 -and $sec2.异常 -gt 0) { $overall = 'FAIL'; $reasons += "状态有 $($sec2.异常) 项异常" }
elseif ($sec2.Count -gt 0 -and $sec2.异常 -eq -1) { $overall = 'FAIL'; $reasons += '状态段没拿到结果' }
if ($sec3 -and $sec3.通过 -lt $sec3.总数) { $overall = 'FAIL'; $reasons += "功能断言 $($sec3.通过)/$($sec3.总数)" }
if ($secC -and $secC.失败 -gt 0) { $overall = 'FAIL'; $reasons += "契约断言失败 $($secC.失败) 条" }
if ($sec4 -and $sec4.检出 -ne $sec4.应检出) { $overall = 'FAIL'; $reasons += "注入检出 $($sec4.检出)/$($sec4.应检出)" }
if ($sec4 -and $sec4.应检出 -lt 1) { $overall = 'FAIL'; $reasons += '注入段没派生出任何用例，等于没验证' }
if ($sec4 -and $sec4.误报 -gt 0) { $overall = 'FAIL'; $reasons += "注入时误报 $($sec4.误报) 项" }
if ($sec4 -and $sec4.恢复 -and $sec4.恢复 -ne '干净' -and $sec4.恢复 -ne '-') { $overall = 'FAIL'; $reasons += "注入后恢复 $($sec4.恢复)" }
if ($secB -and $secB.新增异常.Count -gt 0) { $overall = 'FAIL'; $reasons += "比基线退化 $($secB.新增异常.Count) 项" }

$sb = New-Object System.Text.StringBuilder
[void]$sb.AppendLine("# M500 全栈自检报告")
[void]$sb.AppendLine("")
[void]$sb.AppendLine("- 生成时间：$($now.ToString('yyyy-MM-dd HH:mm:ss'))")
[void]$sb.AppendLine("- 设备：M500_MIKU_4G (adb serial `"$Serial`")")
[void]$sb.AppendLine("- 固件：$firmware")
[void]$sb.AppendLine("- 电池：$batt")
[void]$sb.AppendLine("- 总判定：**$overall**" + $(if ($reasons.Count) { '（' + ($reasons -join '；') + '）' } else { '' }))
[void]$sb.AppendLine("")

if ($sec1.Count -gt 0) {
    [void]$sb.AppendLine("## 一、静态（模块源码）")
    [void]$sb.AppendLine("")
    if ($sec1.问题 -ge 0) {
        [void]$sb.AppendLine("问题 **$($sec1.问题)** / 警告 $($sec1.警告) / 提示 $($sec1.提示)")
    } else {
        [void]$sb.AppendLine("脚本没产出汇总，见附录。")
    }
    [void]$sb.AppendLine("")
}

if ($secS.Count -gt 0) {
    [void]$sb.AppendLine("## 一之二、签名（自制 APK 与构建脚本）")
    [void]$sb.AppendLine("")
    if ($secS.问题 -ge 0) {
        [void]$sb.AppendLine("核对自制 APK **$($secS.核对)** 个（跳过外部 $($secS.跳过) 个），问题 **$($secS.问题)** 项。统一证书为 AOSP testkey（SHA-1 61ed377e85d386a8dfee6b864bd85b0bfaa5af81）。")
        if ($secS.问题 -gt 0) {
            [void]$sb.AppendLine("")
            [void]$sb.AppendLine('```')
            foreach ($l in $secS.明细) { [void]$sb.AppendLine($l) }
            [void]$sb.AppendLine('```')
        }
    } else {
        [void]$sb.AppendLine("签名自检没产出汇总，见附录。")
    }
    [void]$sb.AppendLine("")
}

if ($sec2.Count -gt 0) {
    [void]$sb.AppendLine("## 二、状态（设备 $($sec2.项.Count) 项，$($sec2.时间)）")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine($sec2.汇总)
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("| 等级 | 检查项 | 详情 |")
    [void]$sb.AppendLine("|---|---|---|")
    foreach ($it in $sec2.项) {
        $mark = switch ($it.等级) { 'OK' { '通过' } 'WARN' { '注意' } default { '异常' } }
        [void]$sb.AppendLine("| $mark | $($it.名称) | $($it.详情 -replace '\|','\|') |")
    }
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("### 与上次全绿基线对比")
    [void]$sb.AppendLine("")
    if ($secB -and $secB.有基线) {
        [void]$sb.AppendLine("基线时间：$($secB.基线时间)")
        [void]$sb.AppendLine("")
        if ($secB.新增异常.Count -eq 0 -and $secB.数字变化.Count -eq 0 -and $secB.新增项.Count -eq 0) {
            [void]$sb.AppendLine("没有退化，与基线完全一致。")
        } else {
            if ($secB.新增异常.Count -gt 0) { [void]$sb.AppendLine("**本轮退化**：" + ($secB.新增异常 -join '；')) }
            if ($secB.数字变化.Count -gt 0) { [void]$sb.AppendLine("**数字变化**：" + ($secB.数字变化 -join '；')) }
            if ($secB.新增项.Count -gt 0) { [void]$sb.AppendLine("新增检查项（不算退化，下次基线会含它）：" + ($secB.新增项 -join '；')) }
        }
    } else {
        [void]$sb.AppendLine("本轮之前没有基线（首次运行或上次非全绿），本次若全绿即建立基线。基线只保存全绿快照，所以这里只报退化与数字变化，不逐项报恢复。")
    }
    [void]$sb.AppendLine("")
}

if ($sec3) {
    [void]$sb.AppendLine("## 三、功能（$($sec3.通过)/$($sec3.总数) 通过）")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("| 断言 | 期望 | 实际 | 结果 |")
    [void]$sb.AppendLine("|---|---|---|---|")
    foreach ($r in $sec3.项) {
        [void]$sb.AppendLine("| $($r.断言) | $($r.期望) | $($r.实际) | $($r.结果) |")
    }
    [void]$sb.AppendLine("")
}

if ($secC) {
    [void]$sb.AppendLine("## 四、契约（模块自描述，$($secC.模块数) 个模块，$($secC.通过 + $secC.失败) 条断言，失败 $($secC.失败)）")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("每条的期望值来自契约文件 `/data/adb/selftest.d/<模块id>.conf`（放在模块目录之外，避免触发 Zygisk Next 的文件完整性校验），不是脚本里写死的。新增模块只要带 conf 就自动纳入。")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("| 模块 | 检查 | 期望 | 实际 | 结果 |")
    [void]$sb.AppendLine("|---|---|---|---|---|")
    foreach ($r in $secC.项) {
        [void]$sb.AppendLine("| $($r.模块) | $($r.检查) | $($r.期望) | $($r.实际) | $($r.结果) |")
    }
    [void]$sb.AppendLine("")
}

if ($sec4) {
    [void]$sb.AppendLine("## 五、故障注入（应检出 $($sec4.应检出)，检出 $($sec4.检出)，误报 $($sec4.误报)，恢复 $($sec4.恢复)）")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("用例由每个模块自己的 selftest.conf 派生（过期 / 缺失 / 禁用三类），每轮随机抽，所以每一轮实际测的是不同的检查点。")
    [void]$sb.AppendLine("")
    foreach ($l in $sec4.明细) {
        if ($l -match '检出 |漏检|误报|连带效应|恢复') { [void]$sb.AppendLine("- $($l.Trim())") }
    }
    [void]$sb.AppendLine("")
}

[void]$sb.AppendLine("---")
[void]$sb.AppendLine("")
[void]$sb.AppendLine("耗时 $([int]($now - $t0).TotalSeconds) 秒。由 M500全栈自检.ps1 生成。")

$md = Join-Path $ReportDir "M500自检报告_$stamp.md"
[IO.File]::WriteAllText($md, $sb.ToString(), $enc)

# 趋势 CSV
$csv = Join-Path $ReportDir '自检趋势.csv'
$row = [pscustomobject]@{
    时间 = $now.ToString('yyyy-MM-dd HH:mm')
    静态问题 = $(if ($sec1.Count) { $sec1.问题 } else { '-' })
    状态通过 = $(if ($sec2.Count) { $sec2.通过 } else { '-' })
    状态注意 = $(if ($sec2.Count) { $sec2.注意 } else { '-' })
    状态异常 = $(if ($sec2.Count) { $sec2.异常 } else { '-' })
    功能通过 = $(if ($sec3) { "$($sec3.通过)/$($sec3.总数)" } else { '-' })
    契约失败 = $(if ($secC) { $secC.失败 } else { '-' })
    退化项 = $(if ($secB) { $secB.新增异常.Count } else { '-' })
    注入检出 = $(if ($sec4) { "$($sec4.检出)/$($sec4.应检出)" } else { '-' })
    总判定 = $overall
}
$row | Export-Csv -LiteralPath $csv -Encoding UTF8 -Append -NoTypeInformation

# 清设备端临时文件并熄屏
DJ "rm -f /data/local/tmp/fullprobe.sh" | Out-Null
A @('shell', 'input keyevent KEYCODE_HOME') | Out-Null
A @('shell', 'input keyevent KEYCODE_SLEEP') | Out-Null

Write-Host ""
Write-Host "总判定：$overall" -ForegroundColor $(if ($overall -eq 'PASS') { 'Green' } else { 'Red' })
if ($reasons.Count) { Write-Host ("  原因：" + ($reasons -join '；')) -ForegroundColor Red }
Write-Host "报告：$md" -ForegroundColor Cyan
Write-Host "趋势：$csv" -ForegroundColor Cyan
