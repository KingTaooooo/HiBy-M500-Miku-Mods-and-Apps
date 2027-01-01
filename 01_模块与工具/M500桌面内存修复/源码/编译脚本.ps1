param([switch]$Install)
$root="E:\M500\01_模块与工具\M500桌面内存修复\源码"
$out=Join-Path $env:TEMP "m500lmem_build"
$sdk="C:\Users\KingT\AppData\Local\Android\Sdk"
$bt="$sdk\build-tools\36.0.0"
$aj="$sdk\platforms\android-34\android.jar"
$env:JAVA_HOME="C:\Users\KingT\.jdks\jbr-17.0.14"
$javac="$env:JAVA_HOME\bin\javac.exe"
$adb="$sdk\platform-tools\adb.exe"

if (-not (Test-Path $out)) { New-Item -ItemType Directory $out | Out-Null }
Remove-Item "$out\stubcls","$out\cls","$out\dex" -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory "$out\stubcls","$out\cls","$out\dex" | Out-Null

# 1) 编译 Xposed 桩
$stubSrc = Get-ChildItem (Join-Path $root "stubs") -Recurse -Filter *.java | ForEach-Object FullName
& $javac -encoding UTF-8 -source 8 -target 8 -nowarn -d "$out\stubcls" $stubSrc 2>&1 | Select-String "错误|error"
if ($LASTEXITCODE -ne 0) { throw "桩编译失败" }

# 2) 编译 Hook
& $javac -encoding UTF-8 -source 8 -target 8 -nowarn -classpath "$aj;$out\stubcls" -d "$out\cls" (Join-Path $root "app\com\kingtaooooo\m500lmem\Hook.java") 2>&1 | Select-String "错误|error"
if ($LASTEXITCODE -ne 0) { throw "Hook 编译失败" }

# 3) d8
$cls=(Get-ChildItem "$out\cls" -Recurse -Filter *.class | ForEach-Object FullName)
& "$bt\d8.bat" --lib $aj --min-api 26 --output "$out\dex" $cls 2>&1 | Out-String | Out-Null
if (-not (Test-Path "$out\dex\classes.dex")) { throw "d8 失败" }

# 4) aapt2 link
$apkRaw="$out\raw.apk"; Remove-Item $apkRaw -Force -ErrorAction SilentlyContinue
& "$bt\aapt2.exe" link -o $apkRaw --manifest (Join-Path $root "AndroidManifest.xml") -I $aj --min-sdk-version 26 --target-sdk-version 34 2>&1 | Out-String | Out-Null

# 5) 塞入 dex 与 assets
Add-Type -AssemblyName System.IO.Compression.FileSystem
$z=[System.IO.Compression.ZipFile]::Open($apkRaw,'Update')
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($z,"$out\dex\classes.dex","classes.dex",[System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($z,(Join-Path $root "assets\xposed_init"),"assets/xposed_init",[System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
$z.Dispose()

# 6) 对齐 + 签名
& "$bt\zipalign.exe" -f 4 $apkRaw "$out\aligned.apk" 2>&1 | Out-String | Out-Null
$final="E:\M500\01_模块与工具\M500桌面内存修复\桌面图片内存修复v2.3.apk"
New-Item -ItemType Directory -Force (Split-Path $final) | Out-Null
Remove-Item $final -Force -ErrorAction SilentlyContinue
& "$bt\apksigner.bat" sign --key "E:\M500\01_模块与工具\签名密钥\testkey.pk8" --cert "E:\M500\01_模块与工具\签名密钥\testkey.x509.pem" --out $final "$out\aligned.apk" 2>&1 | Out-String | Out-Null
if (-not (Test-Path $final)) { throw "签名失败" }
"产物: $final  $((Get-Item $final).Length) 字节"

if ($Install) {
  & $adb install -r $final 2>&1 | Select-String "Success|Failure"
}
