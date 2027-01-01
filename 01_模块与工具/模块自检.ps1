<#
M500 Magisk 模块交付前自检 v1.0
用途：发布任何模块 zip 之前跑一次，把「人工问一次查一次」的 bug 变成机器检查。

检查项：
  1) shellcheck 静态分析（语法/引用/未定义变量/可移植性/死变量）
  2) 换行符必须是 LF，不能有 CRLF（Magisk 官方硬性要求）
  3) 不能有 UTF-8 BOM
  4) module.prop：id 正则、必填字段、versionCode 为整数、author 署名
  5) 脚本内日志版本号与 module.prop 是否一致（版本对不上是历史高发 bug）
  6) 是否硬编码 /data/adb/modules/...（官方要求用 MODDIR=${0%/*}）
  7) 残留备份文件（*.orig *.bak *bak *~）—— 版本混乱的根源
  8) sepolicy.rule 每行是否都是合法 magiskpolicy 语句

用法：
  pwsh -File 模块自检.ps1                 # 检查默认根目录
  pwsh -File 模块自检.ps1 -Root D:\xxx    # 指定根目录
  pwsh -File 模块自检.ps1 -Report         # 同时写出 自检报告.txt
#>
param(
    [string]$Root = 'E:\M500\01_模块与工具',
    [string]$ShellCheck,
    [switch]$Report
)
[Console]::OutputEncoding = [Text.Encoding]::UTF8

if (-not (Test-Path -LiteralPath $Root)) { Write-Output "根目录不存在: $Root"; exit 2 }

# ---------- 找 shellcheck ----------
if (-not $ShellCheck) {
    $c = Get-Command shellcheck -ErrorAction SilentlyContinue
    if ($c) { $ShellCheck = $c.Source }
    else {
        $p = Join-Path $env:LOCALAPPDATA 'Microsoft\WinGet\Packages'
        $exe = Get-ChildItem -Path $p -Recurse -Filter shellcheck.exe -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($exe) { $ShellCheck = $exe.FullName }
    }
}
$hasSC = $ShellCheck -and (Test-Path -LiteralPath $ShellCheck)

$out = [System.Collections.Generic.List[string]]::new()
function W([string]$s) { $out.Add($s); Write-Output $s }

$problems = 0
$warns = 0
$notes = 0

W "=== M500 模块自检 $((Get-Date).ToString('yyyy-MM-dd HH:mm')) ==="
if ($hasSC) { W "shellcheck: $((& $ShellCheck --version 2>&1 | Select-String 'version:').ToString().Trim())" }
else { W "!! 未找到 shellcheck，静态分析已跳过（winget install --id koalaman.shellcheck）" }
W ''

# 只检查真正会被 Magisk 安装/执行的目录：含 module.prop 的目录 + 其 MODDIR 映射的已知目录
$modDirs = Get-ChildItem -LiteralPath $Root -Directory | Where-Object {
    $mp = Join-Path $_.FullName 'module.prop'
    $sv = Join-Path $_.FullName 'service.sh'
    (Test-Path -LiteralPath $mp) -or (Test-Path -LiteralPath $sv)
}

$textExt = @('.sh', '.prop', '.rule', '.conf', '.cfg', '.txt', '.awk')

foreach ($d in $modDirs) {
    $name = $d.Name
    $prop = Join-Path $d.FullName 'module.prop'
    $scriptFiles = Get-ChildItem -LiteralPath $d.FullName -File -Recurse |
        Where-Object { $_.Extension -in $textExt -and $_.FullName -notmatch '\\源码\\' } |
        Where-Object { $_.Name -notin @('说明.txt') -and $_.Extension -ne '.txt' }

    # 只检查目录根部的脚本（子目录里的探针脚本不参与打包，仅提示）
    $rootScripts = $scriptFiles | Where-Object { $_.DirectoryName -eq $d.FullName }

    W "── $name"

    # ---- module.prop ----
    $mVersion = $null; $mVerCode = $null; $mId = $null; $mAuthor = $null
    if (Test-Path -LiteralPath $prop) {
        $kv = @{}
        Get-Content -LiteralPath $prop -Encoding UTF8 | ForEach-Object {
            if ($_ -match '^\s*([A-Za-z][A-Za-z0-9_]*)\s*=\s*(.*)$') { $kv[$matches[1]] = $matches[2].Trim() }
        }
        $mId = $kv['id']; $mVersion = $kv['version']; $mVerCode = $kv['versionCode']; $mAuthor = $kv['author']

        foreach ($req in 'id', 'name', 'version', 'versionCode', 'author', 'description') {
            if (-not $kv.ContainsKey($req)) { W "   [问题] module.prop 缺少必填字段 $req"; $problems++ }
        }
        if ($mId -and $mId -notmatch '^[a-zA-Z][a-zA-Z0-9._-]+$') { W "   [问题] module.prop id 不符合 ^[a-zA-Z][a-zA-Z0-9._-]+$ : $mId"; $problems++ }
        if ($mVerCode -and $mVerCode -notmatch '^\d+$') { W "   [问题] versionCode 必须是整数，现在是: $mVerCode"; $problems++ }
        if ($mAuthor -and $mAuthor -ne 'KingTaooooo') { W "   [提示] author=$mAuthor（署名规范是 KingTaooooo）"; $notes++ }
        W "   id=$mId version=$mVersion versionCode=$mVerCode"
    }
    else {
        W "   [提示] 目录内无 module.prop（非打包目录？）"; $notes++
    }

    # ---- 换行符 / BOM ----
    $crlfFiles = @(); $bomFiles = @()
    foreach ($f in $scriptFiles) {
        $bytes = [IO.File]::ReadAllBytes($f.FullName)
        if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) { $bomFiles += $f.Name }
        $crlf = $false
        for ($i = 0; $i -lt $bytes.Length - 1; $i++) { if ($bytes[$i] -eq 0x0D -and $bytes[$i + 1] -eq 0x0A) { $crlf = $true; break } }
        if ($crlf) { $crlfFiles += $f.Name }
    }
    if ($crlfFiles.Count -gt 0) { W "   [问题] CRLF 换行（Magisk 要求 LF）: $($crlfFiles -join ', ')"; $problems++ }
    if ($bomFiles.Count -gt 0) { W "   [问题] 含 UTF-8 BOM: $($bomFiles -join ', ')"; $problems++ }

    # ---- 硬编码路径 ----
    $hard = @()
    foreach ($f in $rootScripts) {
        if ($f.Extension -ne '.sh') { continue }
        $ln = 0
        $prev = ''
        Get-Content -LiteralPath $f.FullName -Encoding UTF8 | ForEach-Object {
            $ln++
            $line = $_
            $skip = ($prev -match 'selfcheck-allow')
            $prev = $line
            if ($skip) { return }
            if ($line -match '^\s*#') { return }
            if ($line -match '\|\|\s*MODDIR\s*=\s*/data/adb/modules/') { return }   # 官方 MODDIR=${0%/*} 之后的兜底保险
            if ($line -match '/data/adb/modules/') { $hard += "$($f.Name):$ln" }
        }
    }
    if ($hard.Count -gt 0) { W "   [提示] 硬编码 /data/adb/modules/（官方建议 MODDIR=`${0%/*}）: $($hard -join ', ')"; $notes++ }

    # ---- 残留备份 ----
    $junk = Get-ChildItem -LiteralPath $d.FullName -File -Recurse -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match '(\.orig|\.bak\d*|bak$|\.save|~$)' }
    if ($junk) { W "   [问题] 残留备份文件: $(($junk | ForEach-Object Name) -join ', ')"; $problems++ }

    # ---- sepolicy.rule ----
    $rule = Join-Path $d.FullName 'sepolicy.rule'
    if (Test-Path -LiteralPath $rule) {
        $bad = @(); $ln = 0
        Get-Content -LiteralPath $rule -Encoding UTF8 | ForEach-Object {
            $ln++
            $t = $_.Trim()
            if ($t -eq '' -or $t.StartsWith('#')) { return }
            if ($t -notmatch '^(allow|dontaudit|type|typeattribute|permissive|attributetype)\b') { $bad += "line $ln" }
        }
        if ($bad.Count -gt 0) { W "   [问题] sepolicy.rule 非法行: $($bad -join ', ')"; $problems++ }
    }

    # ---- 版本号一致性 ----
    if ($mVersion) {
        $mv = $mVersion -replace '^[vV]', ''
        # 只看代码：整行注释跳过，行尾注释（空白+#）也剥掉。
        # 不剥行尾注释就会把 `CUT_DATA=0   # v4.1：实测…` 这种历史说明当成当前版本号（实测误报过）。
        $hits = @{}
        foreach ($f in $rootScripts) {
            if ($f.Extension -ne '.sh') { continue }
            foreach ($line in Get-Content -LiteralPath $f.FullName -Encoding UTF8) {
                if ($line -match '^\s*#') { continue }
                $code = $line -replace '\s+#.*$', ''
                foreach ($mm in [regex]::Matches($code, 'v(\d+\.\d+)')) {
                    $k = $mm.Groups[1].Value
                    if ($hits.ContainsKey($k)) { $hits[$k]++ } else { $hits[$k] = 1 }
                }
            }
        }
        if ($hits.Count -gt 0) {
            $top = $hits.GetEnumerator() | Sort-Object Value -Descending | Select-Object -First 1
            if ($top.Key -ne ($mv -replace '(\d+\.\d+).*', '$1')) {
                W "   [问题] 脚本内版本号 v$($top.Key)（出现 $($top.Value) 次）与 module.prop $mVersion 不一致"; $problems++
            }
        }
    }

    # ---- shellcheck ----
    if ($hasSC) {
        $err = 0; $wrn = 0; $nte = 0; $detail = @()
        foreach ($f in $rootScripts) {
            if ($f.Extension -ne '.sh') { continue }
            $r = & $ShellCheck -s sh -f gcc $f.FullName 2>&1
            foreach ($l in @($r)) {
                $s = "$l"
                if ($s -notmatch ': (error|warning|note|style|info):') { continue }
                if ($s -match ': error:') { $err++ }
                elseif ($s -match ': warning:') { $wrn++ }
                else { $nte++ }
                $detail += $s.Replace("$($d.FullName)\", '')
            }
        }
        if ($err -gt 0) { W "   [问题] shellcheck: $err error / $wrn warning / $nte note"; $problems++ }
        elseif ($wrn -gt 0) { W "   [提示] shellcheck: $wrn warning / $nte note"; $warns++ }
        elseif ($nte -gt 0) { W "   [提示] shellcheck: $nte note"; $notes++ }
        else { W "   [通过] shellcheck 无告警" }
        foreach ($l in $detail) { W "      $l" }
    }
    W ''
}

# ---- Xposed App 源码契约（不是 Magisk 模块，单独按源码查） ----
# 桌面图片内存修复（com.kingtaooooo.m500lmem）的 P2/P3 契约：
#   P2 本机系统不向桌面投递 TRIM_MEMORY_UI_HIDDEN(20)，源码必须写明这条结构性事实，
#      且不得出现按 L20 触发的清理分支（写了也不会被调用，等于无效逻辑）。
#   P3 日志闸首轮明细不超过 5 次；logBigStack 只打一行摘要，不打多行调用栈。
$lmemSrc = Join-Path $Root 'M500桌面内存修复\源码\app\com\kingtaooooo\m500lmem\Hook.java'
W "--- 桌面图片内存修复源码契约 ---"
if (-not (Test-Path -LiteralPath $lmemSrc)) {
    W "   [提示] 未找到 $lmemSrc，跳过"
    $notes++
} else {
    $lines = Get-Content -LiteralPath $lmemSrc -Encoding UTF8
    $code = @()
    $inBlock = $false
    foreach ($line in $lines) {
        $t = $line.Trim()
        if ($inBlock) { if ($t -like '*/*') { $inBlock = $false }; continue }
        if ($t.StartsWith('/*')) { if ($t -notlike '*/*') { $inBlock = $true }; continue }
        if ($t.StartsWith('//') -or $t.StartsWith('*')) { continue }
        $code += ($line -replace '//.*$', '')
    }
    $allText = $lines -join "`n"
    $codeText = $code -join "`n"

    if ($allText -notmatch 'pendingUiClean') {
        W "   [问题] P2 契约缺失：源码没写明「系统不投递 TRIM_MEMORY_UI_HIDDEN、pendingUiClean 不被消费」"
        $problems++
    } else { W "   [通过] P2 结构性事实已在源码注释写明" }

    if ($codeText -match 'TRIM_MEMORY_UI_HIDDEN|==\s*20\b') {
        W "   [问题] P2 契约违规：代码里出现按 UI_HIDDEN(20) 触发的清理分支"
        $problems++
    } else { W "   [通过] 没有按 L20 触发的清理分支" }

    $loose = [regex]::Matches($codeText, 'Logs\s*<=\s*(1[0-9]|[2-9][0-9])')
    if ($loose.Count -gt 0) {
        W "   [问题] P3 契约违规：日志闸首轮明细还有 $($loose.Count) 处超过 5 次（$((($loose | ForEach-Object Value) -join ', ')) )"
        $problems++
    } else { W "   [通过] 日志闸首轮明细已收紧到 5 次以内" }

    if ($codeText -match '\\n\s+at\s') {
        W "   [问题] P3 契约违规：还在拼多行调用栈（应只留一行摘要）"
        $problems++
    } else { W "   [通过] logBigStack 只打一行摘要" }
}
W ''

W "=== 汇总：$problems 项需处理 / $warns 项警告 / $notes 项提示 ==="
if ($problems -eq 0) { W "可以打包交付。" } else { W "先修上面标 [问题] 的项，再打包。" }
if ($Report) {
    $rp = Join-Path $Root '自检报告.txt'
    $out -join "`r`n" | Set-Content -LiteralPath $rp -Encoding UTF8
    Write-Output "报告已写入: $rp"
}
