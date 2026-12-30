<#
.SYNOPSIS
    Builds the ESP Flasher Android APK without Gradle or AndroidX.

.DESCRIPTION
    Pipeline: aapt2 compile/link -> javac (JDK 17, --release 8) -> d8 ->
    package classes.dex -> zipalign -> apksigner.

    Toolchain resolution order for each item:
      1. explicit parameter
      2. environment variable (JAVA_HOME, ANDROID_BUILD_TOOLS, ANDROID_PLATFORM_JAR)
      3. cached copy under %LOCALAPPDATA%\Temp\opencode\android-build

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File build.ps1
#>
param(
    [string]$JdkHome = "",
    [string]$BuildToolsDir = "",
    [string]$AndroidJar = "",
    [string]$WorkDir = "",
    [string]$Keystore = "",
    [string]$KeystorePass = "espflasher",
    [string]$KeyAlias = "espflasher",
    [string]$OutApk = ""
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$cache = Join-Path $env:LOCALAPPDATA "Temp\opencode\android-build"

function Find-CachedDir([string]$parent, [string]$probe) {
    if (-not (Test-Path $parent)) { return "" }
    foreach ($d in (Get-ChildItem $parent -Directory | Sort-Object Name -Descending)) {
        if (Test-Path (Join-Path $d.FullName $probe)) { return $d.FullName }
    }
    return ""
}

# --- Toolchain discovery -----------------------------------------------------
if (-not $JdkHome) { $JdkHome = $env:JAVA_HOME }
if (-not $JdkHome) { $JdkHome = Find-CachedDir (Join-Path $cache "jdk") "bin\javac.exe" }
if (-not $BuildToolsDir) { $BuildToolsDir = $env:ANDROID_BUILD_TOOLS }
if (-not $BuildToolsDir) { $BuildToolsDir = Find-CachedDir (Join-Path $cache "bt") "aapt2.exe" }
if (-not $AndroidJar) { $AndroidJar = $env:ANDROID_PLATFORM_JAR }
if (-not $AndroidJar) {
    $plat = Find-CachedDir (Join-Path $cache "plat") "android.jar"
    if ($plat) { $AndroidJar = Join-Path $plat "android.jar" }
}

$javac = if ($JdkHome) { Join-Path $JdkHome "bin\javac.exe" } else { "" }
if (-not $javac -or -not (Test-Path $javac)) {
    throw "JDK 17 not found. Pass -JdkHome or set JAVA_HOME (javac.exe missing)."
}
if (-not $BuildToolsDir -or -not (Test-Path (Join-Path $BuildToolsDir "aapt2.exe"))) {
    throw "Android build-tools not found. Pass -BuildToolsDir, set ANDROID_BUILD_TOOLS, or place them in $cache\bt."
}
if (-not $AndroidJar -or -not (Test-Path $AndroidJar)) {
    throw "Android platform android.jar not found. Pass -AndroidJar, set ANDROID_PLATFORM_JAR, or place it in $cache\plat."
}

$java = Join-Path $JdkHome "bin\java.exe"
$jar = Join-Path $JdkHome "bin\jar.exe"
$keytool = Join-Path $JdkHome "bin\keytool.exe"
$aapt2 = Join-Path $BuildToolsDir "aapt2.exe"
$d8 = Join-Path $BuildToolsDir "d8.bat"
$zipalign = Join-Path $BuildToolsDir "zipalign.exe"
$apksigner = Join-Path $BuildToolsDir "apksigner.bat"
foreach ($tool in @($java, $jar, $keytool, $aapt2, $d8, $zipalign, $apksigner)) {
    if (-not (Test-Path $tool)) { throw "Required build tool missing: $tool" }
}

# Batch wrappers (d8.bat, apksigner.bat) locate Java via JAVA_HOME.
$env:JAVA_HOME = $JdkHome
$env:PATH = (Join-Path $JdkHome "bin") + ";" + $env:PATH

if (-not $WorkDir) { $WorkDir = Join-Path ([System.IO.Path]::GetTempPath()) "esp8266-flasher-android-build" }
if (-not $Keystore) { $Keystore = Join-Path $Root "keystore\esp-flasher-release.jks" }
if (-not $OutApk) { $OutApk = Join-Path $Root "ESP8266-Flasher.apk" }

$manifest = Join-Path $Root "AndroidManifest.xml"
$resDir = Join-Path $Root "res"
$srcDir = Join-Path $Root "src"
$usbJar = Join-Path $Root "libs\okio-2.1.0.jar"
$streamJar = Join-Path $Root "libs\stream-1.2.1.jar"
foreach ($p in @($manifest, $resDir, $srcDir, $usbJar, $streamJar)) {
    if (-not (Test-Path $p)) { throw "Required project path missing: $p" }
}

Write-Host "JDK          : $JdkHome"
Write-Host "Build-tools  : $BuildToolsDir"
Write-Host "android.jar  : $AndroidJar"
Write-Host "Work dir     : $WorkDir"

# --- Prepare work directory --------------------------------------------------
if (Test-Path $WorkDir) { Remove-Item -Recurse -Force $WorkDir }
$genDir = Join-Path $WorkDir "gen"
$classesDir = Join-Path $WorkDir "classes"
$dexDir = Join-Path $WorkDir "dex"
New-Item -ItemType Directory -Force -Path $genDir, $classesDir, $dexDir | Out-Null

# --- 1. Resources ------------------------------------------------------------
Write-Host "[1/7] aapt2 compile + link"
$resZip = Join-Path $WorkDir "res.zip"
& $aapt2 compile --dir $resDir -o $resZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed ($LASTEXITCODE)" }

$baseApk = Join-Path $WorkDir "base.apk"
& $aapt2 link -o $baseApk -I $AndroidJar --manifest $manifest -R $resZip --java $genDir --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed ($LASTEXITCODE)" }

# --- 2. Java compile ---------------------------------------------------------
Write-Host "[2/7] javac"
$sources = @()
$sources += Get-ChildItem $srcDir -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$sources += Get-ChildItem $genDir -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$classpath = "$AndroidJar;$usbJar;$streamJar"
& $javac -encoding UTF-8 --release 8 -nowarn -Xlint:-options -classpath $classpath -d $classesDir @sources
if ($LASTEXITCODE -ne 0) { throw "javac failed ($LASTEXITCODE)" }

# --- 3. Dex ------------------------------------------------------------------
# Pack the compiled classes into a jar first so d8 gets a short command line
# (passing every .class path directly overflows the Windows command limit).
Write-Host "[3/7] d8"
$appJar = Join-Path $WorkDir "app-classes.jar"
& $jar --create --file $appJar -C $classesDir .
if ($LASTEXITCODE -ne 0) { throw "jar failed ($LASTEXITCODE)" }
& $d8 --release --min-api 21 --lib $AndroidJar --output $dexDir $appJar $usbJar $streamJar
if ($LASTEXITCODE -ne 0) { throw "d8 failed ($LASTEXITCODE)" }
$dexFile = Join-Path $dexDir "classes.dex"
if (-not (Test-Path $dexFile)) { throw "d8 did not produce classes.dex" }

# --- 4. Package classes.dex into the resource APK ----------------------------
Write-Host "[4/7] package dex"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($baseApk, "Update")
try {
    $existing = $zip.GetEntry("classes.dex")
    if ($existing) { $existing.Delete() }
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $zip, $dexFile, "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
} finally {
    $zip.Dispose()
}

# --- 5. Align ----------------------------------------------------------------
Write-Host "[5/7] zipalign"
$alignedApk = Join-Path $WorkDir "aligned.apk"
& $zipalign -p -f 4 $baseApk $alignedApk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed ($LASTEXITCODE)" }

# --- 6. Sign -----------------------------------------------------------------
Write-Host "[6/7] sign"
if (-not (Test-Path $Keystore)) {
    $ksDir = Split-Path -Parent $Keystore
    if ($ksDir -and -not (Test-Path $ksDir)) { New-Item -ItemType Directory -Force -Path $ksDir | Out-Null }
    Write-Host "      generating self-signed keystore: $Keystore"
    & $keytool -genkeypair -keystore $Keystore -storepass $KeystorePass -keypass $KeystorePass `
        -alias $KeyAlias -keyalg RSA -keysize 2048 -validity 10000 `
        -dname "CN=Isfat Robin, OU=ESP Flasher, O=ESP Flasher, L=Dhaka, C=BD"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed ($LASTEXITCODE)" }
}
$outDir = Split-Path -Parent $OutApk
if ($outDir -and -not (Test-Path $outDir)) { New-Item -ItemType Directory -Force -Path $outDir | Out-Null }
if (Test-Path $OutApk) { Remove-Item -Force $OutApk }
& $apksigner sign --ks $Keystore --ks-key-alias $KeyAlias `
    --ks-pass "pass:$KeystorePass" --key-pass "pass:$KeystorePass" `
    --min-sdk-version 21 --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true `
    --v4-signing-enabled false --out $OutApk $alignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed ($LASTEXITCODE)" }

# --- 7. Verify ---------------------------------------------------------------
Write-Host "[7/7] verify"
& $apksigner verify --verbose --print-certs $OutApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed ($LASTEXITCODE)" }

$size = (Get-Item $OutApk).Length
Write-Host ""
Write-Host ("Built {0} ({1:N0} bytes)" -f $OutApk, $size)
