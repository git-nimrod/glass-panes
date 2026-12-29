# Notes for the EVT A08 board

Reference values and commands for the Gen 2 board the guides were written on, marked `Mirror V1.1 EVT rev A08`.[^lmhw] The Gen 1 counterpart is [Notes for the RevP21 board](../mirror-app/board-revp21.md). The full hardware description is in [The Gen 2 board](https://lemon.glass/docs/mirror/gen2-board/).

## Recognise it

| Check | Value |
|---|---|
| Sticker near the power input | "Contains: FCC ID `VPYLBEE5HY1MW`" (the Murata Wi-Fi and Bluetooth module) |
| Board marking | `Mirror V1.1 EVT rev A08`, model `M1.1-10090080` on one unit |
| Other revision reported | `EVT rev A0B`, one unit, stopped right after the first boot stage over USB. LemonadeMirror's author's unit is also A0B and gets in over the serial console instead (different signed first stage)[^lm4] |

## Board revisions reported

| Revision | Memory chip | Storage | USB start (`PROG1`) | USB disk mode | Flashing | Display | Camera |
|---|---|---|---|---|---|---|---|
| EVT rev A08 | Micron, at U2 (one unit, from a photo) | About 14.6 GiB (the tested unit); other sizes reported on A08. Kingston `EMMC16G` at U4 on one unit | Works | Works | Works | Works | OV5640 works; OV5645 needs [one fix](shell-commands.md#screen-and-camera) |
| EVT rev A0B | Not reported | Kingston, at U4 | Stops after the first boot stage[^lm4] | Not reached | Not tried | Not tried | Not tried |

Check your own board before writing anything: `sudo ./flash-mirror.sh /dev/sdX --check` reads the storage and writes nothing
(flashers after v1.3.1216). Add a row by [reporting](#reports) the board's printed revision, its memory chip and that printout.

## What it is

| Part | Value |
|---|---|
| SoC | NXP i.MX8M Mini: 4 Cortex-A53 cores at about 1.6 GHz, Vivante GC600 GPU |
| Memory | 2 GiB LPDDR4 |
| Storage | About 14.6 GiB eMMC |
| Screen | 1920 x 1080 LVDS panel through an SN65DSI83 bridge, mounted sideways |
| Sound | Two TAS5806 amplifiers, and a microphone |
| Camera | OV5640 on most units; some have an OV5645, which needs [one fix](shell-commands.md#screen-and-camera) |
| Wireless | Broadcom BCM4345 Wi-Fi and Bluetooth, one shared radio |
| Console | UART at **1.8 V**, 115200 8N1. Never connect a 3.3 V or 5 V adapter |

## What works

The status table is on the install page: [What works](install.md#what-works). Video is not smooth on this board yet, and it has no touch panel.

## Buttons and modes

| Control | Behaviour |
|---|---|
| Bottom button, tap, double tap, 2-second hold | Set in Home Assistant from kiosk 0.1.4 |
| Bottom button, 5 seconds or more | The board's own power-off. Avoid it |
| `PROG1` pads bridged at power-on | USB download mode, which loads a bootloader into memory only. Unplug the mirror before bridging or unbridging |
| Serial console | The stock `u-boot=>` prompt |

## The exact commands

1. At the `u-boot=>` prompt, share the storage: `ums 0 mmc 2`.
2. On the computer, back up and flash. The flasher writes only `boot_b` and `userdata`; the bootloader, `boot_a`, Android's `super` partition and the partition table stay as they are.
3. On the console, press Ctrl+C and type the two lines the flasher printed.
4. To start stock Android again later: `setenv bootcmd 'boota mmc2'`, then `saveenv`. See [Going back to stock](install.md#going-back-to-stock-android).

Secure boot (HAB) is on, so a different bootloader cannot be flashed. Neither access route writes the boot partitions.

Every command, with its risk: [Shell commands for the mirror](shell-commands.md).

## Reports

Report a board that reads differently, or a result on A0B, on the [lemon.glass Discord](https://lemon.glass/discord) or in an [issue](https://github.com/git-nimrod/glass-panes/issues/new/choose). Do not post the serial number.

[^lmhw]: ikiiftekhar2, [LemonadeMirror hardware reference](https://github.com/ikiiftekhar2/lemonademirror/blob/main/docs/hardware-reference.md).
[^lm4]: [LemonadeMirror issue #4](https://github.com/ikiiftekhar2/lemonademirror/issues/4).
