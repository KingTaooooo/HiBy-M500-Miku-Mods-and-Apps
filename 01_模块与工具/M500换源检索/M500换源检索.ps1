#requires -Version 7.0
<#
    M500 换源检索
    作者：KingTaooooo

    用途：把"假无损"曲目换成真无损的第一步——查出这首歌的**官方发行版本**
         （哪张专辑、哪年、什么载体：CD / 数字媒体 / 黑胶），
         并生成正版商店与唱片数据库的检索链接，供你自己去买碟或买数字版本。

    为什么这么设计：流媒体平台的"无损"本身可能就是升频源，换平台不等于换到真无损；
         唯一能保证的是"唱片公司原始 CD/母带数字发行"，所以先定位官方发行，再谈取得。

    用法：
        pwsh -File "M500换源检索.ps1"                       # 默认查 3 首已知可疑曲目
        pwsh -File "M500换源检索.ps1" -Files "D:\a.flac","D:\b.flac"
        pwsh -File "M500换源检索.ps1" -OutCsv ".\换源清单.csv"
#>
[CmdletBinding()]
param(
    [string[]]$Files = @(
        "E:\M500\lib_backup_20261230\修复\认真的雪.flac",
        "E:\M500\lib_backup_20261230\修复\一吻天荒.flac",
        "E:\M500\lib_backup_20261230\修复\该死的温柔.flac"
    ),
    [string]$OutCsv = "E:\M500\01_模块与工具\M500换源检索\换源清单.csv",
    [string]$Ffmpeg = "E:\M500\01_模块与工具\M500回放增益\工具\ffmpeg.exe",
    [string]$UserAgent = "M500Tool/1.0 ( https://example.org )"
)

$ErrorActionPreference = 'Stop'
function Get-Mb([string]$url) {
    for ($i = 0; $i -lt 4; $i++) {
        $tmp = Join-Path $env:TEMP ("mb_" + [guid]::NewGuid().ToString('N') + ".json")
        & curl.exe -s -A $UserAgent -o $tmp $url 2>$null
        if ((Test-Path -LiteralPath $tmp) -and (Get-Item -LiteralPath $tmp).Length -gt 10) {
            try {
                $j = Get-Content -LiteralPath $tmp -Raw -Encoding utf8 | ConvertFrom-Json
                Remove-Item -LiteralPath $tmp -Force
                if ($j.error) { Start-Sleep -Seconds 3; continue }   # 服务端忙，退避重试
                Start-Sleep -Milliseconds 1100   # MusicBrainz 限速 1 次/秒
                return $j
            } catch { }
        }
        Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
        Start-Sleep -Seconds 3
    }
    return $null
}
function Get-Tags([string]$path) {
    $raw = & $Ffmpeg @('-hide_banner','-v','quiet','-i',$path,'-f','ffmetadata','-') 2>$null
    $h = @{}
    foreach ($line in $raw) {
        if ($line -match '^(TITLE|ARTIST|ALBUM|ALBUMARTIST|DATE)=(.*)$') {
            $k = $matches[1]; if (-not $h.ContainsKey($k)) { $h[$k] = $matches[2].Trim() }
        }
    }
    return $h
}
function Get-Dur([string]$path) {
    $o = (& $Ffmpeg @('-hide_banner','-i',$path) 2>&1) | Select-String 'Duration:'
    if ($o -and ($o -split 'Duration: ')[1] -match '(\d+):(\d+):(\d+\.?\d*)') {
        return [double]$matches[1] * 3600 + [double]$matches[2] * 60 + [double]$matches[3]
    }
    return 0
}

New-Item -ItemType Directory -Force -Path (Split-Path $OutCsv -Parent) | Out-Null
$rows = @()

foreach ($f in $Files) {
    if (-not (Test-Path -LiteralPath $f)) { Write-Host "跳过（不存在）：$f"; continue }
    $tags = Get-Tags $f
    $title = if ($tags.TITLE) { $tags.TITLE } else { [IO.Path]::GetFileNameWithoutExtension($f) }
    $artist = if ($tags.ARTIST) { $tags.ARTIST } else { $tags.ALBUMARTIST }
    $dur = Get-Dur $f

    $query = 'recording:"{0}"' -f $title
    if ($artist) { $query += ' AND artist:"{0}"' -f $artist }
    $url = "https://musicbrainz.org/ws/2/recording/?query=$([uri]::EscapeDataString($query))&fmt=json&limit=5"
    $res = Get-Mb $url
    if (-not $res -or -not $res.recordings) {
        # 带艺术家条件的查询被服务端拒绝或无限流时，退回只按标题查
        $url2 = "https://musicbrainz.org/ws/2/recording/?query=$([uri]::EscapeDataString('recording:"{0}"' -f $title))&fmt=json&limit=5"
        $res = Get-Mb $url2
    }

    $picked = $null
    if ($res -and $res.recordings) {
        # 优先选时长与本地文件接近（±3 秒）且官方发行的条目
        $best = $null; $bestScore = -1
        foreach ($rec in $res.recordings) {
            $len = if ($rec.length) { [double]$rec.length / 1000 } else { 0 }
            foreach ($rel in ($rec.releases | Where-Object { $_.status -eq 'Official' })) {
                $score = 1
                if ($len -gt 0 -and $dur -gt 0 -and [math]::Abs($len - $dur) -le 3) { $score += 2 }
                if ($score -gt $bestScore) { $bestScore = $score; $best = [pscustomobject]@{ Rec = $rec; Rel = $rel } }
            }
        }
        $picked = $best
    }

    $formats = ''
    $barcode = ''
    $mbLink = ''
    if ($picked) {
        $relId = $picked.Rel.id
        $mbLink = "https://musicbrainz.org/release/$relId"
        $detail = Get-Mb "https://musicbrainz.org/ws/2/release/$relId`?inc=media+labels+artist-credits&fmt=json"
        if ($detail) {
            $formats = (($detail.media | ForEach-Object { $_.format }) | Where-Object { $_ } | Select-Object -Unique) -join ' / '
            $barcode = $detail.barcode
        }
    }

    $kw = [uri]::EscapeDataString("$artist $title".Trim())
    $rows += [pscustomobject]@{
        文件          = [IO.Path]::GetFileName($f)
        标题          = $title
        艺术家        = $artist
        时长秒        = [math]::Round($dur, 1)
        MB命中        = if ($picked) { '是' } else { '否' }
        官方专辑      = if ($picked) { $picked.Rel.title } else { '' }
        发行日期      = if ($picked) { $picked.Rel.date } else { '' }
        载体格式      = $formats
        条码          = $barcode
        MusicBrainz   = $mbLink
        Discogs检索   = "https://www.discogs.com/search/?q=$kw&type=release"
        Qobuz检索     = "https://www.qobuz.com/search?q=$kw"
        Bandcamp检索  = "https://bandcamp.com/search?q=$kw"
        网易云检索    = "https://music.163.com/#/search/m/?s=$kw&type=1"
        QQ音乐检索    = "https://y.qq.com/n/ryqq/search?w=$kw"
    }
    Write-Host ("已查：{0} -> {1}" -f $title, $(if ($picked) { "$($picked.Rel.title) [$formats]" } else { 'MusicBrainz 未找到官方发行' }))
}

$rows | Export-Csv -LiteralPath $OutCsv -NoTypeInformation -Encoding utf8BOM
Write-Host ""
Write-Host ("清单已生成：{0}（{1} 条）" -f $OutCsv, $rows.Count)
