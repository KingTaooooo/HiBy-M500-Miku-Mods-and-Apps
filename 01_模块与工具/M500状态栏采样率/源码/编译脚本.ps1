param([switch]$SkipInstall)
$root="E:\M500\01_模块与工具\M500状态栏采样率\源码"
$out=Join-Path $env:TEMP "m500rate_chk\build"
$sdk="C:\Users\KingT\AppData\Local\Android\Sdk"
$bt="$sdk\build-tools\36.0.0"
$aj="$sdk\platforms\android-34\android.jar"
$env:JAVA_HOME="C:\Users\KingT\.jdks\jbr-17.0.14"
$javac="$env:JAVA_HOME\bin\javac.exe"
$adb="$sdk\platform-tools\adb.exe"

Remove-Item "$out\cls","$out\dex" -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory "$out\cls","$out\dex" | Out-Null
& $javac -encoding UTF-8 -source 8 -target 8 -nowarn -classpath "$aj;$out\stubcls" -d "$out\cls" (Join-Path $root "app\com\kingtaooooo\m500rate\Hook.java") 2>&1 | Select-String "错误|error" | Out-String
if ($LASTEXITCODE -ne 0) { throw "javac 编译失败，已中止" }
$cls=(Get-ChildItem "$out\cls" -Recurse -Filter *.class | ForEach-Object FullName)
& "$bt\d8.bat" --lib $aj --min-api 26 --output "$out\dex" $cls 2>&1 | Out-String
$apkRaw="$out\raw.apk"; Remove-Item $apkRaw -Force -ErrorAction SilentlyContinue
& "$bt\aapt2.exe" link -o $apkRaw --manifest (Join-Path $root "AndroidManifest.xml") -I $aj --min-sdk-version 26 --target-sdk-version 34 2>&1 | Out-String
Add-Type -AssemblyName System.IO.Compression.FileSystem
$z=[System.IO.Compression.ZipFile]::Open($apkRaw,'Update')
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($z,"$out\dex\classes.dex","classes.dex",[System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($z,"$out\xposed_init","assets/xposed_init",[System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
$z.Dispose()
& "$bt\zipalign.exe" -f 4 $apkRaw "$out\aligned.apk" 2>&1 | Out-String
$signed="$out\debug.apk"; Remove-Item $signed -Force -ErrorAction SilentlyContinue
& "$bt\apksigner.bat" sign --key "E:\M500\01_模块与工具\签名密钥\testkey.pk8" --cert "E:\M500\01_模块与工具\签名密钥\testkey.x509.pem" --v1-signing-enabled true --v2-signing-enabled true --out $signed "$out\aligned.apk" 2>&1 | Out-String

if (-not $SkipInstall) {
  & $adb install -r $signed 2>&1 | Select-String "Success|Failure" | Out-String
  & $adb reboot
  & $adb wait-for-device
  Start-Sleep -Seconds 45
  & $adb shell input keyevent 224
  Start-Sleep -Milliseconds 800
}
"==== 日志 ===="
$log=(& $adb shell "su -M -c 'ls -t /data/adb/lspd/log/modules_* | head -1'").Trim()
& $adb shell "su -M -c 'cp $log /data/local/tmp/g.log; chmod 644 /data/local/tmp/g.log'"
& $adb pull /data/local/tmp/g.log "C:\Users\KingT\AppData\Local\Temp\m500rate_chk\g.log" 2>&1 | Out-Null
Get-Content "C:\Users\KingT\AppData\Local\Temp\m500rate_chk\g.log" | Select-String "m500rate" | Select-Object -Last 60 | ForEach-Object { ($_.Line -split '\] \[m500rate\] ')[-1] }
