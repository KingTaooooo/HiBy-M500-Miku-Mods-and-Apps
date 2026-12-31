# M500 回放增益 · 电脑端批量工具
# 用途：用电脑算力批量分析 FLAC 响度（EBU R128 / BS.1770-4），并把 ReplayGain 标签写回文件。
# 特点：只重写 VORBIS_COMMENT 标签块，音频帧整段原样搬运；写前校验、写后对账，失败自动还原。
# 参数：
#   -Path <目录>   处理电脑上的某个音乐目录
#   -Device        处理手机/播放器上的曲库（adb 拉取 → 电脑分析 → 写标签 → 推回）
#   -Target <数值> 参考响度，默认 -18 LUFS（ReplayGain 2.0）
#   -Jobs <数量>   并行 ffmpeg 进程数，默认 8
#   -Preview       只分析、只出表，不写标签
param(
    [string]$Path,
    [switch]$Device,
    [double]$Target = -18.0,
    [int]$Jobs = 8,
    [switch]$Preview,
    [string]$Csv
)

$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$ffmpeg = @(
    (Join-Path $here "工具\ffmpeg.exe"),
    (Join-Path $here "..\工具\ffmpeg.exe"),
    (Join-Path $here "ffmpeg.exe"),
    "ffmpeg"
) | Where-Object { $_ -eq "ffmpeg" -or (Test-Path $_) } | Select-Object -First 1
$adb = "C:\Users\KingT\AppData\Local\Android\Sdk\platform-tools\adb.exe"

Add-Type -TypeDefinition @"
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;

public class FlacRg {
    public class Info {
        public long audioOffset;
        public long audioLength;
        public Dictionary<string,string> tags = new Dictionary<string,string>(StringComparer.OrdinalIgnoreCase);
        public long samples;
        public int sampleRate, bits, channels;
    }
    class Block { public int type; public byte[] data; }

    static int U24(byte[] d, int p) { return (d[p] << 16) | (d[p+1] << 8) | d[p+2]; }
    static int I32(byte[] d, int p) { return d[p] | (d[p+1] << 8) | (d[p+2] << 16) | (d[p+3] << 24); }

    public static Info Read(string path) {
        var info = new Info();
        var blocks = new List<Block>();
        using (var fs = new FileStream(path, FileMode.Open, FileAccess.Read)) {
            var br = new BinaryReader(fs);
            var h = br.ReadBytes(4);
            if (h[0]=='I' && h[1]=='D' && h[2]=='3') {
                var sz = br.ReadBytes(6);
                int n = ((sz[0]&0x7f)<<21)|((sz[1]&0x7f)<<14)|((sz[2]&0x7f)<<7)|(sz[3]&0x7f);
                br.BaseStream.Seek(10 + n, SeekOrigin.Begin);
                h = br.ReadBytes(4);
            }
            if (!(h[0]=='f'&&h[1]=='L'&&h[2]=='a'&&h[3]=='C')) throw new IOException("不是有效的 FLAC 文件");
            bool last = false;
            while (!last) {
                var hdr = br.ReadBytes(4);
                last = (hdr[0] & 0x80) != 0;
                int type = hdr[0] & 0x7f;
                int len = U24(hdr, 1);
                var b = new Block { type = type, data = br.ReadBytes(len) };
                blocks.Add(b);
                if (blocks.Count > 128) throw new IOException("元数据块数量异常");
            }
            info.audioOffset = br.BaseStream.Position;
            info.audioLength = br.BaseStream.Length - info.audioOffset;
        }
        foreach (var b in blocks) {
            if (b.type == 0 && b.data.Length >= 34) {
                var d = b.data;
                info.sampleRate = ((d[10]&0xff)<<12) | ((d[11]&0xff)<<4) | ((d[12]&0xf0)>>4);
                info.channels = ((d[12]&0x0e)>>1) + 1;
                info.bits = (((d[12]&0x01)<<4) | ((d[13]&0xf0)>>4)) + 1;
                info.samples = ((long)(d[13]&0x0f)<<32) | ((long)(d[14]&0xff)<<24) | ((long)(d[15]&0xff)<<16)
                             | ((long)(d[16]&0xff)<<8) | (long)(d[17]&0xff);
            } else if (b.type == 4) {
                var d = b.data;
                int vlen = I32(d, 0);
                int p = 4 + vlen;
                if (p + 4 > d.Length) continue;
                int count = I32(d, p); p += 4;
                for (int i = 0; i < count && p + 4 <= d.Length; i++) {
                    int len = I32(d, p); p += 4;
                    if (len < 0 || p + len > d.Length) break;
                    var s = Encoding.UTF8.GetString(d, p, len); p += len;
                    int eq = s.IndexOf('=');
                    if (eq > 0) info.tags[s.Substring(0, eq)] = s.Substring(eq + 1);
                }
            }
        }
        return info;
    }

    static byte[] Le32(int v) => new byte[]{(byte)v,(byte)(v>>8),(byte)(v>>16),(byte)(v>>24)};

    static byte[] DigestRange(string path, long off, int len) {
        using (var fs = new FileStream(path, FileMode.Open, FileAccess.Read))
        using (var sha = SHA256.Create()) {
            fs.Seek(off, SeekOrigin.Begin);
            var buf = new byte[Math.Max(1, Math.Min(len, (int)(fs.Length - off)))];
            int n = fs.Read(buf, 0, buf.Length);
            return sha.ComputeHash(buf, 0, Math.Max(n, 0));
        }
    }

    public static void Write(string path, Dictionary<string,string> add) {
        var blocks = new List<Block>();
        long audioOffset;
        byte[] digestBefore;
        var mtime = File.GetLastWriteTimeUtc(path);
        long origLen = new FileInfo(path).Length;

        using (var fs = new FileStream(path, FileMode.Open, FileAccess.Read)) {
            var br = new BinaryReader(fs);
            var h = br.ReadBytes(4);
            if (h[0]=='I' && h[1]=='D' && h[2]=='3') {
                var sz = br.ReadBytes(6);
                int n = ((sz[0]&0x7f)<<21)|((sz[1]&0x7f)<<14)|((sz[2]&0x7f)<<7)|(sz[3]&0x7f);
                br.BaseStream.Seek(10 + n, SeekOrigin.Begin);
                h = br.ReadBytes(4);
            }
            if (!(h[0]=='f'&&h[1]=='L'&&h[2]=='a'&&h[3]=='C')) throw new IOException("不是有效的 FLAC 文件");
            bool last = false;
            while (!last) {
                var hdr = br.ReadBytes(4);
                last = (hdr[0] & 0x80) != 0;
                int type = hdr[0] & 0x7f;
                int len = U24(hdr, 1);
                blocks.Add(new Block { type = type, data = br.ReadBytes(len) });
            }
            audioOffset = br.BaseStream.Position;
        }
        digestBefore = DigestRange(path, audioOffset, 65536);

        string vendor = "KingTaooooo M500 回放增益";
        var keep = new List<string>();
        foreach (var b in blocks) {
            if (b.type != 4) continue;
            var d = b.data;
            int vlen = I32(d, 0);
            if (vlen > 0 && vlen <= d.Length - 4) vendor = Encoding.UTF8.GetString(d, 4, vlen);
            int p = 4 + vlen;
            if (p + 4 > d.Length) continue;
            int count = I32(d, p); p += 4;
            for (int i = 0; i < count && p + 4 <= d.Length; i++) {
                int len = I32(d, p); p += 4;
                if (len < 0 || p + len > d.Length) break;
                var s = Encoding.UTF8.GetString(d, p, len); p += len;
                int eq = s.IndexOf('=');
                string key = eq > 0 ? s.Substring(0, eq).ToUpperInvariant() : "";
                if (key.StartsWith("REPLAYGAIN_") || key.StartsWith("R128_")) continue;
                if (add.Keys.Any(k => string.Equals(k, key, StringComparison.OrdinalIgnoreCase))) continue;
                keep.Add(s);
            }
        }
        foreach (var kv in add) keep.Add(kv.Key + "=" + kv.Value);

        var ms = new MemoryStream();
        var vb = Encoding.UTF8.GetBytes(vendor);
        ms.Write(BitConverter.GetBytes(vb.Length), 0, 4); ms.Write(vb, 0, vb.Length);
        ms.Write(BitConverter.GetBytes(keep.Count), 0, 4);
        foreach (var s in keep) {
            var sb = Encoding.UTF8.GetBytes(s);
            ms.Write(BitConverter.GetBytes(sb.Length), 0, 4); ms.Write(sb, 0, sb.Length);
        }
        var vcData = ms.ToArray();
        if (vcData.Length > 0xFFFFFF) throw new IOException("标签过大");

        bool hasVc = blocks.Any(b => b.type == 4);
        if (!hasVc) blocks.Insert(Math.Min(1, blocks.Count), new Block { type = 4, data = vcData });
        else foreach (var b in blocks) if (b.type == 4) b.data = vcData;

        var tmp = path + ".rg.tmp";
        var bak = path + ".rg.bak";
        if (File.Exists(tmp)) File.Delete(tmp);
        using (var outf = new FileStream(tmp, FileMode.Create, FileAccess.Write))
        using (var bw = new BinaryWriter(outf)) {
            bw.Write(new byte[]{(byte)'f',(byte)'L',(byte)'a',(byte)'C'});
            for (int i = 0; i < blocks.Count; i++) {
                bool isLast = i == blocks.Count - 1;
                bw.Write((byte)((isLast ? 0x80 : 0) | blocks[i].type));
                bw.Write((byte)((blocks[i].data.Length >> 16) & 0xff));
                bw.Write((byte)((blocks[i].data.Length >> 8) & 0xff));
                bw.Write((byte)(blocks[i].data.Length & 0xff));
                bw.Write(blocks[i].data);
            }
            bw.Flush();
            using (var src = new FileStream(path, FileMode.Open, FileAccess.Read)) {
                src.Seek(audioOffset, SeekOrigin.Begin);
                src.CopyTo(outf);
            }
        }

        var after = Read(tmp);
        if (after.audioLength != origLen - audioOffset) { File.Delete(tmp); throw new IOException("写入后校验失败：音频帧长度不一致"); }
        foreach (var k in add.Keys) if (!after.tags.ContainsKey(k)) { File.Delete(tmp); throw new IOException("写入后校验失败：标签未落盘"); }

        if (File.Exists(bak)) File.Delete(bak);
        File.Move(path, bak);
        File.Move(tmp, path);
        var chk = Read(path);
        var digestAfter = DigestRange(path, chk.audioOffset, 65536);
        bool ok = digestBefore.SequenceEqual(digestAfter) && add.Keys.All(k => chk.tags.ContainsKey(k));
        if (!ok) {
            File.Delete(path);
            File.Move(bak, path);
            throw new IOException("音频帧校验不一致，已还原原文件");
        }
        File.Delete(bak);
        File.SetLastWriteTimeUtc(path, mtime);
    }
}
"@

function Invoke-Ebur128([string]$file) {
    $out = & $ffmpeg -hide_banner -nostats -i $file -af ebur128=peak=true -f null - 2>&1
    $i = $null; $pk = $null
    foreach ($line in $out) {
        if ($line -match '^\s+I:\s+(-?[\d\.]+) LUFS') { $i = [double]$Matches[1] }
        if ($line -match '^\s+Peak:\s+(-?[\d\.]+) dBFS') { $pk = [double]$Matches[1] }
    }
    if ($null -eq $i) { throw "无法解析响度：$file" }
    $peak = if ($null -ne $pk) { [Math]::Pow(10, $pk / 20.0) } else { 0.0 }
    [pscustomobject]@{ lufs = $i; peak = $peak }
}

# ---------- 收集文件 ----------
$work = $null
$files = @()
if ($Device) {
    if (-not (Test-Path $adb)) { throw "找不到 adb：$adb" }
    $work = Join-Path $env:TEMP ("r128pc_" + [guid]::NewGuid().ToString("N").Substring(0, 6))
    New-Item -ItemType Directory -Force $work | Out-Null
    $remoteList = & $adb -d shell "find /sdcard/Music /storage/*/Music -name '*.flac' 2>/dev/null"
    $remoteList = $remoteList | Where-Object { $_ -match '^/' } | Sort-Object -Unique
    $i = 0
    foreach ($r in $remoteList) {
        $i++
        $local = Join-Path $work ("f{0:D3}.flac" -f $i)
        & $adb -d pull "$r" $local | Out-Null
        $files += [pscustomobject]@{ remote = $r; local = $local }
    }
    Write-Host ("已从设备拉取 {0} 个文件到临时目录" -f $files.Count)
} else {
    if (-not $Path) { throw "请用 -Path 指定音乐目录，或用 -Device 处理设备曲库" }
    $files = Get-ChildItem -LiteralPath $Path -Recurse -Filter *.flac -File |
             ForEach-Object { [pscustomobject]@{ remote = $null; local = $_.FullName } }
    Write-Host ("目录内共有 {0} 个 FLAC 文件" -f $files.Count)
}
if ($files.Count -eq 0) { throw "没有找到可处理的 FLAC 文件" }

# ---------- 并行分析 ----------
$sw = [Diagnostics.Stopwatch]::StartNew()
$parsed = New-Object System.Collections.ArrayList
$queue = New-Object System.Collections.Queue
foreach ($f in $files) { $queue.Enqueue($f) }
$running = @()
$total = $files.Count
$done = 0
$jobs = [Math]::Max(1, [Math]::Min($Jobs, [Environment]::ProcessorCount))

while ($queue.Count -gt 0 -or $running.Count -gt 0) {
    while ($running.Count -lt $jobs -and $queue.Count -gt 0) {
        $item = $queue.Dequeue()
        $errFile = "$($item.local).err"
        if (Test-Path $errFile) { Remove-Item $errFile -Force }
        $argStr = "-hide_banner -nostats -i `"$($item.local)`" -af ebur128=peak=true -f null -"
        $proc = Start-Process -FilePath $ffmpeg -ArgumentList $argStr -RedirectStandardError $errFile -NoNewWindow -PassThru
        $running += [pscustomobject]@{ proc = $proc; item = $item; err = $errFile }
    }
    Start-Sleep -Milliseconds 80
    foreach ($r in @($running)) {
        if (-not $r.proc.HasExited) { continue }
        $running = $running | Where-Object { $_ -ne $r }
        $done++
        $text = if (Test-Path $r.err) { Get-Content $r.err -Encoding UTF8 } else { @() }
        Remove-Item $r.err -Force -ErrorAction SilentlyContinue
        $i = $null; $pk = $null
        foreach ($line in $text) {
            if ($line -match '^\s+I:\s+(-?[\d\.]+) LUFS') { $i = [double]$Matches[1] }
            if ($line -match '^\s+Peak:\s+(-?[\d\.]+) dBFS') { $pk = [double]$Matches[1] }
        }
        if ($null -ne $i) {
            $peak = if ($null -ne $pk) { [Math]::Pow(10, $pk / 20.0) } else { 0.0 }
            [void]$parsed.Add([pscustomobject]@{
                remote = $r.item.remote; local = $r.item.local
                lufs = $i; peak = $peak
                folder = [IO.Path]::GetDirectoryName(($r.item.remote, $r.item.local | Where-Object { $_ } | Select-Object -First 1))
            })
        } else {
            Write-Host ("分析失败：{0}" -f (Split-Path -Leaf $r.item.local))
        }
        Write-Progress -Activity "分析响度" -Status ("$done / $total") -PercentComplete ([Math]::Min(100, 100 * $done / $total))
    }
}$sw.Stop()
$list = $parsed.ToArray()
Write-Host ("分析完成：{0} 首，用时 {1:N1} 秒（{2} 并行）" -f $list.Count, $sw.Elapsed.TotalSeconds, $jobs)

# ---------- 计算增益（含专辑聚合：按 ALBUM/ALBUMARTIST 标签分组，不是按目录） ----------
# 依据：ReplayGain 专辑增益只在「同一专辑的多轨」里才有意义；
# 若一首一个独立单曲（目录里几十首不同专辑），写专辑增益等于乱降增益，必须不写。
foreach ($t in $list) {
    $tagAlbum = ""; $tagArtist = ""
    try {
        $info = [FlacRg]::Read($t.local)
        if ($info.tags.ContainsKey("ALBUM")) { $tagAlbum = $info.tags["ALBUM"].Trim() }
        if ($info.tags.ContainsKey("ALBUMARTIST")) { $tagArtist = $info.tags["ALBUMARTIST"].Trim() }
        elseif ($info.tags.ContainsKey("ARTIST")) { $tagArtist = $info.tags["ARTIST"].Trim() }
    } catch { }
    if ($tagAlbum) { $t | Add-Member -NotePropertyName albumKey -NotePropertyValue ("$tagArtist|$tagAlbum") -Force }
    else { $t | Add-Member -NotePropertyName albumKey -NotePropertyValue ("solo|" + [guid]::NewGuid().ToString("N")) -Force }
}

$table = @()
foreach ($g in ($list | Group-Object albumKey)) {
    $multi = $g.Count -ge 2 -and -not $g.Name.StartsWith("solo|")
    if ($multi) {
        $energy = ($g.Group | ForEach-Object { [Math]::Pow(10, $_.lufs / 10.0) } | Measure-Object -Average).Average
        $albumGain = $Target - (10 * [Math]::Log10($energy))
        $albumPeak = ($g.Group | Measure-Object -Property peak -Maximum).Maximum
    } else {
        $albumGain = $null; $albumPeak = $null
    }
    foreach ($t in $g.Group) {
        $table += [pscustomobject]@{
            文件 = if ($t.remote) { $t.remote } else { Split-Path -Leaf $t.local }
            路径 = $t.local
            远程 = $t.remote
            响度 = [Math]::Round($t.lufs, 1)
            增益 = [Math]::Round($Target - $t.lufs, 1)
            峰值 = [Math]::Round($t.peak, 3)
            专辑增益 = if ($null -ne $albumGain) { [Math]::Round($albumGain, 1) } else { $null }
            专辑峰值 = if ($null -ne $albumPeak) { [Math]::Round($albumPeak, 3) } else { $null }
        }
    }
}
$sorted = $table | Sort-Object 响度 -Descending
($sorted | Format-Table -AutoSize | Out-String -Width 200) | Write-Host
if ($Csv) { $sorted | Export-Csv -LiteralPath $Csv -NoTypeInformation -Encoding UTF8; Write-Host ("结果已导出：{0}" -f $Csv) }

if ($Preview) {
    Write-Host "预览模式：未写入任何文件。"
    if ($work) { Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue }
    return
}

# ---------- 写入标签 ----------
$ok = 0; $fail = 0; $changed = @()
foreach ($t in $table) {
    try {
        $info = [FlacRg]::Read($t.路径)
        $add = [System.Collections.Generic.Dictionary[string,string]]::new()
        $add["REPLAYGAIN_TRACK_GAIN"] = ("{0:+0.00;-0.00} dB" -f $t.增益)
        $add["REPLAYGAIN_TRACK_PEAK"] = ("{0:0.000000}" -f $t.峰值)
        if ($null -ne $t.专辑增益) {
            $add["REPLAYGAIN_ALBUM_GAIN"] = ("{0:+0.00;-0.00} dB" -f $t.专辑增益)
            $add["REPLAYGAIN_ALBUM_PEAK"] = ("{0:0.000000}" -f $t.专辑峰值)
        }
        [FlacRg]::Write($t.路径, $add)
        $ok++; $changed += $t
    } catch {
        $fail++
        Write-Host ("写入失败：{0} —— {1}" -f $t.文件, $_.Exception.Message)
    }
}
Write-Host ("标签写入完成：成功 {0} 首，失败 {1} 首" -f $ok, $fail)

# ---------- 推回设备 ----------
if ($Device -and $changed.Count -gt 0) {
    $n = 0
    foreach ($t in $changed) {
        & $adb -d push $t.路径 $t.远程 | Out-Null
        $n++
        if ($n % 10 -eq 0) { Write-Host ("已推回 {0} / {1}" -f $n, $changed.Count) }
    }
    Write-Host ("已推回设备 {0} 个文件" -f $n)
    & $adb -d shell "am force-stop com.kingtaooooo.m500.r128" | Out-Null
}
if ($work) { Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue }
Write-Host "全部完成。"
