# Lululemon Studio mirror, part 1: install Android

This guide puts Lemon Glass Panes on a **Lululemon Studio mirror** ("Model One", formerly Mirror.co). It replaces the mirror's own software with Android 6.0.1 and the Lemon Glass Panes Mirror app, using the **lemon glass panes 2AO** image (`lemonglass-panes-2ao-v1.2.1209`; earlier versions were called `mirror-android-1` to `mirror-android-3`).

Summary: **put the mirror in fastboot, double-click the installer, then pair the mirror in Home Assistant.** The installer downloads what it needs (Google's `adb` and `fastboot`, and the image), checks every file, makes the mirror trust your computer's own adb key, flashes the mirror, joins your Wi-Fi and shows the pairing code. You do not install anything first, build anything, or tap anything on the mirror. (Fastboot is a mode of the mirror's bootloader in which it waits for your computer to send it files.)

> [!TIP]
> **Installing from a web page:** [Kiln](https://kiln.glassworks.dev/lululemon-mirror), the installer made by the Glassworks project, installs the Lemon Glass Panes Android image from Chrome or Edge, with no download or script on your computer. It is a separate project in beta: follow its own steps. The pairing at the end (step 5) is the same.
> As of December 2026 Kiln installs the older `lemonglass-panes-2ao-v1.0.1226` image, not the newest one. That image can stop on **Select a home app** after the first start ([the fix](../troubleshooting.md)), and its Mirror app is older: once it is paired, install the newer app from Home Assistant ([Update the Mirror app](update-app.md)).

With the lemon glass panes 2AO image the app is built in, so you **don't need part 2**. [Part 2: install the app](install-app-lululemon-studio.md) is only for mirrors still on images 1 or 2.

> [!CAUTION]
> **There is no way back.** This **permanently erases the lululemon software**. You can't take a backup first, because the bootloader refuses reads. Don't do this to a mirror you still want to use as a Lululemon mirror.

> [!WARNING]
> **Don't root it, and never run `fastboot flash boot`.** The locked bootloader still lets you write `boot`, but it only starts Lululemon's own signed one, and nobody has a copy to put back. Owners have bricked mirrors this way (with lk2nd or an AOSP `boot.img`). If you root or flash `boot` and hit problems, **there's no known fix**: the mirror is likely done for good. `fastboot boot <file>` is the safe way to try an image (it writes nothing), but the locked bootloader refuses unsigned ones, so it isn't a way in either. If you have root anyway, back up `boot` before you touch it.

> [!NOTE]
> **Tested on:** one unit. Board `MIR63A0-00-P1` (sticker reads `PCA#500240 RevP21`), stock software 1.25.0, flashed from Windows 11. Other boards and firmware versions are listed in [Which mirrors work](../compatibility.md#which-mirrors-work). Reports for other units are welcome.

> **Credit.** The Lululemon-mirror community worked out how to run Android on this hardware. Thanks to Onemoremichael, lrinQVQ, TimStewartJ, repairman29, porcuswine, vgab7 and everyone else in those threads.

## Step 0: make sure your mirror has the right board

**Do this before you buy, open or flash anything.** Flashing replaces Lululemon's software, and there's no self-serve way back yet: see [Going back to stock](https://lemon.glass/guides/#doc/mirror/back-to-stock) on lemon.glass. These images are built for the Qualcomm **MSM8916** board (`MIR63A0-00-P1`, tested on RevP21). Other owners report that some newer mirrors use a different NXP-based board (i.MX8M Mini). That board needs different software, **and these images will not work on it**. Flashing the wrong image can leave a mirror that will not start.

- **Sticker on the main board** (near the micro-USB and Ethernet end): `MIR63A0-00-P1`, ideally `RevP21`. If it says anything else, stop and [report what yours says](https://github.com/git-nimrod/glass-panes/issues/new/choose).
- **The FCC ID on the back sticker** (near where the power cable goes in): `2AOSD-RLSYM1R0` is the board these images are for. If the sticker says **"Contains: FCC ID `VPYLBEE5HY1MW`"** it is the newer NXP board, and these images will not work. Community projects exist for that board: see [Other boards and write-ups](../compatibility.md#other-boards-and-write-ups).
- **In fastboot** (step 1 below), `fastboot getvar product` must print `MSM8916`, and the partition sizes must match [the hardware page](hardware.md#what-the-bootloader-reports). `getvar all` prints nothing on this bootloader, so ask for each value one at a time. If they don't match, **don't flash**.
- **Optional, helps your report:** note which stock software version the mirror started on. On a mirror that is still set up for someone else's Wi-Fi, join the Wi-Fi hotspot it makes, then open that network's gateway address (the one ending in `.1`, which your computer shows for the connection) on port `8080` in a browser. This showed the version on one unit and may not work on others.

Older units are more likely to have the Qualcomm board, and later-production units are more likely to have the NXP board. Only the sticker confirms it.

## What you need

| | |
|---|---|
| A mirror | Model One with the **MIR63A0-00-P1 RevP21** board. The sticker is on the main board near the micro-USB and Ethernet end. (The "FW AD V1.01" sticker is **not** the board id.) RevP18, RevP19 and RevP20 units on newer stock software have also worked (see [which mirrors work](../compatibility.md#which-mirrors-work)) |
| Cable and computer | A **data** micro-USB cable (many cables only charge) and a Windows, Mac or Linux computer with an internet connection. Nothing to install first: the installer fetches Google's `adb` and `fastboot` itself if they aren't there. [scrcpy](https://github.com/Genymobile/scrcpy) is optional |
| The installer | One download: **[Glass-Panes-Mirror-Installer.zip](https://github.com/git-nimrod/glass-panes/releases/download/lemonglass-panes-2ao-v1.2.1209/Glass-Panes-Mirror-Installer.zip)**. It downloads the image itself (about 1.2 GB). No Git, GitHub account or programming tools needed |
| Home Assistant | Lemon Glass Panes 1.0.0 or newer, for pairing at the end |
| Time | About an hour, most of it opening the mirror. The first boot after flashing takes about 5 minutes |

## 1. Open the mirror and find the buttons

You only need this step for the first flash from lululemon's software. Nothing here changes the mirror yet.

1. Open the case. On some units a rear service hatch gives access to the board.
2. Find the two small buttons next to the "FW AD V1.01" sticker: **SW3 = VOL-** and **SW1 = VOL+**. The power button is a separate lone button near the camera connector.
3. Power comes from the wall through a power-supply board into the main board's 24 V connector. The micro-USB port is **data only**. It does not power the mirror.

| Hold at cold power-on | What happens |
|---|---|
| **VOL- (SW3)** | **Fastboot.** Use this one. The glass stays black in fastboot |
| VOL+ (SW1) | The lululemon update screen ("Update Complete!" with a checkmark, no menu), then it reboots. Not useful for this guide |
| **Both** | Qualcomm EDL mode. **Avoid.** Generic programmers are rejected by the maker's secure boot |

A **cold boot** means cutting wall power. One method: plug the mirror into a **switched power strip**, hold VOL- with a toothpick, switch the strip on, and keep holding for about 5 seconds.

**How to tell you are in fastboot.** The screen stays black in fastboot, so check on the computer: hold VOL- while the power comes on and **keep holding for about 5 seconds**. You don't need to restart afterwards. On Windows, Device Manager then shows an unknown **"Android"** device (step 2). On a Mac (the tested path is Windows, so this is unverified), run `system_profiler SPUSBDataType` while you are still holding: an **"Android"** entry with vendor `0x18d1` and product `0xd00d` means fastboot, and `fastboot devices` should list it. If nothing shows up at all, the **cable** is the most likely cause (see step 2).

**Never connect anything to the UART pins** (header P1 and the pads near the audio header). They are **1.8 V logic, and the adapter's VCC must never be connected**. You don't need UART for this guide.

## 2. Get Windows to see fastboot

**The installer handles this (step 4):** when Windows sees the mirror in fastboot but has no driver for it, the installer downloads Google's USB driver, opens Device Manager, puts the driver's folder on your clipboard and lists the four clicks. Follow the steps below only if you flash by hand.

1. Connect the micro-USB cable and boot the mirror into fastboot (step 1).
2. In **Device Manager**, fastboot first appears as an unknown **"Android"** device with an error (`USB\VID_18D1&PID_D00D`).
3. Install the driver. Get **Google USB Driver** (Android Studio's **SDK Manager > SDK Tools**, or let the installer download it to `%LOCALAPPDATA%\GlassPanes\usb_driver`). Then in **Device Manager**, right-click the device and choose **Update driver > Browse my computer > Let me pick > Have Disk**. Type the **full literal path** to the driver folder (the variable `%LOCALAPPDATA%` does **not** expand there). Choose **Android Bootloader Interface**.
4. Use the Google driver. Reports on **Zadig with the WinUSB driver** are mixed: it worked for one owner of this board and failed for another.
5. Use a **normal (non-admin)** terminal and run `fastboot devices`. **Expected:** it lists the mirror.
6. **If nothing is listed at all**, and Device Manager shows no new device (on a Mac, `system_profiler` shows nothing), the usual cause is the **cable**. It has to be a micro-USB **data** cable, and many are charge-only. Try a different cable and a different USB port before anything else.
7. **Windows still won't see it, or the driver won't install?** Use a Linux live USB instead: Linux needs no driver for fastboot. See [Fastboot from a Linux live USB](fastboot-linux.md). On Linux or a Mac, run `sh install-mirror.sh` from the installer folder (same steps as the Windows one), or install [by hand](#install-by-hand).

## 3. Download the installer

1. Download **[Glass-Panes-Mirror-Installer.zip](https://github.com/git-nimrod/glass-panes/releases/download/lemonglass-panes-2ao-v1.2.1209/Glass-Panes-Mirror-Installer.zip)** (one small file).
2. Right-click it and choose **Extract All...**, then open the folder it makes. (Double-clicking inside the zip without extracting doesn't work.)

The folder holds the double-click launcher, the installer script and a short **READ ME FIRST** with these steps. The installer downloads the image files itself into `Downloads\lemonglass-panes-2ao-v1.2.1209` and checks each one against the fingerprint GitHub publishes, then against `SHA256SUMS`. If the download breaks off, run it again: files that are already there and correct are kept.

Already downloaded `system.img`, `userdata.sparse` and `SHA256SUMS` yourself? Put them in one folder and pass it with `-ImageDir` (see the options below).

## 4. Run the installer

**Double-click (recommended):** in the folder you extracted, double-click **`Install Glass Panes mirror.cmd`**. Windows may say the file came from the internet: choose **Run** (or **More info > Run anyway**). The installer asks for your Wi-Fi name and password, downloads what it needs, tells you when to put the mirror in fastboot, and asks you to type **FLASH** before it erases anything. It changes no Windows settings.

**Mac or Linux:** open a terminal in the extracted folder and run `sh install-mirror.sh`. It does the same steps (Mac needs Python 3: `xcode-select --install`). No driver is needed.

**From PowerShell instead** (for the options below):

1. Open **Windows PowerShell** in that folder (in File Explorer, click the address bar, type `powershell` and press Enter).
2. Windows blocks scripts downloaded from the internet. Let this one run:

   ```powershell
   Unblock-File .\install-mirror.ps1
   ```

   If PowerShell still says running scripts is disabled, start it this way instead, for this one run only:

   ```powershell
   powershell -ExecutionPolicy Bypass -File .\install-mirror.ps1 -WifiSsid "Your network"
   ```

3. Run it (it tells you when to put the mirror in fastboot):

   ```powershell
   .\install-mirror.ps1 -WifiSsid "Your network"
   ```

4. Enter your Wi-Fi password when asked (leave it empty for an open network). On a 2AO image newer than 2ao-v1.0.1226, the installer puts the network into your copy of userdata before flashing, so the mirror joins Wi-Fi by itself on its first boot, even on a unit that never shows up over USB once Android runs. That copy is deleted right after flashing. On older images it sends the network over the cable instead. Android keeps it in its Wi-Fi settings either way, and the installer keeps no copy.
5. When it asks, type **FLASH**. That is the **point of no return**: the lululemon software is erased.

What it does, in order:

1. Finds Google's `adb` and `fastboot`. If they aren't on your computer it downloads Google's own platform-tools into `%LOCALAPPDATA%\GlassPanes` and checks that Google signed them. Nothing is installed system-wide.
2. Downloads the image if you didn't give `-ImageDir`, and checks both images against `SHA256SUMS`.
3. Reads **your** adb public key (`%USERPROFILE%\.android\adbkey.pub`; it makes one if you've never used `adb`) and writes it into a **copy** of the userdata image, `userdata-yours.sparse`. Your download isn't changed, and your private key never leaves your computer.
4. Waits for the mirror in fastboot (helping with the driver if Windows needs one, see step 2), flashes `system.img` and your userdata, then restarts the mirror. If a flash step fails it stops there and says so.
5. As soon as the mirror answers over the cable, checks that `system` was written in full (about a minute). If some files came out wrong, it offers to write `system` again: type **AGAIN**. If it still doesn't match, it stops and says what to send in an issue. The mirror still goes into fastboot, so nothing is broken for good.
6. Waits for the first boot (up to about 5 minutes), then finishes the setup over the cable: it confirms the app is built in, allows the camera, microphone and location, gets the screen-off switch ready, hides Android's stock launcher where the image still has one (and says whether that worked) and joins your Wi-Fi. If the mirror never shows up over USB after it starts, the installer says so and what to do instead (see [If something goes wrong](#if-something-goes-wrong)).
7. Prints the mirror's address. The mirror shows its six-digit pairing code.

To test the installer without changing the mirror, run it with `-NoFlash` first: it checks the files and writes `userdata-yours.sparse`, then stops.

| Option | What it does |
|---|---|
| `-ImageDir <folder>` | The folder with files you downloaded yourself. Leave it out and the installer downloads them |
| `-WifiSsid "<name>"` | The Wi-Fi network the mirror should join. You're asked for the password. On images newer than `lemonglass-panes-2ao-v1.0.1226` it goes into the image before flashing |
| `-WifiHidden` | The network doesn't show its name |
| `-NetworkAdb` | Turns on adb over the network (port 5555), kept on across restarts. Off unless you ask. It's set before flashing, so changing it later means running the installer again, which erases the mirror |
| `-NoFlash` | Only checks the files and makes `userdata-yours.sparse`. Nothing is sent to the mirror |
| `-SetupOnly` | Doesn't flash. Only runs the after-boot setup on a mirror that's already running and plugged in, for example to change the Wi-Fi |
| `-KeyPub <file>` | Use a different adb public key than `%USERPROFILE%\.android\adbkey.pub` |
| `-ToolsDir <folder>` | Where downloaded tools are kept. Default `%LOCALAPPDATA%\GlassPanes` |

> [!IMPORTANT]
> The mirror trusts **only the computer that ran the installer**. A different computer's adb key is refused. To control the mirror from another computer later, run the installer again from that computer (which erases the mirror), or copy your `.android\adbkey` and `adbkey.pub` to it. Keep `adbkey` private.

## 5. Pair it in Home Assistant

In Home Assistant, open **Lemon Glass Panes** in the sidebar, then **Mirrors > Add mirror > Pair with a code**. Type the six-digit code from the mirror's screen and the address the installer printed. Home Assistant sets the mirror up, including its login.

**Flashing a mirror you already had in Home Assistant?** Don't press **Add mirror**. Open that mirror's page instead (the gear on its chip in the top bar) and use **Connection > Pair again…**. It keeps the same mirror, so its entities, automations and settings carry on. **Add mirror** makes a second one (`select.glass_panes_mirror_2` and so on) and leaves the old one behind. If that already happened, see [Remove an old or doubled-up mirror](../getting-started.md#remove-an-old-or-doubled-up-mirror).

App updates now come from Home Assistant: the mirror's **Mirror app** update entity installs them, with no cable.

## 6. Set up gestures (optional)

To change panes with a swipe of your arm or hand, stand where you usually stand in front of the mirror and, in Home Assistant, open **Lemon Glass Panes > Mirrors > Settings > Gestures**. Switch on **Swipe between panes**, then press **Set up gestures**. The mirror's own screen takes it from there: stand still for a moment, then swipe towards your left and right ten times each, then flick your hand. It works out how the camera is turned and how far and fast you swipe, and keeps only those numbers, never a picture. Anyone else in the house can run it too, and each run adds to what the mirror knows.

## What to expect

- **The first boot is slow:** about 5 minutes before the pairing code shows.
- **The picture is already upright** and the screen stays on. There's no lock screen and no "which home screen" prompt. (Images up to `lemonglass-panes-2ao-v1.0.1226` still carry Android's stock launcher, which the installer hides over USB. Flashed by hand, run the `pm hide` line in step 4 of [Install by hand](#install-by-hand).)
- **Wi-Fi after a cold power-on** can take a couple of minutes. The first attempt can fail once, then Android tries again by itself.
- **A soft reboot can leave stripes in the text.** A full power cut fixes it. The Lemon Glass Panes app also turns off the display feature that causes it.
- **Android's time zone stays on UTC.** Lemon Glass Panes shows Home Assistant's time zone, so you do not need to change it.
- **The screen goes fully dark** with Home Assistant's **Screen** switch or quiet hours, with no backlight glow. To cut power completely, use a smart plug.
- **adb over the network** only works if you chose `-NetworkAdb`. Unplug the USB cable first: while USB is connected, Android gives the approval to USB and the network shows `unauthorized`. A "failed to authenticate" line before `device` is expected.
- There is **no root** (`adb` runs as the `shell` user).

## Install by hand

Use this to flash without the installer. Flashed by hand, the image trusts the shared **Lemon Glass Panes project key** instead of yours, so your computer has to use that key.

**1. Check the files.** In PowerShell, run `Get-FileHash .\system.img -Algorithm SHA256` and the same for `userdata.sparse`, and compare both with `SHA256SUMS`. On Linux: `sha256sum -c --ignore-missing SHA256SUMS`. If either one is different, stop and download it again.

**2. Use the project ADB key.** `adb` finds its key in `%USERPROFILE%\.android\`. Putting the project key there **replaces your own key for every Android device you have authorized**, so save yours first and put it back when you are done.

1. Download `adbkey` and `adbkey.pub` from [`mirror-app/android/project-key/`](../../mirror-app/android/project-key/) into a folder, for example `C:\gp-key`.
2. In PowerShell, **save your own key**, then copy the project key over it:

   ```powershell
   Copy-Item "$env:USERPROFILE\.android\adbkey" "$env:USERPROFILE\.android\adbkey.mine"
   Copy-Item "$env:USERPROFILE\.android\adbkey.pub" "$env:USERPROFILE\.android\adbkey.pub.mine"
   Copy-Item "C:\gp-key\adbkey" "$env:USERPROFILE\.android\adbkey" -Force
   Copy-Item "C:\gp-key\adbkey.pub" "$env:USERPROFILE\.android\adbkey.pub" -Force
   adb kill-server
   ```

   If you have never used `adb`, you have no key to save, and the first two lines report a missing file. Continue with the rest.

**What this means:** the project key is public. Anyone who plugs a USB cable into a mirror flashed this way can control it. adb over the network is off, so it takes physical access. The installer avoids this by putting your own key in instead.

**To put your own key back later:** copy the two `.mine` files back over `adbkey` and `adbkey.pub`, then run `adb kill-server`.

**3. Flash.** With the mirror in fastboot, from the folder that holds the files:

```bash
fastboot flash system system.img
fastboot -S 0 flash userdata userdata.sparse
fastboot reboot
```

- `system.img` is sparse, and fastboot splits it itself. Do **not** use `-S` on it.
- `userdata` **must be sent whole** (`-S 0`).
- Write `system` and `userdata` only. The locked bootloader also accepts `boot`, and writing it bricks the mirror with no known fix (see the warning at the top).

**4. Join Wi-Fi.** About 5 minutes after the reboot, `adb devices -l` should list the mirror as `device` (`unauthorized` means your computer isn't using the project key: check step 2 and that you ran `adb kill-server`). Then give the app your network (it adds it to Android's Wi-Fi settings):

```bash
adb shell "am start -n com.nimrod.mirrorkiosk/.MainActivity --es wifi_ssid 'Your network' --es wifi_pass 'Your password'"
```

This puts the password in your terminal's history; clear it afterwards if you share the computer. Alternatively, join the network in Android's Settings through scrcpy.

On images up to `lemonglass-panes-2ao-v1.0.1226`, also hide Android's stock launcher, or the mirror sits on **Select a home app** (it has no touch screen to answer it):

```bash
adb shell pm hide com.android.launcher3
```

It should answer `Package com.android.launcher3 new hidden state: true`. Images newer than `lemonglass-panes-2ao-v1.0.1226` don't have that launcher, and the command just says it's unknown.

**5. Pair it** as in [step 5](#5-pair-it-in-home-assistant).

## Coming from `mirror-android-1` or `mirror-android-2`

The 2AO image is a **fresh install**: its userdata carries your own adb key and the network adb setting, so it has to be flashed too, and that **erases the mirror's data** (the app's settings and your Wi-Fi).

1. With the mirror running and plugged in by USB, put it in fastboot without opening it: `adb reboot bootloader`. After about 10 seconds, `fastboot devices` should list it. (This worked on the tested unit. If nothing is listed and the mirror boots normally, use VOL- at a cold power-on as in step 1.)
2. If your computer is still using the project key from the old guide, put your own key back first (copy the `.mine` files back, then `adb kill-server`). The installer refuses to use the project key as "yours".
3. Run the installer (step 4), then pair the mirror again (step 5). Your panes and displays in Home Assistant are kept.

## If something goes wrong

- **Stuck before Android boots:** put the mirror back in fastboot (VOL- at cold power-on) and run the installer again. You can rewrite `system` and `userdata` as often as you like.
- **Fastboot isn't found:** repeat step 2 (the driver), and try another **cable** and USB port.
- **"does not match its published SHA-256":** download that file again. Never flash a file that doesn't match.
- **"IS the shared project key":** your computer is still using the project key from images 1 and 2. Put your own key back (the `.mine` files) and run it again.
- **"more than one device is plugged in by USB":** unplug the other Android devices, then run `.\install-mirror.ps1 -SetupOnly`.
- **Android didn't finish starting, or no mirror in `adb devices`:** wait the full 5 minutes, check the cable and USB port, then run `.\install-mirror.ps1 -SetupOnly`.
- **"the mirror never showed up over USB after Android started":** the flash worked, but some units never show up on USB once Android runs (fastboot still works on them). An Ethernet cable in the mirror's jack does the same, because the jack and the micro-USB port share one controller. On an image newer than `lemonglass-panes-2ao-v1.0.1226`, given `-WifiSsid`, the mirror joins your Wi-Fi by itself: pair it with the code on screen. Otherwise unplug the USB cable, plug in Ethernet, and pair with the code on screen. Your router's device list shows its address.
- **The mirror shows "Select a home app":** the image still has Android's stock launcher (up to `lemonglass-panes-2ao-v1.0.1226`) and it wasn't hidden. With the mirror on USB, run `adb shell pm hide com.android.launcher3`. If adb never sees the mirror, flash an image newer than `lemonglass-panes-2ao-v1.0.1226`, which doesn't have the launcher.
- **Device Manager shows "QHUSB_BULK" (or `VID_05C6&PID_9008`):** that's Qualcomm's emergency download mode (EDL), not fastboot or adb, and no ADB or fastboot driver works with it. It usually comes from holding the wrong button, or both, at power-on. Leave its driver alone (if you forced one, right-click the device, **Uninstall device**, tick **Delete the driver** if offered), cut the power, and power on again holding **only VOL-**. Fastboot shows up as `VID_18D1&PID_D00D`.
- **The mirror didn't join Wi-Fi:** check the name and password, then run `.\install-mirror.ps1 -SetupOnly -WifiSsid "Your network"`.
- **Still stuck:** open an issue and say which board revision and software version you have.

Report results for other board revisions or firmware in a Lemon Glass Panes issue. Do not post your mirror's serial number.

## Next

Pair the mirror (step 5) and start building panes: see [Getting started](../getting-started.md). [Part 2](install-app-lululemon-studio.md) is only for mirrors on images 1 or 2.
