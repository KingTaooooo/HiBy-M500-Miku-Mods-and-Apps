# M500 无线调试助手（连接 / 自动发现 / 断线重连）
# 作者：KingTaooooo
#
# 用法：
#   连接M500无线调试.cmd                  → 连一次（自动找 IP，认 M500 型号，不会误连别的安卓机）
#   连接M500无线调试.cmd -Watch           → 常驻守护，掉线每 10 秒自动重连（关窗口即停）
#   连接M500无线调试.cmd -Off             → 断开所有无线端点
#   连接M500无线调试.cmd -IP 192.168.110.228 → 指定 IP
#
# 原理：设备侧 m500_adbtcp 模块让 adbd 固定监听 5555（并在被改坏时 60 秒自愈），
#       所以这里不需要碰开发者选项里的「无线调试」，重启后直接连即可。
#       设备 IP 由路由器 DHCP 分配，可能变；认不准时用网段扫描 + 型号校验来定位。

param(
    [switch]$Watch,
    [switch]$Off,
    [string]$IP,
    [int]$IntervalSec = 10
)

$ErrorActionPreference = 'Continue'
$cache = Join-Path $PSScriptRoot 'm500-adb-ip.txt'
$targetFile = Join-Path $PSScriptRoot 'm500-adb-target.txt'

# ---- adb 定位 ----
$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
if (-not (Test-Path -LiteralPath $adb)) {
    $cmd = Get-Command adb.exe -ErrorAction SilentlyContinue
    if ($cmd) { $adb = $cmd.Source }
}
if (-not (Test-Path -LiteralPath $adb)) {
    Write-Host "找不到 adb.exe（既不在 SDK platform-tools，也不在 PATH）" -ForegroundColor Red
    exit 1
}

function Get-Endpoints {
    (& $adb devices) | Select-String ':5555\s+device' | ForEach-Object { ($_ -split '\s+')[0] }
}

# ---- USB 优先：插着线就先用 USB（比无线稳，不怕熄屏断网）----
# 这台机器的 adbd 在 USB 下报的序列号是「?」，所以不能靠序列号认，只能按「条目里没有冒号」+ 型号校验来判定。
function Get-UsbTarget {
    $list = (& $adb devices) | Select-String '\s+device$' | ForEach-Object { ($_ -split '\s+')[0] }
    foreach ($t in $list) {
        if ($t -match ':') { continue }
        $m = (& $adb -s $t shell getprop ro.product.model 2>$null) -join ''
        if ($m -match 'M500') { return $t }
    }
    return $null
}

function Test-M500([string]$ep) {
    $m = (& $adb -s $ep shell getprop ro.product.model 2>$null) -join ''
    return ($m -match 'M500')
}

function Try-Connect([string]$ipAddr) {
    $ep = "${ipAddr}:5555"
    $null = & $adb connect $ep 2>$null
    Start-Sleep -Milliseconds 900
    $online = (& $adb devices) | Select-String ([regex]::Escape($ep) + '\s+device')
    if (-not $online) { return $false }
    if (Test-M500 $ep) { return $true }
    # 不是 M500（例如局域网里另一台安卓机）→ 立刻断开，绝不对它发命令
    $null = & $adb disconnect $ep 2>$null
    return $false
}

function Find-Candidates {
    $list = @()
    if ($IP) { $list += $IP }
    if (Test-Path -LiteralPath $cache) {
        $c = (Get-Content -LiteralPath $cache -First 1).Trim()
        if ($c) { $list += $c }
    }
    Get-Endpoints | ForEach-Object { $list += ($_ -split ':')[0] }
    return ($list | Select-Object -Unique)
}

function Scan-Subnet {
    Write-Host "扫描本机所在网段的 5555 端口…" -ForegroundColor DarkGray
    $cands = @()
    $locals = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
              Where-Object { $_.IPAddress -notmatch '^(127\.|169\.254\.)' }
    foreach ($l in $locals) {
        $p = ($l.IPAddress -split '\.')[0..2] -join '.'
        $cands += (1..254 | ForEach-Object { "$p.$_" })
    }
    $tasks = @{}
    foreach ($ipAddr in $cands) {
        try {
            $c = New-Object Net.Sockets.TcpClient
            $null = $c.BeginConnect($ipAddr, 5555, $null, $null)
            $tasks[$ipAddr] = $c
        } catch {}
    }
    Start-Sleep -Milliseconds 900
    $open = @()
    foreach ($k in $tasks.Keys) {
        $c = $tasks[$k]
        if ($c.Connected) { $open += $k }
        $c.Dispose()
    }
    return $open
}

function Connect-M500 {
    $u = Get-UsbTarget
    if ($u) {
        Set-Content -LiteralPath $targetFile -Value $u -Encoding ascii
        Write-Host "USB 已连接，优先走 USB（adb -s $u）" -ForegroundColor Green
        return $true
    }
    foreach ($ipAddr in (Find-Candidates)) {
        if (Try-Connect $ipAddr) {
            Set-Content -LiteralPath $cache -Value $ipAddr -Encoding ascii
            Set-Content -LiteralPath $targetFile -Value "${ipAddr}:5555" -Encoding ascii
            Write-Host "已连上 $ipAddr (M500)" -ForegroundColor Green
            return $true
        }
    }
    foreach ($ipAddr in (Scan-Subnet)) {
        if (Try-Connect $ipAddr) {
            Set-Content -LiteralPath $cache -Value $ipAddr -Encoding ascii
            Set-Content -LiteralPath $targetFile -Value "${ipAddr}:5555" -Encoding ascii
            Write-Host "已连上 $ipAddr (M500)" -ForegroundColor Green
            return $true
        }
    }
    return $false
}

if ($Off) {
    Get-Endpoints | ForEach-Object { $null = & $adb disconnect $_ }
    Write-Host "已断开所有无线端点" -ForegroundColor Yellow
    exit 0
}

if (-not $Watch) {
    if (Connect-M500) { exit 0 }
    Write-Host "没找到 M500：确认手机和电脑在同一 Wi-Fi、手机没灭屏断网（插着充电线或亮屏时不会断）" -ForegroundColor Red
    exit 1
}

# ---- 常驻守护 ----
Write-Host "守护模式：每 $IntervalSec 秒检查一次，掉线自动重连（Ctrl+C 或关窗口退出）" -ForegroundColor Cyan
while ($true) {
    $ok = $false
    $u = Get-UsbTarget
    if ($u) {
        $probe = (& $adb -s $u shell echo ping 2>$null) -join ''
        if ($probe -match 'ping') {
            $ok = $true
            Set-Content -LiteralPath $targetFile -Value $u -Encoding ascii
        }
    }
    if (-not $ok) {
        foreach ($ep in (Get-Endpoints)) {
            $probe = (& $adb -s $ep shell echo ping 2>$null) -join ''
            if ($probe -match 'ping') { $ok = $true; break }
        }
    }
    if (-not $ok) {
        Write-Host ("[{0}] 掉线，重连中…" -f (Get-Date -Format 'HH:mm:ss')) -ForegroundColor Yellow
        if (-not (Connect-M500)) { Write-Host "  本轮没找到设备，稍后重试" -ForegroundColor DarkGray }
    }
    Start-Sleep -Seconds $IntervalSec
}
