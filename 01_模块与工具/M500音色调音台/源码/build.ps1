$ErrorActionPreference = "Stop"
$sdk = "C:\Users\KingT\AppData\Local\Android\Sdk"
$bt = "$sdk\build-tools\37.0.0"
$jar = "$sdk\platforms\android-34\android.jar"
$env:JAVA_HOME = "E:\Android Studio\jbr"
$jdk = "$env:JAVA_HOME\bin"

$src = "E:\M500\01_模块与工具\M500音色调音台\源码"
$outDir = "C:\Users\KingT\Doubao\chats\2026-12-25\new-chat"
$work = "C:\Users\KingT\AppData\Local\Temp\bldsnd_" + [guid]::NewGuid().ToString("N").Substring(0, 6)

New-Item -ItemType Directory -Path $work | Out-Null
Copy-Item "$src\AndroidManifest.xml" $work
Copy-Item "$src\*.java" $work
Copy-Item "$src\res" $work -Recurse

Push-Location $work
& "$bt\aapt2.exe" compile --dir res -o res.zip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }
& "$bt\aapt2.exe" link -o base.apk -I $jar --manifest AndroidManifest.xml -R res.zip --java gen --min-sdk-version 26 --target-sdk-version 34 --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

$javas = @(Get-ChildItem "$work\*.java" | ForEach-Object { $_.FullName }) + (Get-ChildItem "$work\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
New-Item -ItemType Directory -Path cls | Out-Null
& "$jdk\javac.exe" --release 8 -nowarn -encoding UTF-8 -cp $jar -d cls @javas
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

$classes = Get-ChildItem cls -Recurse -Filter *.class | ForEach-Object { $_.FullName }
# 类数量上来后直接列路径会超出命令行长度，先打成 jar 再喂给 d8
& "$jdk\jar.exe" --create --file dexin.jar -C cls .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }
New-Item -ItemType Directory -Path dexout | Out-Null
& "$bt\d8.bat" --min-api 26 --lib $jar --output dexout dexin.jar
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$work\base.apk", "Update")
$old = $zip.Entries | Where-Object { $_.FullName -eq "classes.dex" }
if ($old) { $old.Delete() }
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$work\dexout\classes.dex", "classes.dex", [System.IO.Compression.CompressionLevel]::NoCompression) | Out-Null
$zip.Dispose()

& "$bt\zipalign.exe" -p -f 4 base.apk aligned.apk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

# AOSP 公开 testkey 签名（便于同密钥覆盖安装、保留数据与 LSPosed 作用域）
$key = "E:\M500\01_模块与工具\签名密钥\testkey.pk8"
$crt = "E:\M500\01_模块与工具\签名密钥\testkey.x509.pem"
& "$bt\apksigner.bat" sign --key $key --cert $crt --v1-signing-enabled true --v2-signing-enabled true --out "$outDir\音色调音台.apk" aligned.apk
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }
Pop-Location

& "$bt\apksigner.bat" verify --print-certs "$outDir\音色调音台.apk" | Select-Object -First 3

Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue
$ver = ([xml](Get-Content "$src\AndroidManifest.xml")).manifest.versionName
Copy-Item "$outDir\音色调音台.apk" "E:\M500\01_模块与工具\M500音色调音台\音色调音台v$ver.apk" -Force
Get-Item "$outDir\音色调音台.apk" | Select-Object Name, Length
Write-Output "BUILD OK"
