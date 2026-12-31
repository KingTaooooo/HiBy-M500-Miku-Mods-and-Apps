# M500 存档：把当前改动存成一个可以回退的版本点
# 用法：pwsh -File 存档.ps1 "做了什么"
param([string]$说明 = "")

$git  = "E:\tools\git\cmd\git.exe"
$repo = "E:\M500"
Set-Location $repo

$changes = & $git status --porcelain
if (-not $changes) {
    "没有改动，不用存档。"
    exit 0
}

if ([string]::IsNullOrWhiteSpace($说明)) {
    $说明 = "改动存档 " + (Get-Date -Format "MM-dd HH:mm")
}

& $git add -A | Out-Null
& $git -c core.quotepath=false commit -q -m $说明
$n    = (& $git rev-list --count HEAD).Trim()
$last = (& $git log -1 --pretty=format:"%h  %s").Trim()
"已存档：第 $n 版   $last"

# 存档成功后顺带同步云端；没网或失败只提示，不影响存档结果
$sync = Join-Path $PSScriptRoot "同步.ps1"
if (Test-Path $sync) {
    & $sync
}
