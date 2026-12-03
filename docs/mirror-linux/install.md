# Installing Lemon Glass Panes on a Mirror 1.1 (Linux)

This is for the newer Lululemon Studio mirror, the NXP one. The sticker near the power input says **"Contains: FCC ID
`VPYLBEE5HY1MW`"** and the case is usually marked "Mirror v1.1". If your sticker says `2AOSD-RLSYM1R0` instead, you have the
Qualcomm board: use the [Android guide](../mirror-app/install-android-lululemon-studio.md). To check, see
[Which board do I have?](../mirror-app/hardware.md#which-board-do-i-have) lemon.glass compares the known ways into this board in
[Getting into a Gen 2](https://lemon.glass/guides/#doc/mirror/gen2-access).

Summary: get the mirror to its U-Boot prompt (this means opening the case), run the flasher from Windows, a Mac or Linux to back up
the mirror and write the **lemon glass VPY** image, then pair the mirror in Home Assistant. If the mirror already runs LemonadeMirror, use
[one command over SSH](#already-running-lemonademirror) instead.

> [!IMPORTANT]
> This has run on only a few mirrors so far. If something goes wrong, report it on
> [lemon.glass Discord](https://discord.gg/ueUDvpYGU) or [open an issue](https://github.com/git-nimrod/glass-panes/issues/new/choose).
> Every step can be undone (see [Going back to stock Android](#going-back-to-stock-android)).

## Credits

This kiosk builds on the work of the people who got Linux running on this board:

- jmurzy, for [jmurzy/mirror1.1](https://github.com/jmurzy/mirror1.1). The kiosk is built on their notes on booting, backing up, the camera and running
  Chromium as a kiosk on this mirror.
- ikiiftekhar2, for [LemonadeMirror](https://github.com/ikiiftekhar2/lemonademirror), the Debian Linux port that gets the display,
  speakers, mic and camera working on this board.
- gouda-percha, for [Making Lululemonade](https://failedattempts.neocities.org/), the write-up of taking this board apart.

The lemon glass VPY image is LemonadeMirror with Lemon Glass Panes added, and LemonadeMirror's licence and credits ship with it. The steps for
getting into the mirror are their work, so this guide links to their guides instead of copying them.

Thanks also to @aguilaair from [Glassworks](https://github.com/GlassworksHQ/glassworks), who shared Vitro, the renderer that native
panes on the Android mirror are built on, and Kiln, the Glassworks web installer that can install the Lemon Glass Panes Android image.

## What you need

- A Mirror 1.1, and a way to its U-Boot prompt: the case open and a USB-to-serial (UART) adapter on its console. This is the
  most difficult step; it is covered by [gouda-percha's guide](https://failedattempts.neocities.org/) and LemonadeMirror's
  [Stop at the U-Boot prompt](https://github.com/ikiiftekhar2/lemonademirror/blob/main/docs/06-flash-image.md#1-stop-at-the-u-boot-prompt).
- You don't need to install LemonadeMirror first. The lemon glass VPY image already includes it, and the flasher writes both
  together. You only use LemonadeMirror's guide to reach the U-Boot prompt.
- A USB cable from the mirror's micro-USB port to your computer.
- A Windows, Mac or Linux computer with about 20 GB free for the backup.
- Your Wi-Fi name and password.
- Home Assistant with the **Lemon Glass Panes** integration, **1.0.0 or newer**, from HACS. Older versions don't know about Linux mirrors
  and would offer this mirror the Android app's updates.

## Install

### 1. Get to the U-Boot prompt

Follow the guides above until the serial console shows `u-boot=>`.

### 2. Share the mirror's storage over USB

At the `u-boot=>` prompt, type:

```
ums 0 mmc 2
```

and plug the USB cable into your computer. The mirror's storage now shows up on your computer as a USB disk. If Windows offers to
format a disk, choose **Cancel**.

### 3. Back up and flash

Get `glass-panes-mirror11-flasher.zip` from the newest **lemon glass VPY** release (for example `lemon glass VPY v1.0.1226`) on the
[releases page](https://github.com/git-nimrod/glass-panes/releases).

**On Windows:** right-click the zip, choose **Extract All...**, open the folder it makes, and double-click
**`Flash Glass Panes Mirror 1.1.cmd`**. Windows asks for administrator rights, which writing a whole disk needs. Then it:

- downloads Python from python.org if it is missing (and checks that it is signed by the Python Software Foundation)
- downloads the image and checks it against the release's published checksums
- finds the mirror's storage and checks that it is a Mirror 1.1 before it writes anything
- offers to back up the whole mirror into your Downloads folder. Accept: the backup is the only way back to stock Android.
- asks for your Wi-Fi name and password, a password for the mirror's `mirror` login, and asks you to type **I HAVE A BACKUP**
  before it erases anything

**On a Mac or Linux:** put the two image files from the same release (`glass-panes-mirror11-rootfs.img.xz` and
`glass-panes-mirror11-boot.img`) in the folder you extracted the zip into. Find the mirror's disk with `diskutil list` (Mac) or
`lsblk` (Linux), then back it up and flash it:

```
sudo ./flash-mirror.sh /dev/sdX --backup-to mirror11-emmc-backup.img
sudo ./flash-mirror.sh /dev/sdX
```

(On a Mac, use the `/dev/rdiskN` name; it is faster.)

It only writes two partitions (`boot_b` and `userdata`). The bootloader, Android and the partition table stay as they are.

### 4. Tell U-Boot to start it

The flasher ends by printing two commands. On the serial console, press Ctrl+C to leave USB mode, type them one at a time,
then cut the power and plug it back in.

### 5. First boot

The first boot takes a few minutes. The mirror pulls its Wi-Fi and speaker firmware from its own Android partitions (so the lemon glass VPY image
does not include Lululemon's files), sets itself up and restarts once. Then it shows Lemon Glass Panes and a six-digit code.

## Pair it

1. In Home Assistant, open **Lemon Glass Panes** in the sidebar and press **Add mirror** in the top bar.
2. On the new mirror's card, press **Pair with a code** and type the code and the address the mirror shows (`<address>:8099`).
3. The mirror loads your pane.

After pairing, it works like the Android mirror: you pick panes, set the brightness and use presence, the speaker appears as a
media player, and the Bluetooth proxy, voice and wake word are switches in Home Assistant (all off until you switch them on). Setting
them up: [Voice assistant, wake word and Bluetooth proxy](../voice-and-bluetooth.md).

## Updates

Home Assistant shows an update for the mirror when there is a new kiosk release, and installs it when you press **Install**. The mirror checks that
the update was signed by this project before it installs it, and if a new version fails to start three times it goes back to the
one before. You can also run the install command again at any time.

## What works

| | |
|---|---|
| Panes, brightness, screen on and off, reload | Yes |
| Pairing with a code | Yes |
| Presence from the camera (numbers only, never a picture) | Yes, dim rooms too. Another presence sensor can count as well (**Also use a sensor** on the mirror's page) |
| Swipe between panes | Yes, switched on from Home Assistant (**Gestures** on the mirror's page). See below if swipes go the wrong way |
| Voice timers and follow-up questions | Yes, with voice on |
| Turning the screen, a picture of the screen for Home Assistant | Yes |
| Speaker as a Home Assistant media player | Yes |
| Bluetooth proxy | Yes, switched on from Home Assistant |
| Voice and wake word | Built, still being tried on real mirrors. The wake word needs one extra library: `sudo pip install --break-system-packages pymicro-wakeword` ([setup](../voice-and-bluetooth.md)) |
| Video | The page plays videos itself. Playback is not smooth on this board yet |
| Touch | This board has no touch panel |

**Swipes going the wrong way, or never counting?** The mirror has to know which way its camera's picture is turned. It starts out
the way the Android mirror's is (270). Try the others, one at a time, then restart the agent:

```
sudo glass-panes set gesture_rot 90
sudo systemctl restart gp-agent
```

The values are `0`, `90`, `180` and `270`. If next and previous are only swapped, `sudo glass-panes set gesture_mirror on` flips them.
More about swipes: [Swipe between panes](../swipes.md).

Known issue: on one mirror the first page load after installing took several minutes. If this happens, open an issue with the
output of `journalctl -u gp-kiosk -b --no-pager | tail -80`.

## The bottom button

The Mirror 1.1 has a button at the bottom. A tap, a double tap or a hold (2 seconds) can each switch the screen on or off, or
reload the page. All three do nothing until you choose. Over SSH on the mirror:

```
sudo glass-panes set button_tap screen
```

```
sudo systemctl restart gp-agent
```

The choices are `none`, `screen` and `reload`, for `button_tap`, `button_double` and `button_hold`. To use the button in Home
Assistant automations instead (switch panes, lights, anything), make an automation with a **Webhook** trigger, then run
`sudo glass-panes set button_webhook <webhook id>` and restart the agent. Each press arrives as `{"type": "button", "event": "tap"}`
(or `double`, `hold`).

Never hold the button for 5 seconds or more: that is the board's own power-off.

## Settings you set by hand

Most settings come from Home Assistant. These few are set over SSH on the mirror with `sudo glass-panes set <name> <value>`,
followed by `sudo systemctl restart gp-agent`. A value is never printed back.

| Name | Values | What it does |
|---|---|---|
| `button_tap`, `button_double`, `button_hold` | `none`, `screen`, `reload` | What the bottom button does (above) |
| `button_webhook` | a webhook id | Sends button presses to a Home Assistant automation |
| `presence_webhook` | a webhook id | Sends presence to a Home Assistant automation as well. Not needed: Home Assistant reads presence by itself |
| `alive_webhook` | a webhook id | A "still running" report every minute, with the main diary lines, so an automation can tell a mirror that is off from an empty room |
| `pairing` | `on`, `off` | `on` lets Home Assistant pair the mirror again (see below) |
| `default_brightness` | 0 to 100 | The backlight level the mirror starts with |
| `native_video` | `on`, `off` | Plays videos with mpv above the page instead of in the page. Switch it on only if it is smoother |
| `presence_screen`, `away_brightness` | `on`/`off`, 0 to 100 | Screen follows presence. Usually set from Home Assistant |
| `gesture_rot`, `gesture_mirror` | `0`, `90`, `180`, `270`; `on`/`off` | Which way the camera picture is turned for swipes (above) |
| `key` | text | The mirror's control key. Pairing sets it; change it only if you know you need to |

## If something goes wrong

- **The screen stays black.** LemonadeMirror starts with the light off. `curl -s http://localhost:8099/brightness/80` turns it on.
  If nothing shows at all, open an issue with the output of `journalctl -u gp-kiosk -b --no-pager | tail -50`.
- **The picture is upside down.** `echo GP_TRANSFORM=270 | sudo tee /etc/default/glass-panes-kiosk`, then
  `sudo systemctl restart gp-kiosk`.
- **Presence says "no camera" right after installing.** It looks for the camera again every 30 seconds. If it still says that after
  a few minutes, reboot the mirror once (`sudo reboot`).
- **Presence says "camera error".** Some cameras send their picture in the other byte order. Run `sudo systemctl edit gp-agent`, add
  `[Service]` and `Environment=GP_CAMERA_FORMAT=yuyv422`, save, then `sudo systemctl restart gp-agent`.
- **You need to pair it again.** `sudo glass-panes set pairing on`, then `sudo systemctl restart gp-agent gp-kiosk`.

To check the mirror from your computer, open `http://<mirror address>:8099/status`, and for its log, `http://<mirror address>:8099/log`.
Neither contains passwords or keys, so you can paste them into an issue.

## Already running LemonadeMirror?

You do not need to flash anything. SSH into the mirror and run:

```
sudo apt-get install -y curl && curl -fsSL https://raw.githubusercontent.com/git-nimrod/glass-panes/main/mirror-linux/get.sh | sudo sh
```

It finds the newest Lemon Glass Panes kiosk release on GitHub, checks the download against the release's `SHA256SUMS`, and runs the
installer, which:

- checks it's on a Mirror 1.1 (it stops on anything else)
- installs what it needs from Debian (Chromium in `cage`, `mpv` for the speaker, `ffmpeg` for presence, BlueZ, avahi and a few others)
- adds its own user, `glasspanes`, with no password and no login
- sets up two services, one for the screen and one for the small helper on port 8099 that Home Assistant talks to
- switches off any other `kiosk.service` it finds, and remembers that so uninstalling switches it back on

It doesn't touch the boot setup, the partitions or the Wi-Fi. At the end the mirror shows Lemon Glass Panes and a six-digit code.

<details>
<summary>Install without piping a script into sudo</summary>

To do the same steps by hand, download `glass-panes-kiosk-linux-vX.Y.Z-install.tar.gz` and `SHA256SUMS` from the newest
`kiosk-linux-v...` release on the [releases page](https://github.com/git-nimrod/glass-panes/releases), then on the mirror:

```
sha256sum -c --ignore-missing SHA256SUMS
tar xzf glass-panes-kiosk-linux-v*-install.tar.gz
sudo sh mirror-linux/install.sh
```

LemonadeMirror has no sftp, so if you copy the files over with `scp`, add `-O`.
</details>

## Going back to stock Android

You need the backup from step 3. Get to the `u-boot=>` prompt again, set the stock boot command back and share the storage:

```
setenv bootcmd 'boota mmc2'
saveenv
ums 0 mmc 2
```

Then put the backup back. On Windows, in the flasher folder, open PowerShell and run (with your backup's name):

```powershell
powershell -ExecutionPolicy Bypass -File .\flash-mirror11.ps1 -RestoreFrom "$env:USERPROFILE\Downloads\mirror11-emmc-backup-YYYYMMDD-HHMMSS.img"
```

On a Mac or Linux: `sudo ./flash-mirror.sh /dev/sdX --restore-from mirror11-emmc-backup.img`

It checks the backup file isn't damaged before writing it, and reads it back afterwards. Press Ctrl+C on the console and power
cycle. LemonadeMirror notes that restoring has not been tested end to end yet, so keep the backup.

## Remove only Lemon Glass Panes

```
sudo sh /var/lib/glass-panes/installer/mirror-linux/install.sh --uninstall
```

That leaves LemonadeMirror as it was. It removes the services and the kiosk, and switches the earlier `kiosk.service` back on if
there was one. Your settings stay in
`/etc/glass-panes` and `/var/lib/glass-panes`, so delete those two folders too if you want it to forget the pairing. The Debian
packages it installed stay.

## Source code

The kiosk's source and a description of the helper are in [`mirror-linux/`](../../mirror-linux/README.md). It answers the same control calls
as the Android app ([the control API](../mirror-app/api.md)), so Home Assistant, the builder and the player don't need to know which
mirror you have.
