# Lululemon Studio mirror: hardware notes

Lemon Glass Panes is built for the **Lululemon Studio mirror** ("Model One", formerly Mirror.co). The Mirror Kiosk app runs on a mirror that already has the replacement Android 6.0.1 from [part 1](install-android-lululemon-studio.md).

Each tested board revision also has its own page with what works and the exact commands: [RevP21](board-revp21.md). For the list of boards and firmware versions people have tried, see [Which mirrors work](../compatibility.md#which-mirrors-work).

## What it was built and tested on

| | |
|---|---|
| Mirror | Lululemon Studio "Model One", rotated to portrait |
| Board | `MIR63A0-00-P1`, sticker reads `PCA#500240 RevP21` |
| Stock software | 1.25.0 |
| Chipset | Qualcomm MSM8916 |
| Memory | about 950 MB of RAM |
| Android | 6.0.1 (API 23), 64-bit ARM |
| Screen | 1080 x 1920 portrait (the panel is landscape-native and rotated) |
| LCD panel | A 40-inch 1920 x 1080 panel. Reported models: LM40SAMFHD700AG25WV, Samsung LTI400HN01 and BOE DV430FHM-NN5. It only matters if you replace the board. |
| Connection | micro-USB for `adb`. `adb` over Wi-Fi was not usable on this unit |

The project has not tested other boards or firmware versions. To report one, use the issue form ([Report your mirror](https://github.com/git-nimrod/glass-panes/issues/new/choose)).

## Which board do I have?

**Check the back of the mirror before you open anything.** A regulatory sticker near the power input (where the power cable plugs in) shows an FCC ID. It tells the generations apart without opening the case, so check it **before you buy a mirror**:

- **FCC ID `2AOSD-RLSYM1R0`:** the generation the lemon glass panes 2AO image (Android) is built and tested on.
- **Sticker instead says "Contains: FCC ID `VPYLBEE5HY1MW`"** (note the word "Contains"): a different generation with an NXP-based main processor. The lemon glass panes 2AO image does not work on it. It runs the lemon glass VPY image (Linux) instead: see [Installing Lemon Glass Panes on a Mirror 1.1](../mirror-linux/install.md).
- **For community projects for the newer board, see [Other boards and write-ups](../compatibility.md#other-boards-and-write-ups).**
- **Anything else:** stop, and [report what yours says](https://github.com/git-nimrod/glass-panes/issues/new/choose) before buying or flashing.

lemon.glass has the fuller version with photos and sources: [Identify a Mirror](https://lemon.glass/docs/mirror/identify/) and [Teardown and hardware](https://lemon.glass/docs/mirror/hardware/).

With the case open, a second sticker confirms the board: on the main board, near the micro-USB and Ethernet end, reading `MIR63A0-00-P1` followed by a revision (`RevP21`). The "FW AD V1.01" sticker is **not** the board id. The stock software version is in the mirror's original settings (for example `1.25.0`). You can also read it without opening anything, in the lululemon Studio phone app: **Settings > tap the Mirror card > advanced settings > Software Version** ("Mirror OS version 1.27.0"). The "Version" at the bottom of the phone app's Settings page is the *phone app's* own version, not the mirror's, and sellers sometimes confuse the two. A few reports suggest stock `1.x` versions are the Qualcomm board and `5.x` the NXP board.

## What the bootloader reports

On the tested unit, `fastboot getvar <name>` returned these. Run the same on your mirror and compare **before you flash**. `getvar all` prints nothing on this bootloader, so ask for one value at a time.

| Value | Tested unit |
|---|---|
| `product` | MSM8916 |
| `secure` | yes |
| Unlocked / tampered | `false` / `false` (the bootloader is locked). `fastboot getvar unlocked` may print an **empty** value instead of `false`; that is the same thing. `fastboot oem device-info` shows both |
| `max-download-size` | 256 MiB |
| `partition-size:system` | 1,288,491,008 bytes |
| `partition-size:userdata` | 5,583,458,304 bytes |

The ready-made images were made for these sizes. If your mirror reports a different `partition-size:userdata` or `partition-size:system`, **stop and open an issue** before you flash. fastboot may print the numbers in hex.

The locked bootloader refuses reads (no backups, no partition dumps). That is why you cannot make your own backup of the original software. Going back to it is possible by messaging the maintainer privately on the [lemon.glass Discord](https://lemon.glass/discord): see [Going back to stock](https://lemon.glass/docs/mirror/back-to-stock/).

> [!WARNING]
> **Don't root it, and never run `fastboot flash boot`.** The locked bootloader still lets you write `boot`, but it only starts Lululemon's own signed one, and nobody has a copy to put back. Owners have bricked mirrors this way (with lk2nd or an AOSP `boot.img`). If you root or flash `boot` and hit problems, **there's no known fix**: the mirror is likely done for good. `fastboot boot <file>` is the safe way to try an image (it writes nothing), but the locked bootloader refuses unsigned ones, so it isn't a way in either. If you have root anyway, back up `boot` before you touch it.

## Mainline Linux on this board

Not possible today. zarif98 mapped this board's parts from a running mirror without root ([#58](https://github.com/git-nimrod/glass-panes/issues/58)): it is close to Inforce's IFC6309 and the DragonBoard 410c, and the display bridge (Toshiba TC358775, DSI to LVDS), OV5640 camera, Wi-Fi and Bluetooth, audio codec, LAN7500 Ethernet and ADXL34x accelerometer all have mainline drivers. The blocker is the boot chain: the bootloader refuses unsigned images over `fastboot boot` (lk2nd included), and writing one to `boot` bricks the mirror (see the warning above). The board's GPIO and LVDS details are also only in the stock device tree.

## Order of operations

1. [Part 1: install Android](install-android-lululemon-studio.md). This is the risky step, and it removes the lululemon software.
2. Check that `adb devices` lists the mirror.
3. [Part 2: install the Lemon Glass Panes app](install-app-lululemon-studio.md).
