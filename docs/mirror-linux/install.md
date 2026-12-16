# Installing Lemon Glass Panes on a Mirror 1.1 (Linux)

This is for the newer Lululemon Studio mirror, the NXP one. The sticker near the power input says **"Contains: FCC ID
`VPYLBEE5HY1MW`"** and the case is usually marked "Mirror v1.1". If your sticker says `2AOSD-RLSYM1R0` instead, you have the
Qualcomm board: use the [Android guide](../mirror-app/install-android-lululemon-studio.md). To check, see
[Which board do I have?](../mirror-app/hardware.md#which-board-do-i-have) lemon.glass compares the known ways into this board in
[Getting into a Gen 2](https://lemon.glass/guides/#doc/mirror/gen2-access).

Summary: get the mirror to its U-Boot prompt (this means opening the case), run the flasher from Windows, a Mac or Linux to back up
the mirror and write the **lemon glass VPY** image, then pair the mirror in Home Assistant. If the mirror already runs LemonadeMirror, use
[one command over SSH](#already-running-lemonademirror) instead.

Want to keep the mirror's own Android 10 instead? There is an [experimental Android route](../mirror-app/install-android-mirror-1.1.md), not yet tried on a real mirror.

> [!IMPORTANT]
> This has run on only a few mirrors so far. If something goes wrong, report it on
> [lemon.glass Discord](https://discord.gg/ueUDvpYGU) or [open an issue](https://github.com/git-nimrod/glass-panes/issues/new/choose).
> Every step can be undone (see [Going back to stock Android](#going-back-to-stock-android)).

> [!WARNING]
> **Board rev A0B:** one Mirror 1.1 printed "Mirror v 1.1 EVT rev A0B", with a Kingston memory chip, stopped right after the first
> boot stage when started over USB in programming mode ([lemonademirror #4](https://github.com/ikiiftekhar2/lemonademirror/issues/4)).
> The guides were written on rev A08 boards. If yours says A0B, ask on [lemon.glass Discord](https://discord.gg/ueUDvpYGU) first.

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
- **No serial adapter?** k8rgrl's [lulumirror1.1](https://github.com/DungeonMasterZoo/lulumirror1.1) gets in another way, from a Linux
  computer: bridge the two `PROG1` pads, start the mirror over USB, back it up, and set it to come up as a USB disk by itself. See
  [Without a serial console](#without-a-serial-console-the-prog1-route) below.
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

Get `glass-panes-mirror11-flasher.zip` from the newest **lemon glass VPY** release (for example `lemon glass VPY v1.3.1216`) on the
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
does not include Lululemon's files), sets itself up and restarts once. Then it shows Lemon Glass Panes and a six-digit code. If no code ever
shows, see [If something goes wrong](#if-something-goes-wrong).


### Without a serial console: the PROG1 route

k8rgrl's [lulumirror1.1](https://github.com/DungeonMasterZoo/lulumirror1.1) reaches the mirror's storage with no serial adapter.
It runs on a Linux computer, in Docker, and needs the case open to bridge two pads once. Credit for the route goes to k8rgrl,
gouda-percha (the `PROG1` discovery and the RAM-only boot) and jmurzy; read their warnings first.

> [!WARNING]
> Unplug the mirror before you put the bridge on the `PROG1` pads or take it off. A small 0 Ω resistor sits right next to the pads, and
> one owner's wire slid onto it while being removed: that blew the 12 V fuse and the 1.2 V supply that feeds the Ethernet chip and the
> display link, and the board never showed a picture again. A wire held in place (tape or a clip) is safer than a loose part. Keep the
> USB cable free of strain too: another owner's micro-USB connector came off the board with its pads when the mirror was moved.

1. Follow lulumirror1.1's steps up to and including **Test persistent USB boot**: download mode through the `PROG1` pads, expose the
   storage, **back up**, and the persistent USB boot. After that the mirror shows up as a USB disk every time it is powered on, with
   no pads.
2. Instead of lulumirror1.1's **Flash** and **Boot Linux** steps, run this project's flasher with `--set-boot`:
   ```
   sh flash-mirror.sh /dev/sdX --set-boot
   ```
   (`/dev/sdX` is the mirror's disk; lulumirror1.1 prints it as "Your disk path is ..."). It writes the lemon glass VPY image as in
   step 3, then sets the mirror's start command on its storage itself, the job `setenv bootcmd` and `saveenv` do on a serial console.
   It changes only that one setting, and refuses to touch it when it can't find the mirror's saved settings where this board keeps
   them.
3. Disconnect the USB cable, cut power and plug it back in. Then pair it as in step 5.

To set only the start command again later (the image is already flashed), run `sh flash-mirror.sh /dev/sdX --set-boot` with no image
files next to it. This route is new and has not been tried on a mirror by the project yet.

## Pair it

1. In Home Assistant, open **Lemon Glass Panes** in the sidebar and press **Add mirror** in the top bar.
2. On the new mirror's card, press **Pair with a code** and type the code and the address the mirror shows (`<address>:8099`).
3. The mirror loads your pane.

After pairing, it works like the Android mirror: you pick panes, set the brightness and use presence, the speaker appears as a
media player, and the Bluetooth proxy, voice and wake word are switches in Home Assistant (all off until you switch them on). Setting
them up: [Voice assistant, wake word and Bluetooth proxy](../voice-and-bluetooth.md).

Everything the mirror can do from Home Assistant once it is paired, button and Apple Home included, is on one page:
[What your Mirror 1.1 can already do](what-it-can-do.md).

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
| Voice and wake word | Built, still being tried on real mirrors. The wake word needs one extra library: `sudo apt install -y python3-pip`, then `sudo pip install --break-system-packages pymicro-wakeword` ([setup](../voice-and-bluetooth.md)) |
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

The Mirror 1.1 has a button at the bottom. A tap, a double tap or a hold (2 seconds) can each show the next pane or the one
before, switch the screen on or off, or reload the page. All three do nothing until you choose.

Choose in Home Assistant: **Settings > Devices & services > Lemon Glass Panes**, open your mirror's device, and under
**Configuration** set **Button tap**, **Button double press** and **Button hold** to **Next pane**, **Previous pane**,
**Screen on or off**, **Reload the page** or **Nothing**. Next and previous step through the same panes as swipes (the list under
Gestures on the mirror's page, or every pane when none are picked).

Every press also fires the mirror's **Gesture** event entity, as `button_tap`, `button_double` or `button_hold`, whatever the
button is set to do. Use it as an automation trigger for anything else (lights, music, a scene): add a trigger, pick **Entity >
State**, choose the Gesture entity, then add a condition on its **Event type** attribute. No webhook needed.

Both need the Linux kiosk 0.1.4 and Lemon Glass Panes 1.3.0. On an older kiosk the three selects show as
unavailable. Over SSH works too, for example `sudo glass-panes set button_tap next` and then `sudo systemctl restart gp-agent`.

Never hold the button for 5 seconds or more: that is the board's own power-off.

## Settings you set by hand

Most settings come from Home Assistant. These few are set over SSH on the mirror with `sudo glass-panes set <name> <value>`,
followed by `sudo systemctl restart gp-agent`. A value is never printed back.

| Name | Values | What it does |
|---|---|---|
| `button_tap`, `button_double`, `button_hold` | `none`, `screen`, `reload`, `next`, `back` | What the bottom button does (above; also on the mirror's device page) |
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
- **The camera never starts** (no `/dev/video10`). Some Mirror 1.1 units have an OV5645 camera instead of the OV5640 the image expects.
  `sudo sh /var/lib/glass-panes/installer/mirror-linux/tools/fix-ov5645-camera.sh --check` says which one you have. If it says OV5645, run it again without
  `--check` and reboot. It keeps every original file (`--undo` puts them back) and leaves an OV5640 alone. Run it again after reflashing.
  `--check` changes nothing and works on a mirror that is already fixed (kiosk 0.1.6). Worked out by tonyvan222 ([#46](https://github.com/git-nimrod/glass-panes/issues/46)); the fix itself is tested on one mirror so far.
- **After the first boot there is no code and the mirror never shows up on the network** (images up to v1.3.1215). The first-boot setup
  stopped before it set up Wi-Fi. Share the mirror's storage over USB again (step 2) and open `mirror-firstboot.log` on the **MIRRORBOOT** drive.
  `amp tables not found in boot_a` means this mirror's speaker tuning differs from the unit the image was made on, and the image can't
  finish on it ([lemonademirror #3](https://github.com/ikiiftekhar2/lemonademirror/issues/3)). Flash v1.3.1216 or newer, which
  finishes anyway.
- **Wi-Fi is spotty, or Bluetooth devices drop, while Bluetooth is busy.** Wi-Fi and Bluetooth share one radio and get in each
  other's way on 2.4 GHz. Put the mirror on a 5 GHz network.
- **You need to pair it again** (Home Assistant was lost or reinstalled, or the mirror moves to another one). `sudo glass-panes set pairing on`,
  then `sudo systemctl restart gp-agent gp-kiosk`. The mirror shows a code: **Add mirror > Pair with a code**. Before kiosk 0.1.4 the screen
  keeps the old page: read the code on the mirror with `curl -s http://127.0.0.1:8099/setup/state` instead.

- **You want a way back in over Wi-Fi if Linux stops booting.** tonyvan222's [RAM recovery](../../mirror-linux/recovery/README.md) adds a small
  recovery system on its own partition that joins Wi-Fi and opens SSH, so you can reflash without opening the case. It's experimental: keep
  your eMMC backup and the PROG1 route ready.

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
