#requires -Version 7.0
<#
    构建 A7R3A-INJECTOR.apk（单 APK 版，不依赖 Termux）。

    与旧版区别：
      * assets/ 里带 CPython 3.14.10 运行时（py-runtime.tar.gz）与注入脚本树
      * lib/arm64-v8a/ 里带 libkeystone.so（ARM32 汇编）与 libusb-1.0.so
      * min-api 提到 23：Os.setFdInheritable 从 23 才有，USB fd 靠它传给 Python

    用法：
      pwsh -File build.ps1
      pwsh -File build.ps1 -SkipStage     # 复用上次生成的 assets/ 与 lib/
#>
param(
    [switch]$SkipStage
)

$ErrorActionPreference = "Stop"

$JDK = "C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot"
$SDK = "D:\android-sdk"
$BT = "$SDK\build-tools\34.0.0"
$JAR = "$SDK\platforms\android-34\android.jar"

if (-not (Test-Path $JAR)) { throw "android.jar not found: $JAR" }
if (-not (Test-Path "$BT\aapt2.exe")) { throw "build-tools missing: $BT" }

$env:JAVA_HOME = $JDK
$SRC = $PSScriptRoot
$OUT = Join-Path $SRC "out"
$REPO = Resolve-Path (Join-Path $SRC "..\..")
# 不进仓库的运行时资源：py-runtime.tar.gz / libs / usb1-pkg / scripts
$ASSETS = Join-Path $REPO "build-assets"
$required = @(
    "scripts/keystone.py", "py-runtime.tar.gz",
    "libs/arm64-v8a/libkeystone.so", "libs/arm64-v8a/libusb-1.0.so",
    "usb1-pkg/usb1"
)
$missing = @($required | Where-Object { -not (Test-Path (Join-Path $ASSETS $_)) })
if ($missing.Count -gt 0) {
    throw ("缺少运行时资源，请放到 {0} 下: {1}" -f $ASSETS, ($missing -join ", "))
}

Remove-Item $OUT -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path "$OUT\classes", "$OUT\dex", "$OUT\gen", "$OUT\lib" | Out-Null

if (-not $SkipStage) {
    Write-Host "[0/7] stage assets + libs"

    # ---- 脚本树：仓库 mobile/termux + tools，keystone.py 换成 ctypes 版 ----
    $assetsHome = Join-Path $SRC "assets\home"
    Remove-Item (Join-Path $SRC "assets") -Recurse -Force -ErrorAction SilentlyContinue
    New-Item -ItemType Directory -Force -Path "$assetsHome\mobile\termux" | Out-Null
    Copy-Item "$REPO\tools" "$assetsHome\tools" -Recurse -Force
    Copy-Item "$REPO\prebuilt" "$assetsHome\prebuilt" -Recurse -Force
    Copy-Item "$REPO\mobile\termux\*.py" "$assetsHome\mobile\termux\" -Force
    Copy-Item (Join-Path $ASSETS "scripts\keystone.py") "$assetsHome\mobile\termux\keystone.py" -Force
    # __pycache__ 不进包
    Get-ChildItem $assetsHome -Recurse -Directory -Filter "__pycache__" -ErrorAction SilentlyContinue |
        Remove-Item -Recurse -Force

    # ---- Python 运行时 ----
    $tgz = Join-Path $ASSETS "py-runtime.tar.gz"
    if (-not (Test-Path $tgz)) { throw "缺少运行时压缩包: $tgz" }
    Copy-Item $tgz "$SRC\assets\py-runtime.tar.gz" -Force

    # ---- 原生库与 usb1：随运行时一起解压到 files/usr/ ----
    # 不用 lib/arm64-v8a：libkeystone 由 ctypes 按绝对路径加载，libusb 由 usb1
    # 在同包目录里找，两者都不走 System.loadLibrary。
    $extra = Join-Path $SRC "assets\extra"
    $sp = Join-Path $extra "lib\python3.14\site-packages"
    New-Item -ItemType Directory -Force -Path "$extra\lib", $sp | Out-Null
    Copy-Item (Join-Path $ASSETS "libs\arm64-v8a\libkeystone.so") "$extra\lib\" -Force
    Copy-Item (Join-Path $ASSETS "libs\arm64-v8a\libusb-1.0.so") "$extra\lib\" -Force
    Copy-Item (Join-Path $ASSETS "usb1-pkg\usb1") (Join-Path $sp "usb1") -Recurse -Force
    Get-ChildItem $sp -Recurse -Directory -Filter "__pycache__" -ErrorAction SilentlyContinue |
        Remove-Item -Recurse -Force
} else {
    Write-Host "[0/7] skip stage (reuse assets/)"
}

$assetInfo = Get-ChildItem "$SRC\assets" -Recurse -File -ErrorAction SilentlyContinue |
    Measure-Object Length -Sum
Write-Host ("      assets: {0} 文件 / {1:N1} MB" -f $assetInfo.Count, ($assetInfo.Sum / 1MB))

Write-Host "[1/7] aapt2 compile"
& "$BT\aapt2.exe" compile --dir "$SRC\res" -o "$OUT\compiled.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "[2/7] aapt2 link"
& "$BT\aapt2.exe" link `
    -o "$OUT\base.apk" `
    -I $JAR `
    --manifest "$SRC\AndroidManifest.xml" `
    -R "$OUT\compiled.zip" `
    --java "$OUT\gen" `
    --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/7] javac"
$srcs = @(Get-ChildItem "$SRC\java" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$srcs += @(Get-ChildItem "$OUT\gen" -Recurse -Filter *.java -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
& "$JDK\bin\javac.exe" -source 8 -target 8 -encoding UTF-8 -nowarn `
    -classpath $JAR -d "$OUT\classes" $srcs
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[4/7] d8"
$classes = @(Get-ChildItem "$OUT\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName })
& "$BT\d8.bat" --lib $JAR --min-api 23 --output "$OUT\dex" $classes
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[5/7] pack classes.dex + assets + libs"
Copy-Item "$OUT\base.apk" "$OUT\unaligned.apk" -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$OUT\unaligned.apk", "Update")
# aapt2 on Windows can store assets with backslashes; AssetManager expects '/'.
foreach ($e in @($zip.Entries | Where-Object { $_.FullName -like "assets*" })) {
    $e.Delete()
}
$assetRoot = Join-Path $SRC "assets"
if (Test-Path $assetRoot) {
    Get-ChildItem $assetRoot -Recurse -File | ForEach-Object {
        $rel = $_.FullName.Substring($assetRoot.Length + 1).Replace('\', '/')
        $level = if ($rel.EndsWith(".tar.gz")) {
            [System.IO.Compression.CompressionLevel]::NoCompression
        } else {
            [System.IO.Compression.CompressionLevel]::Optimal
        }
        [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $zip, $_.FullName, "assets/$rel", $level)
    }
}
foreach ($e in @($zip.Entries | Where-Object { $_.FullName -like "lib/*" })) {
    $e.Delete()
}
$libRoot = Join-Path $OUT "lib"
if (Test-Path $libRoot) {
    Get-ChildItem $libRoot -Recurse -File | ForEach-Object {
        $rel = $_.FullName.Substring($libRoot.Length + 1).Replace('\', '/')
        [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $zip, $_.FullName, "lib/$rel",
            [System.IO.Compression.CompressionLevel]::NoCompression)
    }
}
$entry = $zip.GetEntry("classes.dex")
if ($entry) { $entry.Delete() }
[void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
    $zip, "$OUT\dex\classes.dex", "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal)
$zip.Dispose()

Write-Host "[6/7] zipalign"
& "$BT\zipalign.exe" -f 4 "$OUT\unaligned.apk" "$OUT\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "[7/7] sign"
$KS = Join-Path $SRC "debug.keystore"
if (-not (Test-Path $KS)) {
    & "$JDK\bin\keytool.exe" -genkeypair -keystore $KS -alias a7r3 `
        -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass android -keypass android `
        -dname "CN=A7R3 Probe, O=DIY, C=CN" 2>&1 | Out-Null
}
& "$BT\apksigner.bat" sign `
    --ks $KS --ks-pass pass:android --key-pass pass:android `
    --out "$OUT\A7R3A-INJECTOR.apk" "$OUT\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

& "$BT\apksigner.bat" verify "$OUT\A7R3A-INJECTOR.apk"

$apk = Get-Item "$OUT\A7R3A-INJECTOR.apk"
Write-Host ""
Write-Host ("OK  " + $apk.FullName + "  " + [math]::Round($apk.Length / 1MB, 2) + " MB")
