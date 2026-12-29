# Board pages: every Qualcomm board revision reported so far

One section per board revision of the Lululemon Studio mirror's Qualcomm board (FCC ID `2AOSD-RLSYM1R0`): what its bootloader reported, which stock software it had, what was flashed and what worked. The revision is on the main board's sticker, for example `MIR63A0-00-P1 PCA#500240 RevP18`. The summary table is [Which mirrors work](../compatibility.md#which-mirrors-work). The tested unit, a RevP21, has its own full page: [Board page: RevP21](board-revp21.md).

A Mirror 1.1 (a sticker reading "Contains: FCC ID `VPYLBEE5HY1MW`") is a different board. Nothing on this page applies to it: see [Installing Lemon Glass Panes on a Mirror 1.1](../mirror-linux/install.md).

## What every revision so far has in common

Every report so far, from RevP18 to RevP21, gave the **same bootloader values**, and these are the ones the images are made for:

| `fastboot getvar` | Value | The same in decimal |
|---|---|---|
| `product` | `MSM8916` | |
| `secure` | `yes` (locked bootloader) | |
| `max-download-size` | `0x10000000` | 256 MiB |
| `partition-size:system` | `0x4cccd000` | 1,288,491,008 bytes |
| `partition-size:userdata` | `0x14cccd000` | 5,583,458,304 bytes |

`fastboot getvar unlocked` printed an empty value on every board that reported it. `getvar all` prints nothing: ask for each value on its own.

**The exact commands are the same on every revision:** check the board, then install with the installer. They are on the [RevP21 page](board-revp21.md#the-exact-commands), with every step explained in [part 1: install Android](install-android-lululemon-studio.md). Run the checks first:

```bash
fastboot getvar product
fastboot getvar secure
fastboot getvar partition-size:system
fastboot getvar partition-size:userdata
```

If any of them differs from the table above, **stop and open an issue** with the **Report your mirror** form on [GitHub Issues](https://github.com/git-nimrod/glass-panes/issues/new/choose) before you flash.

**The stock software version seems to matter more than the revision.** Flashing replaces `system` and `userdata` and keeps the mirror's own kernel, so the kernel the mirror had before decides whether the images' Wi-Fi driver loads. After flashing, `adb shell uname -r` shows it. The 1.27.0 kernel is `3.10.49-perf-gf46dad5260f`. Another unit reports `3.10.49-perf-g55aa5800a09` (built June 2021, stock version not known) ([#58](https://github.com/git-nimrod/glass-panes/issues/58)).

## RevP21

The tested unit (stock 1.25.0). Its own page: [Board page: RevP21](board-revp21.md).

Also reported by another owner on stock **1.27.0** ([#5](https://github.com/git-nimrod/glass-panes/issues/5)): flashed from macOS with Homebrew's `android-platform-tools`, no driver step, `system` in 77 s and `userdata` in 12 s. Everything worked, presence included. That unit had no touch input at all, so its owner set **Screen lock** to **None** and picked **Mirror Kiosk > Always** as the home app over `scrcpy` before closing the case (with the older `mirror-android` images; today's installer hides Android's stock launcher for you).

A third one, also stock **1.27.0** ([#59](https://github.com/git-nimrod/glass-panes/issues/59)): the lemon glass panes 2AO image flashed by hand from Arch Linux on an ARM laptop. Everything tried worked, presence included; voice and audio were not tried. `fastboot` needed no `sudo` or `udev` rule there. On ARM Linux, install `android-tools` from your distribution: Google's own Linux download is for x86-64. Its network has no internet; the settings that took are in [Troubleshooting](../troubleshooting.md).

## RevP20

| Stock software | What was flashed | Result | Report |
|---|---|---|---|
| 1.16.0 (stock kernel `3.10.49-perf-gcc18d327301`) | The ready-made `mirror-android-1` images, from macOS | Works: the app with its own page and presence (app 0.12.0) | [#6](https://github.com/git-nimrod/glass-panes/issues/6) |
| 1.20.0 | An image its owner built from the RevP21 profile | Boots, Wi-Fi, camera and speakers work. The project's images were not tried | Another owner, Nov 2026 |

Notes from the 1.16.0 report:
- The images' Wi-Fi driver loaded on the 1.16.0 kernel (driver `ok` in 8 seconds).
- In portrait, with Android's default swipe lock, the screen woke itself right after going to sleep. Setting **Screen lock** to **None** stopped it.
- `mirror-android-1` left a faint glow when the screen was off. Today's image turns the panel fully off.

## RevP19

| Stock software | What was flashed | Result | Report |
|---|---|---|---|
| 1.27.0 | The ready-made images, from Windows 11 | Works (app 0.10.7) | [#3](https://github.com/git-nimrod/glass-panes/issues/3) |

Notes from the report:
- Windows saw fastboot as `USB\VID_18D1&PID_D00D` and needed the Google USB driver (r13, **Have Disk**). [Part 1, step 2](install-android-lululemon-studio.md#2-get-windows-to-see-fastboot) covers it.
- Kernel after flashing: `3.10.49-perf-gf46dad5260f`. Wi-Fi came up about 2.5 minutes after a cold boot.
- `ADB_VENDOR_KEYS` did not get the project key accepted. The installer puts your own key on the mirror, so this only matters when you install by hand: then follow [Install by hand](install-android-lululemon-studio.md#install-by-hand).

## RevP18

| Stock software | What was flashed | Result | Report |
|---|---|---|---|
| 1.27.0 | The ready-made `mirror-android-2` images, from macOS | Works, presence, microphone and speaker included (app 0.12.0) | [#11](https://github.com/git-nimrod/glass-panes/issues/11) |
| 1.21.0 (stock kernel `-perf-ga517f00fb8b`) | Rebuilt by its owner with another community project's tools (stock kernel kept; Wi-Fi worked once its driver was rebuilt for that kernel) | The project's images were not tried. RevP18 units have behaved differently from one owner to the next: if Wi-Fi or anything else fails, [open an issue](https://github.com/git-nimrod/glass-panes/issues) or ask on the lemon.glass Discord | [report](https://github.com/GlassworksHQ/glassworks/discussions/1807) |
| 1.14.2 | Reported to behave differently: it needed kernel module changes | Not tested by the project | Other owners |

Notes from the 1.27.0 report:
- The bootloader also reported `version: 0.5`, `variant: SBC eMMC` and `partition-type:system` / `partition-type:userdata` `ext4`.
- `adb shell svc wifi enable` printed "Killed" and Wi-Fi stayed off. Turning Wi-Fi on in Android's Settings worked (about 30 seconds). Today's installer can add your Wi-Fi network for you.
- The kernel after flashing was the 1.27.0 one, the same as the RevP19 report. That is why the board revision alone does not decide what works.

## RevP11

| Stock software | What was flashed | Result | Report |
|---|---|---|---|
| not reported | The lemon glass panes 2AO image with the installer, no problems during the install | Pairs and runs (app 1.2.2) | Another owner, Dec 2026 |
| 1.27.0 | Not said | The app shows a pane. Presence was not working yet | [#55](https://github.com/git-nimrod/glass-panes/issues/55) |

No bootloader values were reported for either one. If you have a RevP11, please report the `fastboot getvar` lines above.

## Add your board

Use the **Report your mirror** form on [GitHub Issues](https://github.com/git-nimrod/glass-panes/issues/new/choose). It asks for the revision, the stock software version and the four `fastboot getvar` lines above. Please don't post serial numbers, Wi-Fi details, tokens or webhook addresses.
