# ============================================================
#  不用 Gradle 的 Android 构建脚本
#
#  只调四个官方工具，全程可复现：
#    aapt2 compile / link  → 资源与 R.java
#    javac                 → 编译 Java
#    d8                    → 转成 classes.dex
#    zipalign + apksigner  → 对齐与签名
#
#  用法：
#    .\build.ps1
#    .\build.ps1 -Jdk "C:\path\to\jdk" -Sdk "C:\path\to\sdk"
#
#  前提：已安装 JDK 17（或更高）与 Android SDK（含 build-tools、platforms）。
#  不需要 Gradle，不需要 Android Studio，不需要联网依赖。
# ============================================================
param(
    [string]$Jdk = "",
    [string]$Sdk = "",
    [string]$OutName = "",
    [switch]$Release,
    [string]$Ks = "",
    [string]$KsPass = "",
    [string]$KsAlias = "release"
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location -LiteralPath $Root

function Fail($msg) {
    Write-Host ""
    Write-Host "[FAIL] $msg" -ForegroundColor Red
    exit 1
}

# ---------------------------------------------------------------- 找工具链
$jdkCandidates = @(
    $Jdk,
    $env:JAVA_HOME,
    "$env:LOCALAPPDATA\Programs\Android Studio\jbr",
    "C:\Program Files\Android\Android Studio\jbr",
    "C:\Program Files\Java\jdk-17",
    "C:\Program Files\Eclipse Adoptium\jdk-17*"
) | Where-Object { $_ }

foreach ($c in $jdkCandidates) {
    $c = Get-Item -Path $c -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($c -and (Test-Path -LiteralPath (Join-Path $c.FullName "bin\javac.exe"))) {
        $Jdk = $c.FullName; break
    }
}
if (-not $Jdk -or -not (Test-Path -LiteralPath (Join-Path $Jdk "bin\javac.exe"))) {
    Fail "找不到 JDK。请用 -Jdk 指定，或设置 JAVA_HOME。"
}

$sdkCandidates = @(
    $Sdk,
    $env:ANDROID_SDK_ROOT,
    $env:ANDROID_HOME,
    "$env:LOCALAPPDATA\Android\Sdk",
    "C:\Android\Sdk"
) | Where-Object { $_ }

foreach ($c in $sdkCandidates) {
    if (Test-Path -LiteralPath (Join-Path $c "platforms")) { $Sdk = $c; break }
}
if (-not $Sdk) { Fail "找不到 Android SDK。请用 -Sdk 指定，或设置 ANDROID_SDK_ROOT。" }

# 平台与 build-tools 都取已装的最高版本，不写死版本号
$plat = Get-ChildItem -LiteralPath (Join-Path $Sdk "platforms") -Directory |
        Where-Object { $_.Name -match '^android-\d+$' -and (Test-Path (Join-Path $_.FullName "android.jar")) } |
        Sort-Object { [int]($_.Name -replace 'android-','') } -Descending | Select-Object -First 1
if (-not $plat) { Fail "SDK 里没有可用的 platform（需要 android-XX/android.jar）" }

$btDir = Get-ChildItem -LiteralPath (Join-Path $Sdk "build-tools") -Directory |
        Where-Object { Test-Path (Join-Path $_.FullName "aapt2.exe") } |
        Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if (-not $btDir) { Fail "SDK 里没有 build-tools" }

$bt         = $btDir.FullName
$aapt2      = Join-Path $bt "aapt2.exe"
$zipalign   = Join-Path $bt "zipalign.exe"
$androidJar = Join-Path $plat.FullName "android.jar"
$javac      = Join-Path $Jdk "bin\javac.exe"
$keytool    = Join-Path $Jdk "bin\keytool.exe"
$javaExe    = Join-Path $Jdk "bin\java.exe"
$jarExe     = Join-Path $Jdk "bin\jar.exe"
$d8Jar      = Join-Path $bt "lib\d8.jar"
$signJar    = Join-Path $bt "lib\apksigner.jar"

foreach ($f in @($aapt2, $zipalign, $androidJar, $javac, $keytool, $javaExe, $jarExe, $d8Jar, $signJar)) {
    if (-not (Test-Path -LiteralPath $f)) { Fail "缺少工具: $f" }
}

$env:JAVA_HOME = $Jdk
$env:PATH = (Join-Path $Jdk "bin") + ";" + $env:PATH

# ---------------------------------------------------------------- 版本号（从 manifest 读）
$manifest = Join-Path $Root "AndroidManifest.xml"
if (-not (Test-Path -LiteralPath $manifest)) { Fail "找不到 AndroidManifest.xml" }

$mf = Get-Content -LiteralPath $manifest -Raw
$vc = if ($mf -match 'android:versionCode\s*=\s*"(\d+)"') { $Matches[1] } else { "1" }
$vn = if ($mf -match 'android:versionName\s*=\s*"([^\"]+)"') { $Matches[1] } else { "1.0" }
$minSdk = if ($mf -match 'android:minSdkVersion\s*=\s*"(\d+)"') { $Matches[1] } else { "23" }
$tgtSdk = if ($mf -match 'android:targetSdkVersion\s*=\s*"(\d+)"') { $Matches[1] } else { ($plat.Name -replace 'android-','') }

Write-Host ""
Write-Host "  工程      : $Root"
Write-Host "  JDK       : $Jdk"
Write-Host "  SDK       : $Sdk"
Write-Host "  platform  : $($plat.Name)"
Write-Host "  build-tool: $($btDir.Name)"
Write-Host "  版本      : $vn ($vc)"
Write-Host ""

# ---------------------------------------------------------------- 清空构建目录
$build = Join-Path $Root "build"
if (-not $build.StartsWith($Root, [StringComparison]::OrdinalIgnoreCase)) { Fail "构建目录异常，已中止" }
if (Test-Path -LiteralPath $build) { Remove-Item -LiteralPath $build -Recurse -Force }
foreach ($d in @("gen", "classes", "dex")) {
    New-Item -ItemType Directory -Path (Join-Path $build $d) -Force | Out-Null
}

Write-Host "[1/6] aapt2 compile 资源 ..."
& $aapt2 compile --dir "res" -o (Join-Path $build "res.zip")
if ($LASTEXITCODE -ne 0) { Fail "aapt2 compile 失败" }

Write-Host "[2/6] aapt2 link 生成 APK 骨架与 R.java ..."
& $aapt2 link -o (Join-Path $build "base.apk") `
    -I $androidJar `
    --manifest $manifest `
    -R (Join-Path $build "res.zip") `
    --java (Join-Path $build "gen") `
    --min-sdk-version $minSdk `
    --target-sdk-version $tgtSdk `
    --version-code $vc `
    --version-name $vn `
    --auto-add-overlay
if ($LASTEXITCODE -ne 0) { Fail "aapt2 link 失败" }

Write-Host "[3/6] javac 编译源码 ..."
$srcs = @()
$srcs += Get-ChildItem -LiteralPath (Join-Path $Root "java") -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$srcs += Get-ChildItem -LiteralPath (Join-Path $build "gen") -Recurse -Filter *.java | ForEach-Object { $_.FullName }
if ($srcs.Count -eq 0) { Fail "没有找到 .java 源文件" }

& $javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options `
    -bootclasspath $androidJar `
    -d (Join-Path $build "classes") `
    $srcs
if ($LASTEXITCODE -ne 0) { Fail "javac 编译失败" }

Write-Host "[4/6] d8 生成 classes.dex ..."
& $jarExe cf (Join-Path $build "classes.jar") -C (Join-Path $build "classes") .
if ($LASTEXITCODE -ne 0) { Fail "jar 打包失败" }

& $javaExe -Xmx1024M -cp $d8Jar com.android.tools.r8.D8 `
    --lib $androidJar --min-api $minSdk `
    --output (Join-Path $build "dex") `
    (Join-Path $build "classes.jar")
if ($LASTEXITCODE -ne 0) { Fail "d8 失败" }
$dex = Join-Path $build "dex\classes.dex"
if (-not (Test-Path -LiteralPath $dex)) { Fail "没有生成 classes.dex" }

Write-Host "[5/6] 打包 dex 到 APK 并对齐 ..."
Copy-Item -LiteralPath (Join-Path $build "base.apk") -Destination (Join-Path $build "unsigned.apk") -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open(
    (Join-Path $build "unsigned.apk"), [System.IO.Compression.ZipArchiveMode]::Update)
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
    $zip, $dex, "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
$zip.Dispose()

& $zipalign -f 4 (Join-Path $build "unsigned.apk") (Join-Path $build "aligned.apk")
if ($LASTEXITCODE -ne 0) { Fail "zipalign 失败" }

Write-Host "[6/6] 签名 ..."
if ($Release) {
    if (-not $Ks) { Fail "release 构建需要 -Ks 指定 keystore 路径" }
    if (-not (Test-Path -LiteralPath $Ks)) { Fail "找不到 keystore: $Ks" }
    $ksArg = @("--ks", $Ks, "--ks-pass", "pass:$KsPass", "--key-pass", "pass:$KsPass")
    $alias = $KsAlias
} else {
    # 调试签名：没有就用 keytool 现生成一个，本地调试用
    $Ks = Join-Path $Root "debug.keystore"
    if (-not (Test-Path -LiteralPath $Ks)) {
        & $keytool -genkeypair -keystore $Ks -storepass android -keypass android `
            -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 `
            -dname "CN=Android Debug,O=Android,C=US"
        if ($LASTEXITCODE -ne 0) { Fail "生成 keystore 失败" }
    }
    $ksArg = @("--ks", $Ks, "--ks-pass", "pass:android", "--key-pass", "pass:android")
    $alias = "androiddebugkey"
}

if (-not $OutName) {
    $OutName = if ($Release) { "app-release.apk" } else { "app-debug.apk" }
}
$outApk = Join-Path $Root $OutName
if (Test-Path -LiteralPath $outApk) { Remove-Item -LiteralPath $outApk -Force }

& $javaExe -cp $signJar com.android.apksigner.ApkSignerTool sign `
    --ks-key-alias $alias --min-sdk-version $minSdk `
    @ksArg `
    --out $outApk (Join-Path $build "aligned.apk")
if ($LASTEXITCODE -ne 0) { Fail "apksigner 签名失败" }

& $javaExe -cp $signJar com.android.apksigner.ApkSignerTool verify --print-certs $outApk
if ($LASTEXITCODE -ne 0) { Fail "签名校验失败" }

Write-Host ""
Write-Host "构建完成：" -ForegroundColor Green
Write-Host "  $outApk"
Write-Host ("  体积: {0:N2} MB" -f ((Get-Item -LiteralPath $outApk).Length / 1MB))
