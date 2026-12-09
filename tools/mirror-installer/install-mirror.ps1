<#
.SYNOPSIS
  Install a Glass Panes mirror image that trusts YOUR adb key (not the old shared one).

.DESCRIPTION
  The release's userdata.sparse ships with one adb public key in /data/misc/adb/adb_keys: the
  shared Glass Panes project key. Every Android adb key is exactly 700 base64 characters, so this
  script swaps that key for yours, byte for byte, in a COPY of the file. The download is never
  changed. Then it flashes system.img (as released) and your userdata.

  Nothing to install first: double-click "Install Glass Panes mirror.cmd" (or run this script with no options) and it
  asks what it needs.
  Steps:
    1. finds Google's `adb` and `fastboot`; when they are not on this computer it downloads Google's own platform-tools into
       %LOCALAPPDATA%\GlassPanes and checks that Google signed them,
    2. downloads the lemon glass panes 2AO release files (lemonglass-panes-2ao-v1.0.1226) when you give no -ImageDir (or uses yours), and checks every file's
       SHA-256 against SHA256SUMS,
    3. reads YOUR adb public key (%USERPROFILE%\.android\adbkey.pub; created if missing),
    4. writes userdata-yours.sparse with your key in place of the project key, and checks it,
    5. with your OK (type FLASH), waits for the mirror in fastboot (if Windows has no driver for it, downloads Google's USB
       driver, opens Device Manager and walks you through choosing it), flashes system + your userdata and reboots,
    6. waits for Android to finish starting, then finishes the setup over the USB cable (no scrcpy, no taps):
       - the Mirror Kiosk app: built into the 2AO image from mirror-android-3 on; on an older image it is installed (from -AppApk, or the
         newest app release on GitHub, checked against GitHub's SHA-256),
       - camera, microphone and location permissions, the screen-off switch, and the stock launcher hidden (all already done by
         the built-in app on the 2AO image from mirror-android-3 on; repeated here so older images get them too),
       - Wi-Fi: with -WifiSsid the app adds your network (you type the password here),
       - the pairing code on the mirror's screen, and the mirror's address to type into Home Assistant.

  On a 2AO image whose userdata has room for a Wi-Fi network (in images newer than 2ao-v1.0.1226), -WifiSsid puts the network into your
  copy of userdata before flashing instead, so the mirror joins Wi-Fi by itself even if adb never comes up after the first
  boot (some units never show up on USB once Android runs). The password goes in as the 64-character WPA key Android derives
  from it; that copy is deleted right after flashing.

  Your private key never leaves your computer; only the public half goes into the image.
  Flashing userdata ERASES the mirror's data (a fresh install). It asks before that step.

  Tested on a real mirror (Nov 2026): the swapped key reads back exactly, with its ownership, mode
  and SELinux label intact, and the filesystem checks clean. Try it with -NoFlash first.

.PARAMETER ImageDir
  Folder holding system.img, userdata.sparse and SHA256SUMS (the release download). Leave it out and the installer downloads
  them (about 1.2 GB) into Downloads\lemonglass-panes-2ao-v1.0.1226, skipping files that are already there and correct.

.PARAMETER KeyPub
  Your adb public key. Default: %USERPROFILE%\.android\adbkey.pub.

.PARAMETER NoFlash
  Only prepare userdata-yours.sparse and stop. Nothing touches the mirror.

.PARAMETER WifiSsid
  The name of the Wi-Fi network the mirror should join. You are asked for the password (leave it empty for an open network).
  On a 2AO image newer than 2ao-v1.0.1226, the network goes into your copy of userdata before flashing (deleted after flashing); on older
  images, and with -SetupOnly, it goes to the mirror over the USB cable. Android's own Wi-Fi settings keep it either way; this
  script keeps no copy.

.PARAMETER WifiHidden
  The network does not show its name (a hidden network).

.PARAMETER AppApk
  A Mirror Kiosk APK to install when the image does not have the app built in (images 1 and 2). Default: the newest app release
  from GitHub, checked against the SHA-256 GitHub publishes for it.

.PARAMETER SetupOnly
  Do not flash anything: only run the after-boot setup (app, permissions, Wi-Fi, pairing) on a mirror that is already running and
  connected with the USB cable. Handy after a flash done by hand, or to change the Wi-Fi.

.PARAMETER NetworkAdb
  Turn on adb over the network (port 5555), kept on across restarts (the 2AO image from mirror-android-3 on).
  It is set in your copy of userdata before flashing: Android does not let adb change it later, so
  turning it on or off afterwards means running the installer again (which erases the mirror).
  Only keys on the mirror's list can connect, but the mirror checks the public key only, so keep
  your adbkey.pub to yourself.

.PARAMETER ToolsDir
  Where downloaded tools are kept (Google's platform-tools and USB driver). Default: %LOCALAPPDATA%\GlassPanes.
.PARAMETER Guided
  Ask for the Wi-Fi network instead of taking it as an option, and wait for a key press at the end. The double-click
  launcher uses this.
.EXAMPLE
  .\install-mirror.ps1
  .\install-mirror.ps1 -ImageDir C:\lemonglass-panes-2ao-v1.0.1226 -NoFlash
  .\install-mirror.ps1 -ImageDir C:\lemonglass-panes-2ao-v1.0.1226 -WifiSsid "My Home Wi-Fi"
  .\install-mirror.ps1 -SetupOnly -WifiSsid "My Home Wi-Fi"
#>
[CmdletBinding()]
param(
  [string]$ImageDir,
  [string]$KeyPub = (Join-Path $env:USERPROFILE ".android\adbkey.pub"),
  [switch]$NoFlash,
  [switch]$NetworkAdb,
  [string]$WifiSsid,
  [switch]$WifiHidden,
  [string]$AppApk,
  [switch]$SetupOnly,
  [string]$ToolsDir = (Join-Path $env:LOCALAPPDATA "GlassPanes"),
  [switch]$Guided
)

$ErrorActionPreference = "Stop"
$script:Flashed = $false; $script:WifiInImage = $false; $script:LauncherFree = $false
$ProgressPreference = "SilentlyContinue"      # Windows PowerShell 5.1 downloads many times slower while it draws a progress bar
[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12

# The key baked into the released userdata.sparse: the shared Glass Panes project key
# (mirror-app/android/project-key/adbkey.pub). It is public. We look for it and replace it.
$SHIPPED_KEY = "QAAAAMGY8dO/CDkPk+Dk9GVzVzjw0JoAZ1gDRyFkwt973iK9T02t1kIv+roncxy7+xgMct7jmTojr1/almR0OMvLJgeeVoO5vbgIvBkIMwgkGqQmYG2FBpNT9K0pgEA7eZZVutIloL/521OHWAQWT1TrvExGV6pQUvcjM7ncvvwzqcUC3KBQL6LaWXyeR6mVko3pT6G/nh4pHmRTtv7gCx3+tW5XRP/5+jJ8Ho1hQSMn6LHXsdeuoIeg5AIq9Nyy4yv3kcmLjVEY4myH6RzLZnKU7QvWOQ9VWNM/Ss2cegTWDOC/Dhr6V+BPFJJpKG9uAqbKcVxApQNl0vzIL3X5l2zBvQt3ybO+IQTWWbscpdnpORVrygTeYr0W4qv0j6aI5vv/3Pqfl7ARVqrVtZ/prRvsLmtsBx59igEZIoV2V2BSduHuKTdLw5LcXbfgMHqM09+BOUO7RCfRKL5MfxfvN3aSnib9XMoa7VGnzAE6B13mBXqQWt4JW1HxnNRtaag5j+Hmja7cIjGxwvR722rOXNdjofVo7c/c/Hu2EMVda9SfqAaR8vcNGDJGpHrAiUH8Q28RXcUmb3z23mmJ8BvT7wKVtVxWxf7UlFTBM6qbs7IsMk+CE8trL+deDp4kujbMXAuhX/ItffnXkcNezhv9DMn5rJP4dLfMZbUf8UGlGAWXuq0xJJEohQEAAQA="
$KEY_CHARS = 700          # every Android adb RSA public key is 700 base64 characters (524 bytes)
# userdata.sparse stores persist.adb.tcp.port as this text; adb reads only the leading number (0 = off)
$NET_ADB_OFF = "0000 glass-panes-network-adb"
$NET_ADB_ON  = "5555 glass-panes-network-adb"
# userdata in images newer than 2ao-v1.0.1226 carries /data/misc/wifi/wpa_supplicant.conf ending in a 512-byte block of comment lines that
# starts with this line. A network given here replaces the block byte for byte (same length), padded the same way. The image
# build makes the block with internal/image-assets/gp-system9/add-wifi-placeholder.py (pad_block): keep the two in step.
$WIFI_HEAD = "# glass-panes-wifi: the installer writes your network here`n"
$WIFI_SIZE = 512

# Google's own downloads. The address always gives the newest platform-tools; the files inside are checked for Google's
# signature (Authenticode) instead of a fixed hash, so a newer release still passes and a changed file never does.
$PLATFORM_TOOLS_URL = "https://dl.google.com/android/repository/platform-tools-latest-windows.zip"
$USB_DRIVER_URL     = "https://dl.google.com/android/repository/usb_driver_r13-windows.zip"
$IMAGE_RELEASE_API  = "https://api.github.com/repos/git-nimrod/glass-panes/releases/tags/lemonglass-panes-2ao-v1.0.1226"
$FASTBOOT_ID        = "VID_18D1&PID_D00D"       # the mirror in fastboot, as Windows sees it

# True when Windows says `file` carries a valid signature whose signer name contains `who`.
function Signed-By([string]$file, [string]$who) {
  $sig = Get-AuthenticodeSignature -FilePath $file
  return ($sig.Status -eq "Valid") -and ($sig.SignerCertificate.Subject -match [regex]::Escape($who))
}

# Makes `adb` and `fastboot` work in this window: the ones already on PATH, else a copy kept in ToolsDir, else Google's
# platform-tools downloaded now (8 MB) and checked for Google's signature. Nothing is installed system-wide.
function Need($exe) {
  if (Get-Command $exe -ErrorAction SilentlyContinue) { return }
  $dir = Join-Path $ToolsDir "platform-tools"
  if (-not (Test-Path (Join-Path $dir "$exe.exe"))) {
    Write-Host "`n$exe is not on this computer. Downloading Google's platform-tools (about 8 MB) into $ToolsDir..."
    New-Item -ItemType Directory -Force -Path $ToolsDir | Out-Null
    $zip = Join-Path $ToolsDir "platform-tools.zip"
    Invoke-WebRequest -Uri $PLATFORM_TOOLS_URL -OutFile $zip -UseBasicParsing
    if (Test-Path $dir) { Remove-Item -Recurse -Force $dir }
    Expand-Archive -Path $zip -DestinationPath $ToolsDir -Force
    Remove-Item $zip
  }
  foreach ($t in @("adb", "fastboot")) {
    $f = Join-Path $dir "$t.exe"
    if (-not (Test-Path $f)) { throw "Google's platform-tools download has no $t.exe. Delete $dir and try again." }
    if (-not (Signed-By $f "Google")) {
      Remove-Item -Recurse -Force $dir
      throw "$t.exe from the download is not signed by Google, so it was deleted. Try again later."
    }
  }
  $env:Path = "$dir;$env:Path"
  Write-Host "  ok  using Google's platform-tools from $dir (signed by Google)" -ForegroundColor Green
}

# Downloads the lemon glass panes 2AO release files into `dir`, each checked against the SHA-256 GitHub publishes for it. A file
# that is already there and matches is kept, so running again after a broken connection only fetches what is missing.
function Get-ImageRelease([string]$dir) {
  Write-Host "`nGetting the lemon glass panes 2AO image from GitHub into $dir..."
  New-Item -ItemType Directory -Force -Path $dir | Out-Null
  $rel = Invoke-RestMethod -Uri $IMAGE_RELEASE_API -Headers @{ "User-Agent" = "glass-panes-installer" }
  foreach ($name in @("SHA256SUMS", "userdata.sparse", "system.img")) {
    $asset = $rel.assets | Where-Object { $_.name -eq $name } | Select-Object -First 1
    if (-not $asset -or "$($asset.digest)" -notmatch '^sha256:([0-9a-f]{64})$') { throw "The release has no $name with a published SHA-256." }
    $sha = $Matches[1]
    $file = Join-Path $dir $name
    if ((Test-Path $file) -and ((Get-FileHash $file -Algorithm SHA256).Hash.ToLower() -eq $sha)) { Write-Host "  ok  $name (already here)" -ForegroundColor Green; continue }
    $mb = [math]::Round($asset.size / 1MB)
    Write-Host "  downloading $name ($mb MB)$(if ($mb -gt 500) { '; this can take a while' })..."
    $part = "$file.part"
    Invoke-WebRequest -Uri $asset.browser_download_url -OutFile $part -UseBasicParsing
    if ((Get-FileHash $part -Algorithm SHA256).Hash.ToLower() -ne $sha) { Remove-Item $part; throw "$name did not match its published SHA-256 after downloading. Run the installer again." }
    Move-Item -Force $part $file
    Write-Host "  ok  $name" -ForegroundColor Green
  }
}

# The mirror in fastboot, as Windows sees it: "" (not plugged in or not in fastboot), "ok" (driver working), or "nodriver".
function Fastboot-Usb {
  $dev = @(Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue | Where-Object { $_.InstanceId -match [regex]::Escape($FASTBOOT_ID) })
  if ($dev.Count -eq 0) { return "" }
  if ($dev | Where-Object { $_.Status -eq "OK" }) { return "ok" }
  return "nodriver"
}

# Windows has no built-in driver for the mirror's fastboot. Google's USB driver works, but Windows will not pick it by
# itself, so: download it (checked for a valid signature), copy its folder to the clipboard, open Device Manager, and say
# exactly what to click. Driver installs need you (Windows asks for an administrator's OK); this script never forces one.
function Help-Driver {
  $dir = Join-Path $ToolsDir "usb_driver"
  if (-not (Test-Path (Join-Path $dir "android_winusb.inf"))) {
    Write-Host "  downloading Google's USB driver (about 8 MB)..."
    New-Item -ItemType Directory -Force -Path $ToolsDir | Out-Null
    $zip = Join-Path $ToolsDir "usb_driver.zip"
    Invoke-WebRequest -Uri $USB_DRIVER_URL -OutFile $zip -UseBasicParsing
    Expand-Archive -Path $zip -DestinationPath $ToolsDir -Force
    Remove-Item $zip
  }
  $cats = @(Get-ChildItem -Path $dir -Filter *.cat -ErrorAction SilentlyContinue)
  if ($cats.Count -eq 0 -or ($cats | Where-Object { (Get-AuthenticodeSignature -FilePath $_.FullName).Status -ne "Valid" })) {
    throw "Google's USB driver download is not correctly signed. Delete $dir and try again."
  }
  try { Set-Clipboard -Value $dir } catch { }
  Start-Process devmgmt.msc
  Write-Host ""
  Write-Host "Windows sees the mirror but has no driver for it. Device Manager is opening:" -ForegroundColor Yellow
  Write-Host "  1. Find 'Android' (with a yellow mark) under 'Other devices'. Right-click it > Update driver."
  Write-Host "  2. Browse my computer for drivers > Let me pick from a list > Next > Have Disk... > Browse."
  Write-Host "  3. Paste this folder (it is on your clipboard) and pick android_winusb.inf:"
  Write-Host "       $dir" -ForegroundColor Cyan
  Write-Host "  4. Choose 'Android Bootloader Interface' > Next > Yes. Leave this window open: it carries on by itself."
}

# Waits until fastboot lists the mirror (up to 15 minutes), helping with the driver when Windows needs one.
function Wait-Fastboot {
  $helped = $false
  for ($i = 0; $i -lt 180; $i++) {
    $listed = @(fastboot devices 2>$null | Where-Object { $_ -match '\sfastboot\s*$' })
    if ($listed.Count -eq 1) { Write-Host "  ok  the mirror is in fastboot" -ForegroundColor Green; return }
    if ($listed.Count -gt 1) { throw "more than one device is in fastboot. Unplug the others and run the installer again." }
    $usb = Fastboot-Usb
    if ($usb -eq "nodriver" -and -not $helped) { Help-Driver; $helped = $true }
    if ($i -eq 0 -and $usb -eq "") { Write-Host "  waiting for the mirror in fastboot (hold VOL- while switching the mirror on, about 5 seconds)..." }
    Start-Sleep -Seconds 5
  }
  throw "the mirror did not show up in fastboot within 15 minutes. Check that it is a data cable (many only charge), try another USB port, and see the install guide's 'Get Windows to see fastboot'."
}

# Runs one fastboot step and stops the installer if it fails (a half-flashed mirror must not go on to the next step).
function Fastboot-Step([string[]]$fbArgs) {
  & fastboot @fbArgs
  if ($LASTEXITCODE -ne 0) { throw "fastboot $($fbArgs -join ' ') failed. Nothing after it was done; fix the cause and run the installer again (it is safe to repeat)." }
}

function Verify-Sha($dir, [string[]]$required) {
  $sums = Join-Path $dir "SHA256SUMS"
  if (-not (Test-Path $sums)) { throw "SHA256SUMS not found in $dir. Download it from the release." }
  $seen = @{}
  foreach ($line in Get-Content $sums) {
    if ($line -match '^\s*([0-9a-fA-F]{64})\s+\*?(.+?)\s*$') {
      $want = $Matches[1].ToLower(); $name = $Matches[2]
      $path = Join-Path $dir $name
      if (-not (Test-Path $path)) { continue }
      $got = (Get-FileHash $path -Algorithm SHA256).Hash.ToLower()
      if ($got -ne $want) { throw "$name does not match its published SHA-256. Do not flash it. Download it again." }
      Write-Host "  ok  $name" -ForegroundColor Green
      $seen[$name] = $true
    }
  }
  foreach ($r in $required) { if (-not $seen[$r]) { throw "$r is missing, or not listed in SHA256SUMS." } }
}

# Find `old` exactly once in `buf` and overwrite it with `new` (same length). Returns the offset.
function Swap-Once([byte[]]$buf, [byte[]]$old, [byte[]]$new, [string]$what = "the project key") {
  if ($old.Length -ne $new.Length) { throw "internal: the old and new $what differ in length." }
  $first = -1; $count = 0
  $last = $buf.Length - $old.Length
  $b0 = $old[0]
  for ($i = 0; $i -le $last; $i++) {
    if ($buf[$i] -ne $b0) { continue }
    $match = $true
    for ($j = 1; $j -lt $old.Length; $j++) { if ($buf[$i + $j] -ne $old[$j]) { $match = $false; break } }
    if ($match) { if ($first -lt 0) { $first = $i }; $count++ }
  }
  if ($count -eq 0) { throw "$what was not found in userdata.sparse. Is this a lemon glass panes 2AO (or mirror-android) image?" }
  if ($count -gt 1) { throw "$what appears $count times in userdata.sparse; the file is not as expected." }
  [System.Array]::Copy($new, 0, $buf, $first, $new.Length)
  return $first
}

function Count-Of([byte[]]$buf, [byte[]]$pat) {
  $n = 0; $last = $buf.Length - $pat.Length; $b0 = $pat[0]
  for ($i = 0; $i -le $last; $i++) {
    if ($buf[$i] -ne $b0) { continue }
    $m = $true
    for ($j = 1; $j -lt $pat.Length; $j++) { if ($buf[$i + $j] -ne $pat[$j]) { $m = $false; break } }
    if ($m) { $n++ }
  }
  return $n
}

# `text` followed by comment lines ('#', dots, newline; at most 64 bytes each, which wpa_supplicant reads as one line) up to
# exactly `size` bytes. Same bytes as pad_block in add-wifi-placeholder.py.
function Pad-Block([byte[]]$text, [int]$size) {
  if ($text.Length -gt $size) { throw "the Wi-Fi entry is too long for the space in userdata ($($text.Length) of $size bytes)." }
  $out = New-Object System.Collections.Generic.List[byte]
  $out.AddRange($text)
  while ($out.Count -lt $size) {
    $n = [math]::Min(64, $size - $out.Count)
    if ($n -eq 1) { $out.Add(10) } else { $out.Add(35); for ($k = 0; $k -lt $n - 2; $k++) { $out.Add(46) }; $out.Add(10) }
  }
  return ,$out.ToArray()
}

function To-Hex([byte[]]$b) { return (($b | ForEach-Object { $_.ToString("x2") }) -join "") }

# WPA's key from a passphrase: PBKDF2-HMAC-SHA1(passphrase, SSID, 4096 rounds, 32 bytes), as wpa_passphrase and Android compute
# it. Written out because .NET's Rfc2898DeriveBytes refuses a salt shorter than 8 bytes, and an SSID can be one byte.
function Wpa-Psk([byte[]]$pass, [byte[]]$ssid) {
  $hmac = New-Object System.Security.Cryptography.HMACSHA1 (, $pass)
  $key = New-Object byte[] 32
  for ($blk = 1; $blk -le 2; $blk++) {
    $u = $hmac.ComputeHash([byte[]]($ssid + [byte[]](0, 0, 0, $blk)))
    $t = [byte[]]$u.Clone()
    for ($r = 1; $r -lt 4096; $r++) { $u = $hmac.ComputeHash($u); for ($k = 0; $k -lt 20; $k++) { $t[$k] = $t[$k] -bxor $u[$k] } }
    $take = [math]::Min(20, 32 - ($blk - 1) * 20)
    [System.Array]::Copy($t, 0, $key, ($blk - 1) * 20, $take)
  }
  $hmac.Dispose()
  return ,$key
}

# The network={...} entry for wpa_supplicant.conf, padded to the placeholder's size. SSID and key in hex, so no character in
# either can break the file. Empty password = open network.
function Wifi-Block([string]$ssid, [string]$pass, [bool]$hidden) {
  $ssidBytes = [System.Text.Encoding]::UTF8.GetBytes($ssid)
  if ($ssidBytes.Length -lt 1 -or $ssidBytes.Length -gt 32) { throw "a Wi-Fi network name is 1 to 32 bytes; '$ssid' is $($ssidBytes.Length)." }
  $lines = @("network={", "`tssid=" + (To-Hex $ssidBytes))
  if ($hidden) { $lines += "`tscan_ssid=1" }
  if ($pass) {
    if ($pass -match '^[0-9a-fA-F]{64}$') { $psk = $pass.ToLower() }
    elseif ($pass.Length -ge 8 -and $pass.Length -le 63 -and $pass -match '^[\x20-\x7e]+$') {
      $psk = To-Hex (Wpa-Psk ([System.Text.Encoding]::ASCII.GetBytes($pass)) $ssidBytes)
    } else { throw "a WPA password is 8 to 63 plain characters (letters, digits, symbols, spaces), or 64 hex digits." }
    $lines += "`tpsk=$psk", "`tkey_mgmt=WPA-PSK"
  } else {
    $lines += "`tkey_mgmt=NONE"
  }
  $lines += "`tpriority=1", "}"
  $text = [System.Text.Encoding]::ASCII.GetBytes((($lines -join "`n") + "`n"))
  return ,(Pad-Block $text $WIFI_SIZE)
}

$KIOSK = "com.nimrod.mirrorkiosk"
$RELEASES_API = "https://api.github.com/repos/git-nimrod/glass-panes/releases?per_page=30"

# Text for one argument of an `adb shell` command line: in single quotes for the mirror's shell (a ' inside becomes '\'').
function Shell-Quote([string]$s) { return "'" + ($s -replace "'", "'\''") + "'" }

# adb refuses to guess when it sees more than one device, and a mirror with network adb shows up twice (USB and
# <address>:5555). Pick the USB one (or the only one) and point every later adb command at it with ANDROID_SERIAL.
function Use-OneMirror {
  for ($i = 0; $i -lt 120; $i++) {
    $ready = @(adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '^\S+\s+device$' } | ForEach-Object { ($_ -split '\s+')[0] })
    $usb = @($ready | Where-Object { $_ -notmatch ':' })
    if ($usb.Count -gt 1) { throw "more than one device is plugged in by USB ($($usb -join ', ')). Unplug the others and run: .\install-mirror.ps1 -SetupOnly" }
    if ($usb.Count -eq 1) { $env:ANDROID_SERIAL = $usb[0]; return }
    if ($ready.Count -eq 1) { $env:ANDROID_SERIAL = $ready[0]; return }
    Start-Sleep -Seconds 5
  }
  if ($script:Flashed) { No-Adb-After-Flash }
  throw "no mirror showed up in 'adb devices' within 10 minutes. Check the USB cable, then run: .\install-mirror.ps1 -SetupOnly"
}

# The flash worked but the mirror never showed up over USB once Android was running. Some units never do (lemon.glass:
# "Never shows on USB"), and a plugged-in Ethernet cable does the same (the jack and micro-USB share one controller). Say what
# that means for this mirror and stop, instead of a bare timeout.
function No-Adb-After-Flash {
  Write-Host ""
  Write-Host "The flash finished, but the mirror never showed up over USB after Android started." -ForegroundColor Yellow
  Write-Host "Some mirrors never do once Android is running, so the installer can't finish the setup over the cable. That's OK:"
  if ($script:WifiInImage) {
    Write-Host "  - Your Wi-Fi network is already in the image, so the mirror should join '$WifiSsid' by itself."
  } else {
    Write-Host "  - Unplug the USB cable and plug an Ethernet cable into the mirror (Ethernet doesn't work while the USB cable is in)."
  }
  if ($script:LauncherFree) {
    Write-Host "  - This image has no other home app, so the mirror goes straight to Lemon Glass Panes."
  } else {
    Write-Host "  - This image still has Android's stock launcher, which the installer hides over USB. Without USB the mirror can stay on"
    Write-Host "    'Select a home app'. Flash a 2AO image newer than v1.0.1226, which doesn't have it."
  }
  Write-Host "  - Pair it in Home Assistant with the six-digit code on the mirror's screen (Lemon Glass Panes > Mirrors > Add mirror >"
  Write-Host "    Pair with a code). Your router's device list shows the mirror's address."
  if ($Guided) { Read-Host "`nPress Enter to close" | Out-Null }
  exit 2
}

function Wait-Booted {
  Write-Host "Waiting for Android to finish starting (the first boot can take about 5 minutes)..."
  Use-OneMirror
  for ($i = 0; $i -lt 120; $i++) {
    $done = (adb shell getprop sys.boot_completed 2>$null | Out-String).Trim()
    if ($done -eq "1") { Start-Sleep -Seconds 10; return }
    Start-Sleep -Seconds 5
  }
  throw "Android did not finish starting within 10 minutes. Unplug the mirror's power, plug it back in, then run: .\install-mirror.ps1 -SetupOnly"
}

# The newest Mirror Kiosk release on GitHub, downloaded and checked against GitHub's published SHA-256. Returns the file path.
function Get-AppRelease {
  Write-Host "Looking for the newest Mirror Kiosk app on GitHub..."
  $rels = Invoke-RestMethod -Uri $RELEASES_API -Headers @{ "User-Agent" = "glass-panes-installer" }
  $best = $null; $bestV = $null
  foreach ($r in $rels) {
    if ($r.draft -or $r.tag_name -notmatch '^app-v(\d+)\.(\d+)\.(\d+)$') { continue }
    $v = [version]("{0}.{1}.{2}" -f $Matches[1], $Matches[2], $Matches[3])
    $name = "mirror-kiosk-v{0}.apk" -f $v
    $asset = $r.assets | Where-Object { $_.name -eq $name } | Select-Object -First 1
    if (-not $asset -or "$($asset.digest)" -notmatch '^sha256:([0-9a-f]{64})$') { continue }
    $sha = $Matches[1]
    if (-not $bestV -or $v -gt $bestV) { $bestV = $v; $best = @{ url = $asset.browser_download_url; name = $name; sha = $sha } }
  }
  if (-not $best) { throw "No Mirror Kiosk release with a published SHA-256 was found on GitHub. Download the APK yourself and run again with -AppApk <file>." }
  $file = Join-Path $env:TEMP $best.name
  Write-Host "  downloading $($best.name) (about 90 MB)..."
  Invoke-WebRequest -Uri $best.url -OutFile $file -UseBasicParsing
  if ((Get-FileHash $file -Algorithm SHA256).Hash.ToLower() -ne $best.sha) { Remove-Item $file; throw "The downloaded app does not match the SHA-256 GitHub publishes. Try again." }
  Write-Host "  ok  $($best.name) matches its published SHA-256" -ForegroundColor Green
  return $file
}

# Everything after the first boot, over USB: the app, its permissions, the launcher, Wi-Fi, and the pairing screen.
function Finish-Setup {
  Wait-Booted
  Write-Host "`nFinishing the setup on the mirror..." -ForegroundColor Cyan
  $where = (adb shell pm path $KIOSK 2>$null | Out-String).Trim()
  if (-not $where) {
    $apk = if ($AppApk) { $AppApk } else { Get-AppRelease }
    if (-not (Test-Path $apk)) { throw "App file not found: $apk" }
    Write-Host "  installing the Mirror Kiosk app (this image does not have it built in)..."
    adb install -r $apk
    $where = (adb shell pm path $KIOSK 2>$null | Out-String).Trim()
    if (-not $where) { throw "The app did not install. Check the messages above." }
  } elseif ($AppApk) {
    # an app given with -AppApk (or sitting next to the installer) goes on as an update, over the built-in one too
    if (-not (Test-Path $AppApk)) { throw "App file not found: $AppApk" }
    Write-Host "  installing $(Split-Path -Leaf $AppApk) over the app that is there..."
    adb install -r $AppApk
    if ($LASTEXITCODE -ne 0) { throw "The app did not install. Check the messages above." }
    Write-Host "  ok  the Mirror Kiosk app is updated" -ForegroundColor Green
  } elseif ($where -match '/system/priv-app/') {
    Write-Host "  ok  the Mirror Kiosk app is built into this image" -ForegroundColor Green
  } else {
    Write-Host "  ok  the Mirror Kiosk app is installed" -ForegroundColor Green
  }
  # Repeated on purpose: the 2AO image's built-in app (from mirror-android-3 on) already has all of these, older images need them. Errors are harmless here.
  foreach ($perm in @("android.permission.CAMERA", "android.permission.RECORD_AUDIO", "android.permission.ACCESS_COARSE_LOCATION")) {
    adb shell pm grant $KIOSK $perm 2>$null | Out-Null
  }
  adb shell dpm set-active-admin "$KIOSK/.ScreenAdmin" 2>$null | Out-Null
  Write-Host "  ok  camera, microphone and location allowed; screen switch ready" -ForegroundColor Green
  # Images up to 2ao-v1.0.1226 still carry Android's stock launcher (priv-app/Trebuchet, package com.android.launcher3), so
  # Android asks "Select a home app" until it is hidden. `pm hide` answers "Package ... new hidden state: true" when it worked.
  if ((adb shell pm path com.android.launcher3 2>$null | Out-String).Trim()) {
    $hide = (adb shell pm hide com.android.launcher3 2>&1 | Out-String).Trim()
    if ($hide -match 'new hidden state: true') {
      Write-Host "  ok  Android's stock launcher is hidden, so the mirror won't ask which home app to use" -ForegroundColor Green
      adb shell am start -n "$KIOSK/.MainActivity" 2>$null | Out-Null
    } else {
      Write-Host "  Could not hide Android's stock launcher, so the mirror may ask 'Select a home app'. Android said: $hide" -ForegroundColor Yellow
      Write-Host "  Try once more by hand: adb shell pm hide com.android.launcher3   (it should answer 'new hidden state: true')" -ForegroundColor Yellow
    }
  } else {
    Write-Host "  ok  no stock launcher to hide (not in this image, or already hidden)" -ForegroundColor Green
  }

  if ($WifiSsid -and $script:WifiInImage) {
    adb shell am start -n "$KIOSK/.MainActivity" | Out-Null
    Write-Host "  your Wi-Fi network went into the image; waiting for the mirror to join it..."
  } elseif ($WifiSsid) {
    if ($WifiSsid.Contains('"')) { throw "The network name contains a double quote, which this script cannot pass on. Join it with scrcpy instead." }
    $secure = Read-Host "Wi-Fi password for '$WifiSsid' (leave empty for an open network)" -AsSecureString
    $pass = [System.Runtime.InteropServices.Marshal]::PtrToStringAuto([System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure))
    if ($pass.Contains('"')) { throw "The password contains a double quote, which this script cannot pass on. Join the network with scrcpy instead." }
    $cmd = "am start -n $KIOSK/.MainActivity --es wifi_ssid " + (Shell-Quote $WifiSsid)
    if ($pass) { $cmd += " --es wifi_pass " + (Shell-Quote $pass) }
    if ($WifiHidden) { $cmd += " --es wifi_hidden 1" }
    adb shell $cmd | Out-Null
    $pass = $null; $cmd = $null
    Write-Host "  sent the Wi-Fi network to the mirror; waiting for it to join..."
  } else {
    adb shell am start -n "$KIOSK/.MainActivity" | Out-Null
  }

  $ip = ""
  for ($i = 0; $i -lt 30; $i++) {
    $line = (adb shell ip -f inet addr show wlan0 2>$null | Out-String)
    if ($line -match 'inet (\d+\.\d+\.\d+\.\d+)') { $ip = $Matches[1]; break }
    Start-Sleep -Seconds 3
  }
  if ($ip) {
    Write-Host "  ok  the mirror is on Wi-Fi at $ip" -ForegroundColor Green
  } elseif ($WifiSsid) {
    Write-Host "  The mirror has not joined '$WifiSsid' yet. Check the name and password and run: .\install-mirror.ps1 -SetupOnly -WifiSsid `"$WifiSsid`"" -ForegroundColor Yellow
  } else {
    Write-Host "  The mirror is not on Wi-Fi. Run again with -SetupOnly -WifiSsid `"<your network>`" (or join with scrcpy)." -ForegroundColor Yellow
  }
  Write-Host "`nNow pair it: the mirror shows a six-digit code." -ForegroundColor Cyan
  Write-Host ("In Home Assistant: Lemon Glass Panes (sidebar) > Mirrors > Add mirror > Pair with a code. Type the code" + $(if ($ip) { " and the address $ip" } else { " and the mirror's address" }) + ".")
}

# Files in this same folder (a test package, or downloads put next to the installer) are used as they are: the image files after the
# SHA-256 check, and a Mirror Kiosk APK as the app to install (it is checked too when SHA256SUMS lists it)
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $AppApk) {
  $nextApk = Get-ChildItem -Path $Here -Filter "mirror-kiosk-v*.apk" -File -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
  if ($nextApk) { $AppApk = $nextApk.FullName }
}
Write-Host "`nLemon Glass Panes mirror installer" -ForegroundColor Cyan
if ($Guided -and -not $WifiSsid) {
  $WifiSsid = (Read-Host "Name of the Wi-Fi network the mirror should join (leave empty to skip)").Trim()
  if ($WifiSsid -and -not $WifiHidden) { $WifiHidden = ((Read-Host "Is it a hidden network? (y/N)").Trim() -match '^[yY]') }
}
if ($SetupOnly) {
  Need adb
  Finish-Setup
  exit 0
}
if (-not $ImageDir -and (Test-Path (Join-Path $Here "userdata.sparse")) -and (Test-Path (Join-Path $Here "SHA256SUMS"))) { $ImageDir = $Here }
if (-not $ImageDir) {
  $ImageDir = Join-Path $env:USERPROFILE "Downloads\lemonglass-panes-2ao-v1.0.1226"
  Get-ImageRelease $ImageDir
}
if (-not $NoFlash) { Need adb; Need fastboot }

$system = Join-Path $ImageDir "system.img"
$udata  = Join-Path $ImageDir "userdata.sparse"
$out    = Join-Path $ImageDir "userdata-yours.sparse"
if (-not (Test-Path $udata)) { throw "userdata.sparse not found in $ImageDir." }
if (-not $NoFlash -and -not (Test-Path $system)) { throw "system.img not found in $ImageDir." }

Write-Host "`nChecking the downloads..."
$required = @("userdata.sparse"); if (-not $NoFlash) { $required += "system.img" }
Verify-Sha $ImageDir $required

# your key: make sure it exists, then read and check it
if (-not (Test-Path $KeyPub)) {
  Write-Host "`nNo adb key yet; creating one with 'adb start-server'..."
  Need adb
  adb start-server | Out-Null
}
if (-not (Test-Path $KeyPub)) { throw "could not find or create your adb public key at $KeyPub." }
$lines = @(Get-Content $KeyPub | Where-Object { $_ -match '\S' })
if ($lines.Count -ne 1) { throw "expected exactly one key in $KeyPub." }
$yourKey = ($lines[0].Trim() -split '\s+')[0]
try { $decoded = [System.Convert]::FromBase64String($yourKey) } catch { throw "$KeyPub is not an adb public key." }
if ($yourKey.Length -ne $KEY_CHARS -or $decoded.Length -ne 524) { throw "$KeyPub is not an Android adb RSA public key (wrong size)." }
if ($yourKey -eq $SHIPPED_KEY) { throw "$KeyPub IS the shared project key. Use your own key (if you followed the guide for images 1 or 2, copy your adbkey.mine and adbkey.pub.mine files back first)." }
Write-Host "Using your adb key: $KeyPub" -ForegroundColor Green

# swap the project key for yours in a copy of userdata.sparse
Write-Host "`nWriting your key into a copy of userdata ($([System.IO.Path]::GetFileName($out)))..."
$enc = [System.Text.Encoding]::ASCII
$buf = [System.IO.File]::ReadAllBytes($udata)
$at = Swap-Once $buf ($enc.GetBytes($SHIPPED_KEY)) ($enc.GetBytes($yourKey))
$offCount = Count-Of $buf ($enc.GetBytes($NET_ADB_OFF))
if ($NetworkAdb) {
  if ($offCount -ne 1) { throw "this userdata.sparse has no network adb setting (found $offCount); it needs the 2AO image from mirror-android-3 on. Run again without -NetworkAdb." }
  $off = $enc.GetBytes($NET_ADB_OFF); $on = $enc.GetBytes($NET_ADB_ON)
  $last = $buf.Length - $off.Length
  for ($i = 0; $i -le $last; $i++) {
    if ($buf[$i] -ne $off[0]) { continue }
    $m = $true
    for ($j = 1; $j -lt $off.Length; $j++) { if ($buf[$i + $j] -ne $off[$j]) { $m = $false; break } }
    if ($m) { [System.Array]::Copy($on, 0, $buf, $i, $on.Length); break }
  }
  Write-Host "  ok  network adb will be on (port 5555), kept across restarts" -ForegroundColor Green
}
$wifiOld = Pad-Block ($enc.GetBytes($WIFI_HEAD)) $WIFI_SIZE
$script:LauncherFree = ((Count-Of $buf $wifiOld) -eq 1)     # the userdata with a Wi-Fi place came with the image that has no stock launcher
if ($WifiSsid -and -not $NoFlash -and $script:LauncherFree) {
  $secure = Read-Host "Wi-Fi password for '$WifiSsid' (leave empty for an open network)" -AsSecureString
  $pass = [System.Runtime.InteropServices.Marshal]::PtrToStringAuto([System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure))
  $wifiNew = Wifi-Block $WifiSsid $pass ([bool]$WifiHidden)
  $pass = $null
  $wifiAt = Swap-Once $buf $wifiOld $wifiNew "the Wi-Fi space"
  $script:WifiInImage = $true
  Write-Host "  ok  your Wi-Fi network '$WifiSsid' goes into the image (the mirror joins it by itself after flashing)" -ForegroundColor Green
}
[System.IO.File]::WriteAllBytes($out, $buf)
$buf = $null
$check = [System.IO.File]::ReadAllBytes($out)
if ((Count-Of $check ($enc.GetBytes($SHIPPED_KEY))) -ne 0) { throw "the project key is still in the copy." }
if ((Count-Of $check ($enc.GetBytes($yourKey))) -ne 1) { throw "your key is not in the copy exactly once." }
if ($check.Length -ne (Get-Item $udata).Length) { throw "the copy changed size." }
if ($NetworkAdb -and (Count-Of $check ($enc.GetBytes($NET_ADB_ON))) -ne 1) { throw "the network adb setting is not in the copy exactly once." }
if ($script:WifiInImage -and ((Count-Of $check $wifiNew) -ne 1 -or (Count-Of $check $wifiOld) -ne 0)) { Remove-Item $out; throw "the Wi-Fi network is not in the copy exactly once." }
$check = $null; $wifiNew = $null
Write-Host "  ok  your key is in userdata-yours.sparse (at byte $at); the download is untouched." -ForegroundColor Green

if ($NoFlash) {
  Write-Host "`n-NoFlash: stopping here. Nothing was sent to the mirror." -ForegroundColor Cyan
  exit 0
}

# confirm, then flash
Write-Host "`n*** This ERASES the mirror and installs Lemon Glass Panes. It cannot be undone. ***" -ForegroundColor Red
Write-Host "Lemon Glass Panes is a community project, not made by, affiliated with or endorsed by lululemon. Flashing ends" -ForegroundColor Yellow
Write-Host "Lululemon Studio on this mirror (their terms don't allow other software, so they can close your Studio account)" -ForegroundColor Yellow
Write-Host "and almost certainly voids any warranty. No lululemon apps are installed. Your hardware, your risk." -ForegroundColor Yellow
Write-Host "Connect the USB cable and put the mirror in fastboot: with the power switch off, hold VOL- and switch it on, keep"
Write-Host "holding about 5 seconds (the screen stays black). A mirror already running Lemon Glass Panes: adb reboot bootloader."
$go = Read-Host "Type FLASH to continue, anything else to stop"
if ($go -ne "FLASH") {
  if ($script:WifiInImage) { Remove-Item $out; Write-Host "Stopped. Nothing was flashed. userdata-yours.sparse held your Wi-Fi key, so it was deleted." }
  else { Write-Host "Stopped. Nothing was flashed. userdata-yours.sparse is ready whenever you are." }
  exit 0
}

try {
  Wait-Fastboot
  Fastboot-Step @("getvar", "product")
  Fastboot-Step @("flash", "system", $system)
  Fastboot-Step @("-S", "0", "flash", "userdata", $out)     # -S 0 as in the install guide: send userdata exactly as built
  Fastboot-Step @("reboot")
} finally {
  # the copy holds your Wi-Fi key: never leave it on disk, flashed or not (the next run makes a new one)
  if ($script:WifiInImage -and (Test-Path $out)) { Remove-Item $out; Write-Host "  (deleted userdata-yours.sparse: it held your Wi-Fi key)" }
}
$script:Flashed = $true

Write-Host "`nRebooting. The first boot is slow (up to about 5 minutes)."
Finish-Setup
if ($NetworkAdb) {
  Write-Host "adb over the network is on and stays on after restarts: adb connect <mirror address>:5555" -ForegroundColor Yellow
  Write-Host "Unplug the USB cable first: while USB is connected, Android 6 gives the approval to USB and the network shows 'unauthorized'." -ForegroundColor Yellow
  Write-Host "('failed to authenticate' before 'device' is normal.)" -ForegroundColor Yellow
}
Write-Host "`nDone. After pairing, app updates come from Home Assistant (Settings > Updates) on the 2AO image from mirror-android-3 on." -ForegroundColor Cyan
