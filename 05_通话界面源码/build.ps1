$ErrorActionPreference = "Stop"
$SDK = "C:\Users\KingT\AppData\Local\Android\Sdk"
$BT  = "$SDK\build-tools\36.1.0"
$AJ  = "$SDK\platforms\android-34\android.jar"
$JDK = "C:\Users\KingT\.jdks\jbr-17.0.14"
$env:JAVA_HOME = $JDK
$env:PATH = "$JDK\bin;$env:PATH"

$proj = "C:\Users\KingT\Doubao\chats\2026-12-25\new-chat\M500通话界面\app"
$final = "C:\Users\KingT\Doubao\chats\2026-12-25\new-chat\M500通话界面\build"

# aapt2 无法处理非 ASCII 路径，全部在 ASCII 工作目录里编译
$work = "C:\m500build"
if (Test-Path $work) { Remove-Item $work -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$work\app","$work\gen","$work\classes","$work\dex" | Out-Null
Copy-Item "$proj\*" "$work\app" -Recurse -Force
$proj = "$work\app"
$out = $work

Write-Output "[1/6] aapt2 compile"
& "$BT\aapt2.exe" compile --dir "$proj\res" -o "$out\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Output "[2/6] aapt2 link"
& "$BT\aapt2.exe" link -o "$out\base.apk" -I $AJ --manifest "$proj\AndroidManifest.xml" --java "$out\gen" --min-sdk-version 29 --target-sdk-version 33 --version-code 1 --version-name "1.0" "$out\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Output "[3/6] javac"
$srcs = @(Get-ChildItem "$proj\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$rsrc = @(Get-ChildItem "$out\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$jcArgs = @("-source","8","-target","8","-encoding","UTF-8","-nowarn","-classpath",$AJ,"-d","$out\classes") + $srcs + $rsrc
& "$JDK\bin\javac.exe" @jcArgs
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Output "[4/6] d8"
$cls = @(Get-ChildItem "$out\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName })
& "$BT\d8.bat" --lib $AJ --min-api 29 --output "$out\dex" @cls
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Output "[5/6] pack + align"
Add-Type -AssemblyName System.IO.Compression.FileSystem
Copy-Item "$out\base.apk" "$out\stage.apk" -Force
$zip = [System.IO.Compression.ZipFile]::Open("$out\stage.apk", [System.IO.Compression.ZipArchiveMode]::Update)
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$out\dex\classes.dex", "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
$zip.Dispose()
& "$BT\zipalign.exe" -f -p 4 "$out\stage.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Output "[6/6] sign"
# 统一用 AOSP 公开 testkey（与设备上其他自制 App 同一证书，便于互相覆盖安装、保留数据）
$tk = "E:\M500\01_模块与工具\签名密钥"
& "$BT\apksigner.bat" sign --key "$tk\testkey.pk8" --cert "$tk\testkey.x509.pem" --v1-signing-enabled true --v2-signing-enabled true --out "$work\M500Dialer.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

New-Item -ItemType Directory -Force -Path $final | Out-Null
Copy-Item "$work\M500Dialer.apk" "$final\M500Dialer.apk" -Force
Get-Item "$final\M500Dialer.apk" | Select-Object FullName,Length
