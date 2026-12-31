$ErrorActionPreference = "Stop"
# M500 曲库体检 —— 手工构建脚本（testkey 签名，无 Gradle）
# 依赖：Android SDK build-tools 37.0.0 + platforms/android-34 + JBR 里的 JDK
$sdk = "C:\Users\KingT\AppData\Local\Android\Sdk"
$bt  = "$sdk\build-tools\37.0.0"
$jar = "$sdk\platforms\android-34\android.jar"
$env:JAVA_HOME = "E:\Android Studio\jbr"
$jdk = "$env:JAVA_HOME\bin"

$src    = "E:\M500\01_模块与工具\M500曲库体检"
$ver    = ([xml](Get-Content "$src\AndroidManifest.xml")).manifest.versionName
$outApk = "$src\M500曲库体检v$ver.apk"
$work   = Join-Path $env:TEMP ("m500lc_" + [guid]::NewGuid().ToString("N").Substring(0, 6))

New-Item -ItemType Directory -Path $work | Out-Null
Copy-Item "$src\AndroidManifest.xml" $work
Copy-Item "$src\src" "$work\src" -Recurse
Copy-Item "$src\res" "$work\res" -Recurse

Push-Location $work

& "$bt\aapt2.exe" compile --dir res -o res.zip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

& "$bt\aapt2.exe" link -o base.apk -I $jar --manifest AndroidManifest.xml -R res.zip --java gen --min-sdk-version 26 --target-sdk-version 34 --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

$javas = @(Get-ChildItem "$work\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName }) +
         @(Get-ChildItem "$work\gen" -Recurse -Filter *.java -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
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

$key = "E:\M500\01_模块与工具\签名密钥\testkey.pk8"
$crt = "E:\M500\01_模块与工具\签名密钥\testkey.x509.pem"
& "$bt\apksigner.bat" sign --key $key --cert $crt --v1-signing-enabled true --v2-signing-enabled true --out $outApk aligned.apk
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

Pop-Location
& "$bt\apksigner.bat" verify --print-certs $outApk | Select-Object -First 3
Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue
Get-Item $outApk | Select-Object Name, Length
Write-Output "BUILD OK"
