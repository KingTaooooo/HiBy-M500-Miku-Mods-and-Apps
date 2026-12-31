$ErrorActionPreference = "Stop"
# 插电常亮 —— 手工构建（testkey 签名，无 Gradle）
$sdk = "C:\Users\KingT\AppData\Local\Android\Sdk"
$bt = "$sdk\build-tools\37.0.0"
$jar = "$sdk\platforms\android-34\android.jar"
$env:JAVA_HOME = "E:\Android Studio\jbr"
$jdk = "$env:JAVA_HOME\bin"

$src = "E:\M500\01_模块与工具\插电常亮源码"
$out = "C:\Users\KingT\Doubao\chats\2026-12-25\new-chat"
$work = "C:\Users\KingT\AppData\Local\Temp\bldso_" + [guid]::NewGuid().ToString("N").Substring(0, 6)

New-Item -ItemType Directory -Path $work | Out-Null
Copy-Item "$src\AndroidManifest.xml" $work
Copy-Item "$src\src" "$work\src" -Recurse
Copy-Item "$src\res" "$work\res" -Recurse

Push-Location $work
try {
    & "$bt\aapt2.exe" compile --dir res -o res.zip
    if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }
    & "$bt\aapt2.exe" link -o base.apk -I $jar --manifest AndroidManifest.xml -R res.zip --java gen --min-sdk-version 26 --target-sdk-version 34 --auto-add-overlay
    if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

    New-Item -ItemType Directory -Path cls | Out-Null
    $srcs = @(Get-ChildItem src -Recurse -Filter *.java | ForEach-Object { $_.FullName }) + @(Get-ChildItem gen -Recurse -Filter *.java | ForEach-Object { $_.FullName })
    & "$jdk\javac.exe" --release 8 -nowarn -encoding UTF-8 -classpath $jar -d cls $srcs
    if ($LASTEXITCODE -ne 0) { throw "javac failed" }

    New-Item -ItemType Directory -Path dexout | Out-Null
    $classes = @(Get-ChildItem cls -Recurse -Filter *.class | ForEach-Object { $_.FullName })
    & "$bt\d8.bat" --min-api 26 --lib $jar --output "$work\dexout" $classes
    if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::Open("$work\base.apk", "Update")
    $old = $zip.Entries | Where-Object { $_.FullName -eq "classes.dex" }
    if ($old) { $old.Delete() }
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$work\dexout\classes.dex", "classes.dex", [System.IO.Compression.CompressionLevel]::NoCompression) | Out-Null
    $zip.Dispose()

    & "$bt\zipalign.exe" -p -f 4 base.apk aligned.apk
    if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

    $tk = "E:\M500\01_模块与工具\签名密钥"
    & "$bt\apksigner.bat" sign --key "$tk\testkey.pk8" --cert "$tk\testkey.x509.pem" --v1-signing-enabled true --v2-signing-enabled true --out "$out\插电常亮.apk" aligned.apk
    if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }
} finally {
    Pop-Location
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
}

$ver = ([xml](Get-Content "$src\AndroidManifest.xml")).manifest.versionName
Copy-Item "$out\插电常亮.apk" "$src\插电常亮v$ver.apk" -Force
Get-Item "$out\插电常亮.apk" | Select-Object Name, Length
Write-Output "BUILD OK"
