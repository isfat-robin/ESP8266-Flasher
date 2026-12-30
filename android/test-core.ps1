<#
.SYNOPSIS
    Runs the pure-Java protocol self-test (FakeEsp8266 simulator + SelfTest).

.DESCRIPTION
    Compiles only the Android-independent core package and the JVM test harness,
    then runs com.esp8266flasher.core.SelfTest. No Android SDK is required - just
    a JDK (17 by default, resolved like build.ps1).
#>
param(
    [string]$JdkHome = "",
    [string]$WorkDir = ""
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$cache = Join-Path $env:LOCALAPPDATA "Temp\opencode\android-build"

if (-not $JdkHome) { $JdkHome = $env:JAVA_HOME }
if (-not $JdkHome -and (Test-Path (Join-Path $cache "jdk"))) {
    foreach ($d in (Get-ChildItem (Join-Path $cache "jdk") -Directory | Sort-Object Name -Descending)) {
        if (Test-Path (Join-Path $d.FullName "bin\javac.exe")) { $JdkHome = $d.FullName; break }
    }
}
$javac = if ($JdkHome) { Join-Path $JdkHome "bin\javac.exe" } else { "" }
$java = if ($JdkHome) { Join-Path $JdkHome "bin\java.exe" } else { "" }
if (-not $javac -or -not (Test-Path $javac)) {
    throw "JDK not found. Pass -JdkHome or set JAVA_HOME."
}
if (-not $WorkDir) { $WorkDir = Join-Path ([System.IO.Path]::GetTempPath()) "esp8266-flasher-core-test" }
if (Test-Path $WorkDir) { Remove-Item -Recurse -Force $WorkDir }
New-Item -ItemType Directory -Force -Path $WorkDir | Out-Null

$sources = @()
$sources += Get-ChildItem (Join-Path $Root "src\com\esp8266flasher\core") -Filter *.java | ForEach-Object { $_.FullName }
$sources += Get-ChildItem (Join-Path $Root "test\com\esp8266flasher\core") -Filter *.java | ForEach-Object { $_.FullName }

Write-Host "Compiling $($sources.Count) source files..."
& $javac -encoding UTF-8 -d $WorkDir @sources
if ($LASTEXITCODE -ne 0) { throw "javac failed ($LASTEXITCODE)" }

& $java -cp $WorkDir com.esp8266flasher.core.SelfTest
if ($LASTEXITCODE -ne 0) { throw "SelfTest failed ($LASTEXITCODE)" }
