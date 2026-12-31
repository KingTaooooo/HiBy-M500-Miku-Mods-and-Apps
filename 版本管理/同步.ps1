# M500 同步：把本地版本点推到云端（GitHub）
# 用法：pwsh -File 同步.ps1
$git  = "E:\tools\git\cmd\git.exe"
$repo = "E:\M500"
Set-Location $repo

$remote = & $git remote get-url origin 2>$null
if (-not $remote) {
    "没有配置云端仓库，跳过同步。"
    exit 0
}

$env:GIT_TERMINAL_PROMPT = "0"
$env:GCM_INTERACTIVE     = "never"

$job = Start-Job -ScriptBlock {
    param($g, $r)
    Set-Location $r
    $o = & $g push origin main 2>&1
    [pscustomobject]@{ Code = $LASTEXITCODE; Out = ($o -join " | ") }
} -ArgumentList $git, $repo

if (-not (Wait-Job $job -Timeout 120)) {
    Stop-Job $job
    Remove-Job $job -Force
    "云端同步超时，网络可能不畅，稍后再运行一次本命令。"
    exit 1
}

$res = Receive-Job $job
Remove-Job $job -Force

if ($res.Code -eq 0) {
    "已同步云端：$remote"
    exit 0
}

"云端同步失败：" + $res.Out
exit 1
