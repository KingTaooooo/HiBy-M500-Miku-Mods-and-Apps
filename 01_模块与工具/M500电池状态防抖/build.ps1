$ErrorActionPreference = "Stop"
# M500 电池状态防抖 —— LSPosed 模块手工构建脚本（testkey 签名，无 Gradle）
# 依赖：Android SDK build-tools 37.0.0 + platforms/android-34 + JBR 里的 JDK
$sdk = "C:\Users\KingT\AppData\Local\Android\Sdk"
$bt  = "$sdk\build-tools\37.0.0"
$jar = "$sdk\platforms\android-34\android.jar"
$env:JAVA_HOME = "E:\Android Studio\jbr"
$jdk = "$env:JAVA_HOME\bin"

$src    = "E:\M500\01_模块与工具\M500电池状态防抖"
$outApk = "$src\电池状态防抖v3.1.apk"
$work   = Join-Path $env:TEMP ("m500bf_" + [guid]::NewGuid().ToString("N").Substring(0, 6))

New-Item -ItemType Directory -Path $work | Out-Null
Copy-Item "$src\AndroidManifest.xml" $work
Copy-Item "$src\src"    "$work\src"    -Recurse
Copy-Item "$src\stub"   "$work\stub"   -Recurse
Copy-Item "$src\assets" "$work\assets" -Recurse

Push-Location $work
try {
    New-Item -ItemType Directory -Path stubcls | Out-Null
    $stubs = @(Get-ChildItem stub -Recurse -Filter *.java | ForEach-Object { $_.FullName })
    & "$jdk\javac.exe" --release 8 -nowarn -encoding UTF-8 -classpath $jar -d stubcls $stubs
    if ($LASTEXITCODE -ne 0) { throw "javac stub failed" }

    & "$bt\aapt2.exe" link -o base.apk -I $jar --manifest AndroidManifest.xml -A assets --min-sdk-version 26 --target-sdk-version 34
    if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

    New-Item -ItemType Directory -Path cls | Out-Null
    $srcs = @(Get-ChildItem src -Recurse -Filter *.java | ForEach-Object { $_.FullName })
    $cp = "$jar;$work\stubcls"
    & "$jdk\javac.exe" --release 8 -nowarn -encoding UTF-8 -classpath $cp -d cls $srcs
    if ($LASTEXITCODE -ne 0) { throw "javac module failed" }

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
    $keyDir = "E:\M500\01_模块与工具\签名密钥"
    & "$bt\apksigner.bat" sign --key "$keyDir\testkey.pk8" --cert "$keyDir\testkey.x509.pem" --v1-signing-enabled true --v2-signing-enabled true --out $outApk aligned.apk
    if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }
} finally {
    Pop-Location
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
}

Get-Item -LiteralPath $outApk | Select-Object Name, Length
Write-Output "BUILD OK"



