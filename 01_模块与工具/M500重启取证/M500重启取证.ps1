#requires -Version 7.0
<#
    M500 重启取证
    作者：KingTaooooo

    用途：在对 M500 做重负载操作（整库扫描、批量读卡、大批量推送）时挂着跑，
         把内核日志与 logcat 持续落到 PC，并在检测到设备重启时把"死前现场"单独存档。
    用法：
        pwsh -File "M500重启取证.ps1"                 # 无限期取证，Ctrl+C 结束
        pwsh -File "M500重启取证.ps1" -Minutes 30     # 取证 30 分钟
        pwsh -File "M500重启取证.ps1" -SelfTest       # 自检 15 秒，验证抓取链路通
#>
[CmdletBinding()]
param(
    [string]$Dir = "E:\M500\01_模块与工具\M500重启取证\日志",
    [int]$Minutes = 0,
    [switch]$SelfTest,
    [string]$Adb = "C:\Users\KingT\AppData\Local\Android\Sdk\platform-tools\adb.exe"
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $Adb)) { throw "未找到 adb：$Adb" }
$dev = & $Adb devices
if (-not ($dev -match "\sdevice$")) { throw "设备未连接（adb devices 无 device 状态）" }

New-Item -ItemType Directory -Force -Path $Dir | Out-Null
$stamp   = Get-Date -Format 'yyyyMMdd_HHmmss'
$kmsg    = Join-Path $Dir "内核_$stamp.log"
$logcat  = Join-Path $Dir "系统_$stamp.log"
$uptimeF = Join-Path $Dir "开机时长_$stamp.csv"
$rebootD = Join-Path $Dir "重启现场_$stamp"
New-Item -ItemType Directory -Force -Path $rebootD | Out-Null
"时间,开机秒" | Set-Content -LiteralPath $uptimeF -Encoding utf8

# 两条采集链路：dmesg -w 过滤掉周期性 irq 统计噪声；logcat 全缓冲
$j1 = Start-Job -ScriptBlock {
    param($a, $f)
    & $a -d exec-out "su -c 'dmesg -w | grep -vE irq_count'" 2>$null |
        Out-File -LiteralPath $f -Append -Encoding utf8
} -ArgumentList $Adb, $kmsg
$j2 = Start-Job -ScriptBlock {
    param($a, $f)
    # 只取 kernel / system / crash 三个缓冲：main 缓冲被 SDM 显示噪声刷爆（约 4 MB/15 秒），不取
    & $a -d exec-out "logcat -b kernel -b system -b crash -v threadtime" 2>$null |
        Out-File -LiteralPath $f -Append -Encoding utf8
} -ArgumentList $Adb, $logcat

$deadline = if ($SelfTest) { (Get-Date).AddSeconds(15) }
            elseif ($Minutes -gt 0) { (Get-Date).AddMinutes($Minutes) }
            else { [datetime]::MaxValue }
$prev = $null
$reboots = 0

try {
    while ((Get-Date) -lt $deadline) {
        $raw = (& $Adb -d shell "cat /proc/uptime" 2>$null) -join ' '
        if ($raw -match '^\s*([0-9.]+)') {
            $up = [double]$matches[1]
            "$((Get-Date).ToString('yyyy-MM-dd HH:mm:ss')),$up" | Add-Content -LiteralPath $uptimeF -Encoding utf8
            if ($null -ne $prev -and $up -lt ($prev - 1)) {
                $reboots++
                $mark = Join-Path $rebootD ("重启_{0}.txt" -f (Get-Date -Format 'HHmmss'))
                $lines = @(
                    "检测时间: $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')",
                    "重启前开机时长: $prev 秒",
                    "重启后开机时长: $up 秒",
                    "（本文件内的两份 .tail 是重启前写进 PC 的最后若干行日志）"
                )
                $lines | Set-Content -LiteralPath $mark -Encoding utf8
                foreach ($pair in @(@($kmsg, '内核'), @($logcat, '系统'))) {
                    if (Test-Path -LiteralPath $pair[0]) {
                        $tail = Get-Content -LiteralPath $pair[0] -Tail 400 -ErrorAction SilentlyContinue
                        $tail | Set-Content -LiteralPath (Join-Path $rebootD ("{0}死前.tail" -f $pair[1])) -Encoding utf8
                    }
                }
            }
            $prev = $up
        }
        Start-Sleep -Seconds 3
    }
}
finally {
    Stop-Job $j1, $j2 -ErrorAction SilentlyContinue
    Remove-Job $j1, $j2 -Force -ErrorAction SilentlyContinue
}

# ---- 收尾核对 ----
$kLen = if (Test-Path -LiteralPath $kmsg)   { (Get-Item -LiteralPath $kmsg).Length }   else { 0 }
$lLen = if (Test-Path -LiteralPath $logcat) { (Get-Item -LiteralPath $logcat).Length } else { 0 }
$uRows = (Get-Content -LiteralPath $uptimeF | Measure-Object).Count - 1

if ($SelfTest) {
    $ok = ($kLen -gt 0 -and $lLen -gt 0 -and $uRows -gt 0)
    "自检结果：内核日志 $kLen 字节 / 系统日志 $lLen 字节 / 开机时长采样 $uRows 行 => " + $(if ($ok) { "通过" } else { "未通过" })
    if ($ok) {
        Remove-Item -LiteralPath $kmsg, $logcat, $uptimeF -Force -ErrorAction SilentlyContinue
        Remove-Item -LiteralPath $rebootD -Recurse -Force -ErrorAction SilentlyContinue
        "自检产生的日志已清理"
    }
    if (-not $ok) { exit 1 }
    exit 0
}

"取证结束：内核日志 {0:N0} 字节，系统日志 {1:N0} 字节，采样 {2} 行，捕获重启 {3} 次" -f $kLen, $lLen, $uRows, $reboots
"日志目录：$Dir"
