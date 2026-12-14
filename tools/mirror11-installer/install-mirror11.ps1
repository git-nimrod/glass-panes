<#
.SYNOPSIS
  Lemon Glass Panes on a Mirror 1.1 (NXP board, stock Android 10): check, install, undo.

.DESCRIPTION
  Double-click "Install Lemon Glass Panes Mirror 1.1.cmd". Needs a 1.8 V USB serial adapter on the mirror's A53_UART header
  (see docs/mirror-app/install-android-mirror-1.1.md) and a USB data cable to the mirror's micro-USB port.
  This script only gets what mirror11.py needs and runs it:
    1. administrator rights (Windows only lets an administrator write a whole disk);
    2. Python 3: the one installed, else python.org's embeddable package checked for the Python Software Foundation's signature;
    3. pyserial 3.5 from PyPI, checked by SHA-256;
    4. adb and fastboot: the ones on PATH, else Google's platform-tools checked for Google's signature.
  Everything goes into %LOCALAPPDATA%\GlassPanes. Nothing is installed system-wide.
  mirror11.py backs up the whole storage before writing anything, and asks you to type INSTALL.
  Mac and Linux: install-mirror11.sh does the same.

.PARAMETER Check
  Only the read-only board check.
.PARAMETER Undo
  Write a backup back: the mirror11-emmc.img that the install made.
.PARAMETER SetupOnly
  Only the steps after Android has started (app, Wi-Fi, pairing).
.PARAMETER WifiSsid
  The Wi-Fi network the mirror should join (it asks for the password).
#>
[CmdletBinding()]
param(
  [switch]$Check,
  [string]$Undo,
  [switch]$SetupOnly,
  [string]$Port,
  [string]$WifiSsid,
  [switch]$WifiHidden,
  [string]$AppApk,
  [switch]$Guided,
  [switch]$NoRun          # load the functions only (tests)
)

$ErrorActionPreference = "Stop"
$PY_VERSION = "3.13.1"
$PYSERIAL_URL = "https://files.pythonhosted.org/packages/07/bc/587a445451b253b285629263eb51c2d8e9bcea4fc97826266d186f96f558/pyserial-3.5-py2.py3-none-any.whl"
$PYSERIAL_SHA256 = "c4451db6ba391ca6ca299fb3ec7bae67a5c55dde170964c7a14ceefec02f2cf0"
$PLATFORM_TOOLS_URL = "https://dl.google.com/android/repository/platform-tools-latest-windows.zip"
$ToolsDir = if ($env:LOCALAPPDATA) { Join-Path $env:LOCALAPPDATA "GlassPanes" } else { Join-Path $HOME ".cache/lemonglass" }
$Here = $PSScriptRoot
$Bound = $PSBoundParameters

function Ok([string]$msg) { Write-Host "  ok  $msg" -ForegroundColor Green }

function Signed-By([string]$file, [string]$who) {
  $sig = Get-AuthenticodeSignature -FilePath $file
  return ($sig.Status -eq "Valid") -and ($sig.SignerCertificate.Subject -match [regex]::Escape($who))
}

# mirror11.py's arguments from this script's.
function Get-PyArgs {
  if ($Check) { $a = @("check") }
  elseif ($Undo) { return @("undo", "--backup", $Undo) + $(if ($Port) { @("--port", $Port) } else { @() }) }
  else {
    $a = @("install", "--tools-dir", $ToolsDir)
    if ($SetupOnly) { $a += "--setup-only" }
    if ($WifiSsid) { $a += @("--wifi-ssid", $WifiSsid) }
    if ($WifiHidden) { $a += "--wifi-hidden" }
    if ($AppApk) { $a += @("--app-apk", $AppApk) }
  }
  if ($Port) { $a += @("--port", $Port) }
  return $a
}

function Ensure-Admin {
  $me = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
  if ($me.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { return $true }
  Write-Host "Writing the mirror's storage needs administrator rights. Windows will ask you now."
  $argList = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-NoExit", "-File", "`"$PSCommandPath`"")
  foreach ($k in $Bound.Keys) {
    $v = $Bound[$k]
    $argList += if ($v -is [switch]) { "-$k" } else { @("-$k", "`"$v`"") }
  }
  Start-Process powershell -Verb RunAs -ArgumentList $argList | Out-Null
  return $false
}

function Get-Python {
  foreach ($cand in @(@("py", "-3"), @("python"))) {
    $exe = Get-Command $cand[0] -ErrorAction SilentlyContinue
    if (-not $exe -or $exe.Source -match "WindowsApps") { continue }          # the Store's placeholder python is not Python
    $v = & $cand[0] $cand[1..($cand.Count - 1)] -c "import sys, lzma; print(sys.version_info[0])" 2>$null
    if ($v -eq "3") { Ok "using the Python already on this computer"; return ,$cand }
  }
  $arch = if ($env:PROCESSOR_ARCHITECTURE -eq "ARM64") { "arm64" } else { "amd64" }
  $dir = Join-Path $ToolsDir "python-$PY_VERSION-$arch"
  $py = Join-Path $dir "python.exe"
  if (-not (Test-Path $py)) {
    Write-Host "`nPython isn't on this computer. Downloading python.org's embeddable Python $PY_VERSION (about 11 MB)..."
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    $zip = Join-Path $ToolsDir "python-embed.zip"
    Invoke-WebRequest -Uri "https://www.python.org/ftp/python/$PY_VERSION/python-$PY_VERSION-embed-$arch.zip" -OutFile $zip -UseBasicParsing
    Expand-Archive -Path $zip -DestinationPath $dir -Force
    Remove-Item $zip
  }
  if (-not (Signed-By $py "Python Software Foundation")) {
    Remove-Item -Recurse -Force $dir
    throw "python.exe from the download is not signed by the Python Software Foundation, so it was deleted. Try again later."
  }
  Ok "using python.org's Python from $dir (signed by the Python Software Foundation)"
  return ,@($py)
}

function Get-Pyserial {
  $whl = Join-Path $ToolsDir "pyserial-3.5-py2.py3-none-any.whl"
  if (-not (Test-Path $whl) -or (Get-FileHash $whl -Algorithm SHA256).Hash.ToLower() -ne $PYSERIAL_SHA256) {
    New-Item -ItemType Directory -Force -Path $ToolsDir | Out-Null
    Invoke-WebRequest -Uri $PYSERIAL_URL -OutFile $whl -UseBasicParsing
    if ((Get-FileHash $whl -Algorithm SHA256).Hash.ToLower() -ne $PYSERIAL_SHA256) { Remove-Item $whl; throw "pyserial from PyPI didn't match its SHA-256. Try again." }
  }
  Ok "pyserial 3.5 (SHA-256 checked)"
  return $whl
}

function Need-Adb {
  if ((Get-Command adb -ErrorAction SilentlyContinue) -and (Get-Command fastboot -ErrorAction SilentlyContinue)) { return }
  $dir = Join-Path $ToolsDir "platform-tools"
  if (-not (Test-Path (Join-Path $dir "adb.exe"))) {
    Write-Host "Downloading Google's platform-tools (about 8 MB)..."
    $zip = Join-Path $ToolsDir "platform-tools.zip"
    Invoke-WebRequest -Uri $PLATFORM_TOOLS_URL -OutFile $zip -UseBasicParsing
    Expand-Archive -Path $zip -DestinationPath $ToolsDir -Force
    Remove-Item $zip
  }
  foreach ($t in @("adb", "fastboot")) {
    if (-not (Signed-By (Join-Path $dir "$t.exe") "Google")) {
      Remove-Item -Recurse -Force $dir
      throw "$t.exe from the download is not signed by Google, so it was deleted. Try again later."
    }
  }
  $env:Path = "$dir;$env:Path"
  Ok "adb and fastboot from Google's platform-tools (signed by Google)"
}

# Python's embeddable package ignores PYTHONPATH, so the wheel and this folder go on sys.path from the command line.
function Get-Runner([string]$whl) {
  return "import sys, runpy; sys.path[:0] = [r'$Here', r'$whl']; sys.argv[0] = r'$(Join-Path $Here "mirror11.py")'; runpy.run_path(sys.argv[0], run_name='__main__')"
}

if ($NoRun) { return }
try {
  if (-not $Check -and -not (Ensure-Admin)) { exit 0 }
  Write-Host "Lemon Glass Panes for the Mirror 1.1`n" -ForegroundColor Cyan
  $python = Get-Python
  $whl = Get-Pyserial
  if (-not $Check -and -not $Undo) { Need-Adb }
  $pre = @(); if ($python.Count -gt 1) { $pre = $python[1..($python.Count - 1)] }
  $pyArgs = Get-PyArgs
  & $python[0] @pre -I -c (Get-Runner $whl) @pyArgs
  $code = $LASTEXITCODE
} catch {
  Write-Host "`nSTOP: $($_.Exception.Message)" -ForegroundColor Red
  $code = 1
}
if ($Guided) { Read-Host "`nPress Enter to close" | Out-Null }
exit $code
