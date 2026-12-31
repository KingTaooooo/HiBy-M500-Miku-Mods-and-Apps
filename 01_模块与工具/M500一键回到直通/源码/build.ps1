$ErrorActionPreference = "Stop"
$sdk = "C:\Users\KingT\AppData\Local\Android\Sdk"
$bt = "$sdk\build-tools\37.0.0"
$jar = "$sdk\platforms\android-34\android.jar"
$env:JAVA_HOME = "E:\Android Studio\jbr"
$jdk = "$env:JAVA_HOME\bin"
$adb = "$sdk\platform-tools\adb.exe"

$src = "E:\M500\01_模块与工具\M500一键回到直通\源码"
$out = "C:\Users\KingT\Doubao\chats\2026-12-25\new-chat"
$work = "C:\Users\KingT\AppData\Local\Temp\dbld_" + [guid]::NewGuid().ToString("N").Substring(0, 6)

New-Item -ItemType Directory -Path $work | Out-Null
Copy-Item "$src\AndroidManifest.xml" $work
Copy-Item "$src\MainActivity.java" $work
Copy-Item "$src\res" $work -Recurse

Push-Location $work
& "$bt\aapt2.exe" compile --dir res -o res.zip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }
& "$bt\aapt2.exe" link -o base.apk -I $jar --manifest AndroidManifest.xml -R res.zip --java gen --min-sdk-version 26 --target-sdk-version 34 --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

$javas = @("$work\MainActivity.java") + (Get-ChildItem "$work\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
New-Item -ItemType Directory -Path cls | Out-Null
& "$jdk\javac.exe" --release 8 -nowarn -encoding UTF-8 -cp $jar -d cls @javas
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

$classes = Get-ChildItem cls -Recurse -Filter *.class | ForEach-Object { $_.FullName }
New-Item -ItemType Directory -Path dexout | Out-Null
& "$bt\d8.bat" --min-api 26 --lib $jar --output dexout @classes
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$work\base.apk", "Update")
$old = $zip.Entries | Where-Object { $_.FullName -eq "classes.dex" }
if ($old) { $old.Delete() }
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$work\dexout\classes.dex", "classes.dex", [System.IO.Compression.CompressionLevel]::NoCompression) | Out-Null
$zip.Dispose()

& "$bt\zipalign.exe" -p -f 4 base.apk aligned.apk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }
# 用 AOSP 公开 testkey 签名（与已装版本同证书，才能 -r 覆盖安装、保住数据与 root 授权记录）
$tk = "E:\M500\01_模块与工具\签名密钥"
& "$bt\apksigner.bat" sign --key "$tk\testkey.pk8" --cert "$tk\testkey.x509.pem" --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out "$out\回到直通.apk" aligned.apk
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }
Pop-Location

Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue
$ver = ([xml](Get-Content "$src\AndroidManifest.xml")).manifest.versionName
Copy-Item "$out\回到直通.apk" "E:\M500\01_模块与工具\M500一键回到直通\回到直通v$ver.apk" -Force
Get-Item "$out\回到直通.apk" | Select-Object Name, Length
write-output "BUILD OK"

