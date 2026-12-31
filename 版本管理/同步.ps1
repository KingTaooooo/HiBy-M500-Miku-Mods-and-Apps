# M500 同步：把本地版本点推到云端（GitHub）
# 用法：pwsh -File 同步.ps1
# 先直连推一次；直连不通且本机有 SOCKS5 代理（v2rayN 默认 127.0.0.1:10808）时自动改走代理。
param(
    [int]$TimeoutSeconds = 45,
    [string]$ProxyPort = "10808"
)
$git  = "E:\tools\git\cmd\git.exe"
$repo = "E:\M500"
Set-Location $repo

$remote = & $git remote get-url origin 2>$null
if (-not $remote) {
    "没有配置云端仓库，跳过同步。"
    exit 0
}

function Invoke-PushOnce {
    param($Proxy)
    $out = Start-Job -ScriptBlock {
        param($g, $r, $p)
        $env:GIT_TERMINAL_PROMPT = "0"
        $env:GCM_INTERACTIVE     = "never"
        Set-Location $r
        if ($p) {
            $o = & $g -c "http.proxy=$p" push origin main 2>&1
        } else {
            $o = & $g push origin main 2>&1
        }
        [pscustomobject]@{ Code = $LASTEXITCODE; Out = ($o -join " | ") }
    } -ArgumentList $git, $repo, $Proxy

    if (-not (Wait-Job $out -Timeout $TimeoutSeconds)) {
        Stop-Job $out
        Remove-Job $out -Force
        return [pscustomobject]@{ Code = 124; Out = "连接超时" }
    }
    $res = Receive-Job $out
    Remove-Job $out -Force
    return $res
}

function Test-LocalProxy {
    param($Port)
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $async = $client.BeginConnect("127.0.0.1", [int]$Port, $null, $null)
        if (-not $async.AsyncWaitHandle.WaitOne(800)) { return $false }
        $client.EndConnect($async)
        return $true
    } catch {
        return $false
    } finally {
        $client.Close()
    }
}

$res = Invoke-PushOnce -Proxy $null
if ($res.Code -eq 0) {
    "已同步云端：$remote"
    exit 0
}

if (Test-LocalProxy -Port $ProxyPort) {
    $res2 = Invoke-PushOnce -Proxy ("socks5h://127.0.0.1:" + $ProxyPort)
    if ($res2.Code -eq 0) {
        "已同步云端（直连不通，已走本机代理）：$remote"
        exit 0
    }
    "云端同步失败（直连与本机代理都不通）：" + $res2.Out
    exit 1
}

"云端同步失败（直连不通，本机也没有可用代理）：" + $res.Out
exit 1
