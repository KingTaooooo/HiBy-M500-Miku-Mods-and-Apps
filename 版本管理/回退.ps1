# M500 回退：列出所有版本点，按序号退回某一版
# 用法：pwsh -File 回退.ps1          → 只列版本
#       pwsh -File 回退.ps1 2        → 退回第 2 版（越靠前越新）
param([int]$版本 = 0)

$git  = "E:\tools\git\cmd\git.exe"
$repo = "E:\M500"
Set-Location $repo

$raw  = & $git log --pretty=format:"%h|%ad|%s" --date=format:"%m-%d %H:%M" 
$list = @($raw | Select-Object -First 12)

if ($list.Count -eq 0) { "还没有任何版本点。"; exit 0 }

$i = 1
foreach ($line in $list) {
    $p = $line -split '\|', 3
    "$i.  $($p[1])   $($p[2])"
    $i++
}
""
"当前共 $((& $git rev-list --count HEAD).Trim()) 个版本点，上面只列最近 12 个。"

if ($版本 -le 0) {
    "要退回某一版：  pwsh -File 回退.ps1 序号"
    exit 0
}
if ($版本 -gt $list.Count) {
    "序号超出范围（只有 $($list.Count) 个可选）。"
    exit 1
}

$target = $list[$版本 - 1]
$hash   = ($target -split '\|')[0]

# 回退前先把当前状态自动存一份，免得把没存的东西弄丢
$changes = & $git status --porcelain
if ($changes) {
    & $git add -A | Out-Null
    & $git -c core.quotepath=false commit -q -m ("回退前自动存档 " + (Get-Date -Format "MM-dd HH:mm")) | Out-Null
}

& $git reset --hard $hash | Out-Null
$desc = ($target -split '\|', 3)[2]
"已回退到：$desc（$hash）"
"回退前那份改动也留着，想再走回去用  pwsh -File 回退.ps1 1"
