<#
  M500 自检注入矩阵（v1.0，2026-12-29）
  作者：KingTaooooo

  解决什么：老的注入验证是手工写死的 5 个目标，模块一多就跟不上；而且每次注入同样的东西，
  时间长了只能证明"检查项还在"，证明不了"检查项还没写歪"。

  怎么解决：注入用例从模块自己的 selftest.conf 派生——
    fresh=<路径>=<小时>    → 把 mtime 推旧到 2000 年，看自检会不会抓到"过期"
    exists=<模块内路径>    → 把文件 mv 走，看自检会不会抓到"缺了"
    kind 存在且当前启用     → 打一个 disable 标记，看自检会不会点名"已禁用"
  每轮随机抽三张（一类一张），跑一次自检判读，全部恢复，再跑一次复验。

  为什么不用改内核值的用例：改 swappiness / governor / 调度器 会真的影响系统，而模块自己也会回写覆盖，
  注入完不一定还成立。这类"改现场值"的用例只适合人工指定，不适合自动随机。

  用法：
    & pwsh -NoProfile -File 自检注入矩阵.ps1              # 跑一轮
    & pwsh -NoProfile -File 自检注入矩阵.ps1 -Round 7      # 用固定随机种子，可复现同一组用例
    & pwsh -NoProfile -File 自检注入矩阵.ps1 -RestoreOnly  # 只做恢复（上一次跑到一半中断时用）

  输出末行固定格式，方便总控脚本或人一眼看结论：
    === 注入矩阵：应检出 3 / 检出 3 / 误报 0 / 恢复 干净 ===
#>
[CmdletBinding()]
param(
    [string]$Adb = 'C:\Users\KingT\AppData\Local\Android\Sdk\platform-tools\adb.exe',
    [string]$Serial = '?',
    [int]$WaitSeconds = 22,
    [int]$Round = 0,
    [switch]$RestoreOnly,
    [string]$ReportDir = 'E:\M500\01_模块与工具\自检报告'
)

$ErrorActionPreference = 'Stop'
$enc = New-Object System.Text.UTF8Encoding($false)
$PKG = 'com.kingtaooooo.m500.selfcheck'
$ACT = "$PKG/.SelfCheckActivity"
$REPORT = '/data/local/tmp/.selfcheck_last.txt'
$BAKSUF = '.scbak'

function A {
    param([Parameter(ValueFromRemainingArguments = $true)]$rest)
    & $Adb -s $Serial @rest
}

# 把一段 shell 推到设备上再 su 执行（内联引号在 su -c 里会被提前展开，必须走文件）
function DJ {
    param([string]$cmd)
    $tmp = Join-Path $env:TEMP ('sc_dj_' + [guid]::NewGuid().ToString('N') + '.sh')
    [IO.File]::WriteAllText($tmp, "#!/system/bin/sh`n$cmd`n", $enc)
    A push $tmp /data/local/tmp/.sc_dj.sh 2>&1 | Out-Null
    $out = (A shell 'su -c "sh /data/local/tmp/.sc_dj.sh"' | Out-String)
    Remove-Item $tmp -Force -ErrorAction SilentlyContinue
    A shell 'su -c "rm -f /data/local/tmp/.sc_dj.sh"' 2>&1 | Out-Null
    return $out
}

function Wake {
    A shell 'input keyevent 224' 2>&1 | Out-Null
    Start-Sleep -Milliseconds 800
    A shell 'wm dismiss-keyguard' 2>&1 | Out-Null
    Start-Sleep -Milliseconds 900
    A shell 'input swipe 360 1150 360 320 400' 2>&1 | Out-Null
    Start-Sleep -Milliseconds 900
}

function RunApp {
    Wake
    A shell "am force-stop $PKG" 2>&1 | Out-Null
    Start-Sleep -Milliseconds 600
    A shell "am start -n $ACT" 2>&1 | Out-Null
    Start-Sleep -Seconds $WaitSeconds
    $local = Join-Path $env:TEMP ('sc_matrix_' + [guid]::NewGuid().ToString('N') + '.txt')
    Remove-Item $local -Force -ErrorAction SilentlyContinue
    A pull $REPORT $local 2>&1 | Out-Null
    $r = [pscustomobject]@{ 项 = @(); 汇总 = '(没拉到结果)' }
    if (Test-Path -LiteralPath $local) {
        $items = @()
        foreach ($l in (Get-Content -LiteralPath $local -Encoding UTF8)) {
            if ($l -match '^SUMMARY=(.*)$') { $r.汇总 = $Matches[1] }
            elseif ($l -match '^(OK|WARN|FAIL)\|([^|]+)\|(.*)$') {
                $items += [pscustomobject]@{ 等级 = $Matches[1]; 名称 = $Matches[2]; 详情 = $Matches[3] }
            }
        }
        $r.项 = $items
        Remove-Item $local -Force -ErrorAction SilentlyContinue
    }
    return $r
}

function Get-Step($r, $name) {
    return ($r.项 | Where-Object { $_.名称 -eq $name } | Select-Object -First 1)
}

# 恢复只认状态文件 /data/local/tmp/.sc_inject_state，按记录逐条还原本轮动过的东西。
# 绝不扫目录通配删除——曾经用通配 rm 把用户主动禁用的模块 disable 也删了，这是硬教训。
function Invoke-Restore {
    $restoreSh = @'
S=/data/local/tmp/.sc_inject_state
if [ ! -f "$S" ]; then echo "NO_STATE"; exit 0; fi
while IFS='|' read -r t m p e; do
  [ -z "$t" ] && continue
  case "$t" in
    F) if [ -n "$p" ] && touch -t "$e" "$p" 2>/dev/null; then echo "F|$m|$p|ok"; else echo "F|$m|$p|fail"; fi ;;
    E) if [ -e "$e" ]; then mv "$e" "$p" && echo "E|$m|ok" || echo "E|$m|fail"; else echo "E|$m|no_bak"; fi ;;
    D) rm -f "/data/adb/modules/$m/disable"; if [ -e "/data/adb/modules/$m/disable" ]; then echo "D|$m|fail"; else echo "D|$m|ok"; fi ;;
  esac
done < "$S"
rm -f "$S"
rmdir /data/local/tmp/.scbak 2>/dev/null
echo "RESTORE_DONE"
'@
    return (DJ $restoreSh)
}

# ------------------------------------------------------------ 收集候选
Write-Host "[1/4] 从契约里派生可注入的点..." -ForegroundColor Yellow
$collectSh = @'
# 契约优先取 /data/adb/selftest.d/<id>.conf（模块目录之外），旧部署回退模块内 selftest.conf
CONFS=""
for f in /data/adb/selftest.d/*.conf; do
  [ -f "$f" ] || continue
  CONFS="$CONFS
$f"
done
for f in /data/adb/modules/*/selftest.conf; do
  [ -f "$f" ] || continue
  mid=$(basename $(dirname "$f"))
  [ -f "/data/adb/selftest.d/$mid.conf" ] && continue
  CONFS="$CONFS
$f"
done
for f in $CONFS; do
  [ -f "$f" ] || continue
  case "$f" in
    /data/adb/selftest.d/*) i=$(basename "$f" .conf);;
    *) i=$(basename $(dirname "$f"));;
  esac
  d=/data/adb/modules/$i
  dis=0; [ -e "$d/disable" ] && dis=1
  echo "D|$i|$dis"
  grep '^fresh=' "$f" 2>/dev/null | cut -d= -f2- | while read -r kv; do
    p=${kv%%=*}; h=${kv#*=}
    echo "F|$i|$p|$h"
  done
  grep '^exists=' "$f" 2>/dev/null | cut -d= -f2- | while read -r p; do
    echo "E|$i|$p"
  done
done
'@
$raw = DJ $collectSh
$candF = @(); $candE = @(); $candD = @()
foreach ($line in ($raw -split "`n")) {
    $l = $line.Trim()
    if ($l -match '^D\|([^|]+)\|(\d)$') {
        if ($Matches[2] -eq '0') { $candD += [pscustomobject]@{ 类型 = 'disable'; 模块 = $Matches[1]; 路径 = '' } }
    } elseif ($l -match '^F\|([^|]+)\|([^|]+)\|(\d+)$') {
        $candF += [pscustomobject]@{ 类型 = 'fresh'; 模块 = $Matches[1]; 路径 = $Matches[2]; 阈值 = [int]$Matches[3] }
    } elseif ($l -match '^E\|([^|]+)\|([^|]+)$') {
        if ($Matches[2] -like '/data/adb/modules/*') {
            $candE += [pscustomobject]@{ 类型 = 'exists'; 模块 = $Matches[1]; 路径 = $Matches[2] }
        }
    }
}
Write-Host ("      可注入：过期 {0} 个 / 缺失 {1} 个 / 禁用 {2} 个" -f $candF.Count, $candE.Count, $candD.Count) -ForegroundColor DarkGray

if ($RestoreOnly) {
    Write-Host "[恢复模式] 按状态文件还原本轮注入..." -ForegroundColor Yellow
    $o = Invoke-Restore
    foreach ($line in ($o -split "`n")) {
        $l = $line.Trim()
        if ($l -match '^(F|E|D)\|') { Write-Host "      $l" -ForegroundColor DarkGray }
    }
    if ($o -match 'NO_STATE') { Write-Host "      没有待恢复的记录（上次已经恢复干净）" -ForegroundColor DarkGray }
    Write-Host ""
    Write-Host "=== 注入矩阵：只做了恢复 ===" -ForegroundColor Green
    exit 0
}

if (($candF.Count + $candE.Count + $candD.Count) -eq 0) {
    Write-Host "      没有可注入的点，先确认模块目录里有 selftest.conf" -ForegroundColor Red
    Write-Host ""
    Write-Host "=== 注入矩阵：应检出 0 / 检出 0 / 误报 0 / 恢复 干净 ===" -ForegroundColor Red
    exit 1
}

# ------------------------------------------------------------ 抽签
$seed = if ($Round -gt 0) { $Round } else { (Get-Random -Maximum 999999) }
$rnd = New-Object System.Random($seed)
$cases = @()
if ($candF.Count -gt 0) { $cases += $candF[$rnd.Next($candF.Count)] }
if ($candE.Count -gt 0) {
    $pick = $candE[$rnd.Next($candE.Count)]
    # 同一模块已经抽到过期类时，换一个模块，免得两条用例互相搅乱判定
    if ($cases.Count -gt 0 -and $pick.模块 -eq $cases[0].模块) {
        $alt = @($candE | Where-Object { $_.模块 -ne $cases[0].模块 })
        if ($alt.Count -gt 0) { $pick = $alt[$rnd.Next($alt.Count)] }
    }
    $cases += $pick
}
if ($candD.Count -gt 0) {
    $pick = $candD[$rnd.Next($candD.Count)]
    if (@($cases | Where-Object { $_.模块 -eq $pick.模块 }).Count -gt 0) {
        $alt = @($candD | Where-Object { $m = $_.模块; -not (@($cases | Where-Object { $_.模块 -eq $m }).Count -gt 0) })
        if ($alt.Count -gt 0) { $pick = $alt[$rnd.Next($alt.Count)] }
    }
    $cases += $pick
}
Write-Host ("[2/4] 本轮种子 {0}，抽到 {1} 个用例：" -f $seed, $cases.Count) -ForegroundColor Yellow
foreach ($c in $cases) {
    $desc = switch ($c.类型) {
        'fresh' { "$($c.模块) 的 $(Split-Path -Leaf $c.路径) 推旧到 2000 年（限 $($c.阈值)h）" }
        'exists' { "$($c.模块) 的 $(Split-Path -Leaf $c.路径) 挪走" }
        'disable' { "$($c.模块) 打上 disable 标记" }
    }
    Write-Host "      - $desc" -ForegroundColor DarkGray
}

# ------------------------------------------------------------ 干净基线
Write-Host "[3/4] 先跑一次干净状态，作为误报判据..." -ForegroundColor Yellow
$clean = RunApp
$cleanMap = @{}
foreach ($i in $clean.项) { $cleanMap[$i.名称] = $i.等级 }
Write-Host ("      {0}" -f $clean.汇总) -ForegroundColor DarkGray

# ------------------------------------------------------------ 注入
Write-Host "[注入] 弄坏这三处..." -ForegroundColor Yellow
$stateLines = @()
$injLines = @()
foreach ($c in $cases) {
    switch ($c.类型) {
        'fresh' {
            $c | Add-Member -NotePropertyName 原mtime -NotePropertyValue ((DJ "stat -c %Y `"$($c.路径)`" 2>/dev/null").Trim()) -Force
            $dt = if ($c.原mtime -match '^\d+$') { [DateTimeOffset]::FromUnixTimeSeconds([int64]$c.原mtime).ToLocalTime().DateTime } else { Get-Date }
            $fmt = $dt.ToString('MMddHHmm.ss')
            $stateLines += "F|$($c.模块)|$($c.路径)|$fmt"
            $injLines += "touch -t 200001010000 `"$($c.路径)`""
        }
        'exists' {
            $bk = "/data/local/tmp/.scbak/$($c.模块).$(Split-Path -Leaf $c.路径)"
            $stateLines += "E|$($c.模块)|$($c.路径)|$bk"
            $injLines += "mkdir -p /data/local/tmp/.scbak; mv `"$($c.路径)`" `"$bk`""
        }
        'disable' {
            $stateLines += "D|$($c.模块)|-|-"
            $injLines += "touch /data/adb/modules/$($c.模块)/disable"
        }
    }
}
# 先把"动了什么"写进状态文件，再动手；中途崩溃也能靠它精确恢复
DJ ("cat > /data/local/tmp/.sc_inject_state <<'EOF'`n" + ($stateLines -join "`n") + "`nEOF") | Out-Null
DJ ($injLines -join "`n") | Out-Null

# 注入后立刻读回，确认注入真的落地（守护进程可能马上把 mtime 刷回来）
$verifySh = @()
foreach ($c in $cases) {
    switch ($c.类型) {
        'fresh' { $verifySh += "echo `"F|$($c.模块)|`$(stat -c %Y `"$($c.路径)`" 2>/dev/null)`"" }
        'exists' { $verifySh += "echo `"E|$($c.模块)|`$([ -e `"$($c.路径)`" ] && echo yes || echo no)`"" }
        'disable' { $verifySh += "echo `"D|$($c.模块)|`$([ -e /data/adb/modules/$($c.模块)/disable ] && echo yes || echo no)`"" }
    }
}
$vraw = DJ ($verifySh -join "`n")
$invalid = @()
foreach ($line in ($vraw -split "`n")) {
    $l = $line.Trim()
    if ($l -match '^F\|([^|]+)\|(\d+)$') {
        if ([int64]$Matches[2] -gt 1000000000) { $invalid += "$($Matches[1]) 的 mtime 被刷新，注入没站住" }
    } elseif ($l -match '^E\|([^|]+)\|yes$') { $invalid += "$($Matches[1]) 的文件没挪走" }
    elseif ($l -match '^D\|([^|]+)\|no$') { $invalid += "$($Matches[1]) 的 disable 没打上" }
}
if ($invalid.Count -gt 0) {
    foreach ($x in $invalid) { Write-Host "      注入无效：$x" -ForegroundColor Red }
}

# ------------------------------------------------------------ 判读
Write-Host "[4/4] 注入后跑自检，看抓不抓得住..." -ForegroundColor Yellow
$dirty = RunApp
Write-Host ("      {0}" -f $dirty.汇总) -ForegroundColor DarkGray
$contract = Get-Step $dirty '模块契约值'
$magisk = Get-Step $dirty 'Magisk 模块'

$rows = @()
$hit = 0; $should = 0
foreach ($c in $cases) {
    $kw = if ($c.路径) { Split-Path -Leaf $c.路径 } else { '' }
    $bad = @($invalid | Where-Object { $_ -like "*$($c.模块)*" }).Count -gt 0
    $ok = $false
    $how = ''
    switch ($c.类型) {
        'fresh' {
            if (-not $bad) {
                $should++
                $ok = ($contract -and $contract.等级 -eq 'FAIL' -and $contract.详情.Contains($kw))
                $how = if ($ok) { '契约值判 FAIL 并点名' } else { '契约值没抓到' }
            } else { $how = '注入没站住，跳过' }
        }
        'exists' {
            if (-not $bad) {
                $should++
                $ok = ($contract -and $contract.等级 -eq 'FAIL' -and $contract.详情.Contains($kw))
                $how = if ($ok) { '契约值判 FAIL 并点名' } else { '契约值没抓到' }
            } else { $how = '注入没站住，跳过' }
        }
        'disable' {
            $should++
            $ok = ($magisk -and $magisk.详情.Contains($c.模块))
            $how = if ($ok) { '模块项点名已禁用' } else { '模块项没点名' }
        }
    }
    if ($ok) { $hit++ }
    $rows += [pscustomobject]@{
        类型 = $c.类型; 模块 = $c.模块; 对象 = $(if ($kw) { $kw } else { 'disable 标记' })
        结果 = $(if ($ok) { '检出' } elseif ($bad) { '跳过' } else { '漏检' }); 说明 = $how
    }
}

# 误报：与干净状态比，从 OK 变坏的项，且原因无法归到本轮注入的对象上。
# 能归到注入对象上的属于"连带效应"——注入的东西被别的检查项也抓到了，是加分不是误报。
$injKw = @()
foreach ($c in $cases) {
    $injKw += $c.模块
    if ($c.路径) { $injKw += (Split-Path -Leaf $c.路径) }
}
$hasFresh = @($cases | Where-Object { $_.类型 -eq 'fresh' }).Count -gt 0
$fp = @(); $side = @()
foreach ($i in $dirty.项) {
    if ($i.等级 -ne 'OK' -and $cleanMap.ContainsKey($i.名称) -and $cleanMap[$i.名称] -eq 'OK') {
        if ($i.名称 -in @('模块契约值', 'Magisk 模块')) { continue }   # 这两项本就是注入的预期落点
        $attributed = $false
        foreach ($k in $injKw) { if ($i.详情.Contains($k)) { $attributed = $true; break } }
        # 改了 mtime 的注入会连带让"新鲜度/最后记录"这类检查一起报警，这是正常的
        if (-not $attributed -and $hasFresh -and ($i.详情 -match '小时|没有新记录|过期')) { $attributed = $true }
        if ($attributed) { $side += "$($i.名称)（也抓到了同一个注入）" } else { $fp += "$($i.名称)（$($i.等级)）" }
    }
}

# ------------------------------------------------------------ 恢复
Write-Host "[恢复] 按状态文件逐条还原..." -ForegroundColor Yellow
$restoreOut = Invoke-Restore
$restoreBad = @()
foreach ($line in ($restoreOut -split "`n")) {
    $l = $line.Trim()
    if ($l -match '^(F|E|D)\|') {
        if ($l -match '\|fail$') { $restoreBad += "$l（恢复动作失败）" }
        elseif ($l -match '\|no_bak$') { $restoreBad += "$l（备份文件不见了）" }
    }
}
if ($restoreOut -match 'NO_STATE') { $restoreBad += '状态文件不见了，无法确认恢复' }

# 恢复后读回：只核对本轮动过的那几个对象，不做全目录模糊判断
$chkSh = @()
foreach ($c in $cases) {
    if ($c.类型 -eq 'fresh') { $chkSh += "echo `"MT|$($c.模块)|`$(stat -c %Y `"$($c.路径)`" 2>/dev/null)`"" }
    if ($c.类型 -eq 'exists') { $chkSh += "echo `"EX|$($c.模块)|`$([ -e `"$($c.路径)`" ] && echo yes || echo no)`"" }
    if ($c.类型 -eq 'disable') { $chkSh += "echo `"DS|$($c.模块)|`$([ -e /data/adb/modules/$($c.模块)/disable ] && echo yes || echo no)`"" }
}
$chkSh += 'echo "TELE=$([ -e /data/adb/modules/m500_telecom_restore/disable ] && echo yes || echo no)"'
$craw = DJ ($chkSh -join "`n")
foreach ($line in ($craw -split "`n")) {
    $l = $line.Trim()
    if ($l -match '^MT\|([^|]+)\|(\d*)$') { if ($Matches[2] -eq '') { $restoreBad += "$($Matches[1]) 的文件不见了" } }
    elseif ($l -match '^EX\|([^|]+)\|no$') { $restoreBad += "$($Matches[1]) 的文件没放回" }
    elseif ($l -match '^DS\|([^|]+)\|yes$') { $restoreBad += "$($Matches[1]) 的 disable 没删掉" }
    elseif ($l -match '^TELE=no$') { $restoreBad += 'm500_telecom_restore 的 disable 标记不见了（那是你主动禁用的，必须保留）' }
}

Write-Host "[复验] 恢复后再跑一次..." -ForegroundColor Yellow
$after = RunApp
$left = @()
foreach ($i in $after.项) {
    if ($i.等级 -ne 'OK') { $left += "$($i.名称)（$($i.等级)）" }
}
Write-Host ("      {0}" -f $after.汇总) -ForegroundColor DarkGray

$restoreState = if ($restoreBad.Count -eq 0 -and $left.Count -eq 0) { '干净' } else { '不干净' }

# ------------------------------------------------------------ 汇总
Write-Host ""
foreach ($r in $rows) {
    $color = switch ($r.结果) { '检出' { 'DarkGray' } '跳过' { 'Yellow' } default { 'Red' } }
    Write-Host ("      {0} {1} / {2}：{3}" -f $r.结果, $r.模块, $r.对象, $r.说明) -ForegroundColor $color
}
if ($fp.Count -gt 0) { Write-Host ("      误报：{0}" -f ($fp -join '、')) -ForegroundColor Red }
if ($side.Count -gt 0) { Write-Host ("      连带效应：{0}" -f ($side -join '、')) -ForegroundColor DarkGray }
if ($restoreBad.Count -gt 0) { foreach ($x in $restoreBad) { Write-Host "      恢复遗留：$x" -ForegroundColor Red } }
if ($left.Count -gt 0) { Write-Host ("      复验仍有异常：{0}" -f ($left -join '、')) -ForegroundColor Red }

$overall = if ($hit -eq $should -and $fp.Count -eq 0 -and $restoreState -eq '干净') { 'PASS' } else { 'FAIL' }

# 报告
if (Test-Path -LiteralPath $ReportDir) {
    $ts = Get-Date -Format 'yyyyMMdd_HHmm'
    $md = Join-Path $ReportDir "注入矩阵_$ts.md"
    $sb = New-Object System.Text.StringBuilder
    [void]$sb.AppendLine("# M500 注入矩阵（种子 $seed）")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("- 时间：$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')")
    [void]$sb.AppendLine("- 干净状态：$($clean.汇总)")
    [void]$sb.AppendLine("- 注入后：$($dirty.汇总)")
    [void]$sb.AppendLine("- 恢复后：$($after.汇总)")
    [void]$sb.AppendLine("- 结论：$overall（应检出 $should / 检出 $hit / 误报 $($fp.Count) / 恢复 $restoreState）")
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("| 类型 | 模块 | 对象 | 结果 | 说明 |")
    [void]$sb.AppendLine("|---|---|---|---|---|")
    foreach ($r in $rows) { [void]$sb.AppendLine("| $($r.类型) | $($r.模块) | $($r.对象) | $($r.结果) | $($r.说明) |") }
    if ($fp.Count -gt 0) { [void]$sb.AppendLine(""); [void]$sb.AppendLine("误报：" + ($fp -join '、')) }
    if ($side.Count -gt 0) { [void]$sb.AppendLine(""); [void]$sb.AppendLine("连带效应：" + ($side -join '、') + "（同一次注入被其他检查项也抓到）") }
    if ($restoreBad.Count -gt 0) { [void]$sb.AppendLine(""); [void]$sb.AppendLine("恢复遗留：" + ($restoreBad -join '、')) }
    [void]$sb.AppendLine("")
    [void]$sb.AppendLine("候选池：过期 $($candF.Count) / 缺失 $($candE.Count) / 禁用 $($candD.Count)，每轮随机抽，`-Round $seed 可复现这一组。")
    [IO.File]::WriteAllText($md, $sb.ToString(), $enc)
    Write-Host "报告：$md" -ForegroundColor DarkGray
}

Write-Host ""
Write-Host ("=== 注入矩阵：应检出 {0} / 检出 {1} / 误报 {2} / 恢复 {3} ===" -f $should, $hit, $fp.Count, $restoreState) -ForegroundColor $(if ($overall -eq 'PASS') { 'Green' } else { 'Red' })
if ($overall -ne 'PASS') { exit 1 }
exit 0
