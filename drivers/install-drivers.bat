@echo off
setlocal EnableExtensions
title ESP8266 USB-Serial Driver Installer

rem ============================================================
rem  ESP8266 USB-Serial Driver Installer (CH340 + CP210x)
rem  Project: ESP8266 Flasher
rem
rem  This file is a small batch launcher. It elevates itself when
rem  needed and then runs the PowerShell payload embedded at the end.
rem ============================================================

set "SELF=%~f0"
set "DRIVERS_DRY_RUN="
rem DRIVERS_NO_PAUSE is intentionally inherited so --no-pause survives self-elevation.

:parse_args
if "%~1"=="" goto :args_done
if /i "%~1"=="--help" goto :show_help
if /i "%~1"=="-h" goto :show_help
if /i "%~1"=="--dry-run" set "DRIVERS_DRY_RUN=1"
if /i "%~1"=="--no-pause" set "DRIVERS_NO_PAUSE=1"
shift
goto :parse_args

:args_done
if defined DRIVERS_DRY_RUN goto :run
net session >nul 2>&1
if not errorlevel 1 goto :run

echo.
echo  Administrator privileges are required to install drivers.
echo  Requesting elevation - click Yes in the UAC prompt...
powershell -NoProfile -ExecutionPolicy Bypass -Command "$ErrorActionPreference='Stop'; Start-Process -FilePath $env:SELF -Verb RunAs"
if errorlevel 1 (
  echo.
  echo  [ERROR] Elevation failed or was cancelled.
  echo  Right-click install-drivers.bat and choose "Run as administrator".
  if not defined DRIVERS_NO_PAUSE pause
  exit /b 1
)
exit /b 0

:run
powershell -NoProfile -ExecutionPolicy Bypass -Command "$s=[IO.File]::ReadAllText($env:SELF); $m='#__PS_'+'START__'; $i=$s.IndexOf($m); if($i -lt 0){Write-Host '[ERROR] Embedded PowerShell payload not found.' -ForegroundColor Red; exit 1}; & ([scriptblock]::Create($s.Substring($i+$m.Length)))"
set "RC=%ERRORLEVEL%"
if not defined DRIVERS_NO_PAUSE pause
exit /b %RC%

:show_help
echo.
echo  ESP8266 USB-Serial Driver Installer (CH340 + CP210x)
echo.
echo  Usage:
echo    install-drivers.bat              Install both drivers (asks for admin)
echo    install-drivers.bat --dry-run    Download and verify only; no install
echo    install-drivers.bat --no-pause   Do not wait for a key at the end
echo    install-drivers.bat --help       Show this help
echo.
echo  Double-clicking this file works too: it self-elevates via UAC.
echo.
if not defined DRIVERS_NO_PAUSE pause
exit /b 0

rem ============================================================
rem  Everything below this line is PowerShell, executed by :run.
rem ============================================================
#__PS_START__
# ============================================================
#  ESP8266 USB-Serial Driver Installer (CH340 + CP210x)
#  Embedded PowerShell payload - Windows 10 1803+ / Windows 11
# ============================================================

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
try { [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12 } catch { }

$ProjectName = 'ESP8266 Flasher'
$DryRun = ($env:DRIVERS_DRY_RUN -eq '1')
$WorkDir = Join-Path $env:TEMP ('esp8266-drivers-' + [Guid]::NewGuid().ToString('N').Substring(0, 8))
$ExitCode = 0

function Write-Head([string]$Text) {
    Write-Host ''
    Write-Host ('== ' + $Text + ' ' + ('=' * [Math]::Max(0, 60 - $Text.Length))) -ForegroundColor Cyan
}
function Write-Step([string]$Text) { Write-Host ('[ .... ] ' + $Text) -ForegroundColor Cyan }
function Write-Ok([string]$Text)   { Write-Host ('[  OK  ] ' + $Text) -ForegroundColor Green }
function Write-Info([string]$Text) { Write-Host ('         ' + $Text) -ForegroundColor Gray }
function Write-Warn([string]$Text) { Write-Host ('[ WARN ] ' + $Text) -ForegroundColor Yellow }

function Test-IsAdmin {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($identity)
    return $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

function Get-SimplePublisher([string]$Subject) {
    if ($Subject -match 'CN=(?:"([^"]+)"|([^,]+))') {
        if ($Matches[1]) { return $Matches[1].Trim() }
        return $Matches[2].Trim()
    }
    return $Subject
}

function Assert-SignedFile {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Label,
        [Parameter(Mandatory = $true)][string]$PublisherPattern
    )
    if (-not (Test-Path -LiteralPath $Path)) { throw ($Label + ' is missing: ' + $Path) }
    $sig = Get-AuthenticodeSignature -LiteralPath $Path
    if ($sig.Status -ne 'Valid') { throw ($Label + ': signature is not valid (' + $sig.Status + ').') }
    $subject = [string]$sig.SignerCertificate.Subject
    if ($subject -notmatch $PublisherPattern) { throw ($Label + ': unexpected signer (' + $subject + ').') }
    Write-Ok ($Label + ': valid signature (' + (Get-SimplePublisher $subject) + ')')
}

function Get-DriverFile {
    param(
        [Parameter(Mandatory = $true)][string[]]$Urls,
        [Parameter(Mandatory = $true)][string]$OutFile,
        [Parameter(Mandatory = $true)][string]$Label,
        [Parameter(Mandatory = $true)][long]$MinBytes,
        [Parameter(Mandatory = $true)][byte[]]$Magic
    )
    $lastError = ''
    foreach ($url in $Urls) {
        try {
            Write-Step ('Downloading ' + $Label + ' ...')
            Write-Info $url
            if (Test-Path -LiteralPath $OutFile) { Remove-Item -LiteralPath $OutFile -Force }
            $headers = @{ 'Accept' = '*/*'; 'Accept-Language' = 'en-US,en;q=0.9' }
            Invoke-WebRequest -Uri $url -OutFile $OutFile -UseBasicParsing -TimeoutSec 120 -Headers $headers -UserAgent 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36'
            if (-not (Test-Path -LiteralPath $OutFile)) { throw 'download produced no file' }
            $len = (Get-Item -LiteralPath $OutFile).Length
            if ($len -lt $MinBytes) { throw ('downloaded file is too small (' + $len + ' bytes)') }
            $stream = [IO.File]::OpenRead($OutFile)
            try {
                $buffer = New-Object byte[] $Magic.Length
                $read = $stream.Read($buffer, 0, $buffer.Length)
            } finally {
                $stream.Close()
            }
            if ($read -lt $Magic.Length) { throw 'downloaded file is truncated' }
            for ($i = 0; $i -lt $Magic.Length; $i++) {
                if ($buffer[$i] -ne $Magic[$i]) { throw 'downloaded file has an unexpected format' }
            }
            Write-Ok ('Downloaded ' + [Math]::Round($len / 1KB, 1) + ' KB')
            return
        } catch {
            $lastError = $_.Exception.Message
            Write-Warn ('Source failed: ' + $lastError)
            if (Test-Path -LiteralPath $OutFile) { Remove-Item -LiteralPath $OutFile -Force -ErrorAction SilentlyContinue }
        }
    }
    throw ('Could not download ' + $Label + ' from any source. Last error: ' + $lastError)
}

function Install-DriverPackage {
    param(
        [Parameter(Mandatory = $true)][string]$InfPath,
        [Parameter(Mandatory = $true)][string]$Label
    )
    if ($DryRun) {
        Write-Ok ('[dry-run] ' + $Label + ' would be installed from ' + (Split-Path -Leaf $InfPath))
        return
    }
    Write-Step ('Installing ' + $Label + ' ...')
    $output = @(& pnputil.exe /add-driver $InfPath /install 2>&1)
    $code = $LASTEXITCODE
    foreach ($line in $output) {
        $text = ([string]$line).Trim()
        if ($text.Length -gt 0) { Write-Info $text }
    }
    if ($code -ne 0) { throw ($Label + ' installation failed (pnputil exit code ' + $code + ').') }
    Write-Ok ($Label + ' installed')
}

try {
    Write-Host ''
    Write-Host '  ============================================================' -ForegroundColor Cyan
    Write-Host '    ESP8266 USB-Serial Driver Installer  -  CH340 + CP210x' -ForegroundColor Cyan
    Write-Host '  ============================================================' -ForegroundColor Cyan
    Write-Host ('    Project : ' + $ProjectName)
    Write-Host ('    System  : Windows ' + [Environment]::OSVersion.Version.ToString() + ' (' + $env:PROCESSOR_ARCHITECTURE + ')')
    if ($DryRun) {
        Write-Host '    Mode    : Dry run (download + verify only, no install)'
    } else {
        Write-Host '    Mode    : Install drivers (administrator)'
    }

    if ([Environment]::OSVersion.Version.Build -lt 17134) {
        throw 'Unsupported Windows version. Requires Windows 10 version 1803 (build 17134) or newer (Windows 11 supported).'
    }
    if (-not (Get-Command tar.exe -ErrorAction SilentlyContinue)) {
        throw 'tar.exe was not found. Windows 10 1803+ includes it in System32.'
    }
    if (-not $DryRun -and -not (Test-IsAdmin)) {
        throw 'Administrator privileges are required. Right-click install-drivers.bat and choose "Run as administrator".'
    }
    if (-not (Get-Command pnputil.exe -ErrorAction SilentlyContinue)) {
        throw 'pnputil.exe was not found. This tool requires Windows 10 version 1803 or newer.'
    }

    New-Item -ItemType Directory -Force -Path $WorkDir | Out-Null

    # WCH CH340 / CH341 (official direct download; second URL is the official CDN alias)
    $ch340Urls = @(
        'https://www.wch-ic.com/download/file?id=65',
        'https://file.wch.cn/download/file?id=65'
    )
    # Silicon Labs CP210x (official zip first; GitHub mirrors are verified fallbacks)
    $cp210xUrls = @(
        'https://www.silabs.com/documents/public/software/CP210x_Universal_Windows_Driver.zip',
        'https://raw.githubusercontent.com/colinwhitehill/CP210x_Universal_Windows_Driver/main/CP210x_Universal_Windows_Driver.zip',
        'https://raw.githubusercontent.com/07subhadip/CP210X_Universal_Windows_Driver/main/CP210x_Universal_Windows_Driver.zip'
    )

    Write-Head 'CH340 / CH341 (WCH)'
    $chExe = Join-Path $WorkDir 'CH341SER.EXE'
    Get-DriverFile -Urls $ch340Urls -OutFile $chExe -Label 'WCH CH341SER driver package' -MinBytes 100KB -Magic ([Text.Encoding]::ASCII.GetBytes('MZ'))
    Assert-SignedFile -Path $chExe -Label 'WCH package' -PublisherPattern 'Qinheng|WCH'
    $chDir = Join-Path $WorkDir 'ch340'
    New-Item -ItemType Directory -Force -Path $chDir | Out-Null
    Write-Step 'Extracting WCH driver package ...'
    & tar.exe -xf $chExe -C $chDir
    if ($LASTEXITCODE -ne 0) { throw ('tar.exe could not extract the WCH package (exit code ' + $LASTEXITCODE + ').') }
    $chInf = Join-Path $chDir 'CH341SER.INF'
    $chCat = Join-Path $chDir 'CH341SER.CAT'
    $chSys = Join-Path $chDir 'CH341SER.SYS'
    if (-not (Test-Path -LiteralPath $chInf)) { throw 'CH341SER.INF was not found in the WCH package.' }
    if (-not (Select-String -LiteralPath $chInf -Pattern 'VID_1A86' -Quiet)) { throw 'CH341SER.INF does not look like the expected WCH driver.' }
    Assert-SignedFile -Path $chCat -Label 'CH340 driver catalog' -PublisherPattern 'Microsoft Windows Hardware Compatibility Publisher'
    Assert-SignedFile -Path $chSys -Label 'CH340 driver binary' -PublisherPattern 'Microsoft Windows Hardware Compatibility Publisher|Qinheng'

    Write-Head 'CP210x (Silicon Labs)'
    $cpZip = Join-Path $WorkDir 'CP210x_Universal_Windows_Driver.zip'
    Get-DriverFile -Urls $cp210xUrls -OutFile $cpZip -Label 'Silicon Labs CP210x driver package' -MinBytes 100KB -Magic ([byte[]](0x50, 0x4B, 0x03, 0x04))
    $cpDir = Join-Path $WorkDir 'cp210x'
    Write-Step 'Extracting Silicon Labs driver package ...'
    Expand-Archive -LiteralPath $cpZip -DestinationPath $cpDir -Force
    $cpInf = Join-Path $cpDir 'silabser.inf'
    $cpCat = Join-Path $cpDir 'silabser.cat'
    if (-not (Test-Path -LiteralPath $cpInf)) { throw 'silabser.inf was not found in the Silicon Labs package.' }
    if (-not (Select-String -LiteralPath $cpInf -Pattern 'VID_10C4' -Quiet)) { throw 'silabser.inf does not look like the expected Silicon Labs driver.' }
    Assert-SignedFile -Path $cpCat -Label 'CP210x driver catalog' -PublisherPattern 'Microsoft Windows Hardware Compatibility Publisher'
    $arch = 'x64'
    switch -Regex (([string]$env:PROCESSOR_ARCHITECTURE).ToUpperInvariant()) {
        'ARM64' { $arch = 'arm64' }
        'AMD64' { $arch = 'x64' }
        'X86'   { $arch = 'x86' }
    }
    $cpSys = Join-Path (Join-Path $cpDir $arch) 'silabser.sys'
    if (-not (Test-Path -LiteralPath $cpSys)) {
        $fallbackSys = Join-Path (Join-Path $cpDir 'x64') 'silabser.sys'
        if (Test-Path -LiteralPath $fallbackSys) { $arch = 'x64'; $cpSys = $fallbackSys }
        else { throw ('silabser.sys was not found for architecture ' + $arch + '.') }
    }
    Assert-SignedFile -Path $cpSys -Label ('CP210x driver binary (' + $arch + ')') -PublisherPattern 'Silicon Laboratories'

    Write-Head 'Installing drivers'
    Install-DriverPackage -InfPath $chInf -Label 'CH340 / CH341 driver'
    Install-DriverPackage -InfPath $cpInf -Label 'CP210x driver'

    if (-not $DryRun) {
        Write-Head 'Verification'
        $store = (@(& pnputil.exe /enum-drivers 2>&1) -join "`n")
        foreach ($entry in @(@('ch341ser.inf', 'CH340 / CH341'), @('silabser.inf', 'CP210x'))) {
            if ($store -match ('(?i)' + [regex]::Escape($entry[0]))) {
                Write-Ok ($entry[1] + ' driver package is present in the Windows driver store')
            } else {
                Write-Warn ($entry[1] + ' driver package was not listed by pnputil; check Device Manager')
            }
        }
    }

    Write-Host ''
    Write-Host '  ============================================================' -ForegroundColor Green
    if ($DryRun) {
        Write-Host '    Dry run completed - both packages downloaded, verified and extracted.' -ForegroundColor Green
        Write-Host '    Nothing was installed. Re-run without --dry-run to install the drivers.' -ForegroundColor Green
    } else {
        Write-Host '    All done - CH340/CH341 and CP210x drivers are installed.' -ForegroundColor Green
        Write-Host '    Unplug and reconnect your ESP8266 board, then open Device Manager' -ForegroundColor Green
        Write-Host '    -> "Ports (COM & LPT)" to see the new COM port. No reboot is needed.' -ForegroundColor Green
    }
    Write-Host '  ============================================================' -ForegroundColor Green
    Write-Host ''
} catch {
    Write-Host ''
    Write-Host ('[ FAIL ] ' + $_.Exception.Message) -ForegroundColor Red
    Write-Host '         Tips: run as administrator, check your internet connection, or see' -ForegroundColor Yellow
    Write-Host '         drivers/README.md for manual download links and troubleshooting.' -ForegroundColor Yellow
    $ExitCode = 1
} finally {
    if (Test-Path -LiteralPath $WorkDir) {
        Remove-Item -LiteralPath $WorkDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}

exit $ExitCode
