## lemon glass VPY v1.0.1226 (for the Mirror 1.1)

This is the first ready-made image for the **Mirror 1.1** (FCC ID `VPYLBEE5HY1MW`, the NXP i.MX8M Mini board), under the **lemon glass** name the mirror community uses for its images. It's the community's [LemonadeMirror](https://github.com/ikiiftekhar2/lemonademirror) Debian Linux with the Lemon Glass Panes kiosk already on it, so a freshly flashed mirror starts straight into Lemon Glass Panes and shows its pairing code.

> [!CAUTION]
> Flashing erases the mirror's Android data (`boot_b` and `userdata`). The flasher offers a full backup of the mirror first: take it and keep it safe, because it's the only way back to stock Lululemon software. Getting the mirror ready to flash means opening the case, and the board is mains powered.

> [!IMPORTANT]
> This image is for the Mirror 1.1 only. The Lululemon Studio mirror (FCC ID `2AOSD-RLSYM1R0`) uses the lemon glass panes 2AO image instead. Check yours with [Which board do I have?](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-app/hardware.md#which-board-do-i-have) You also need the Lemon Glass Panes integration **1.0.0 or newer** in Home Assistant.

### What's in it

- LemonadeMirror's Debian 13 with its kernel and drivers: display, backlight, speakers, microphone, camera, Wi-Fi, Bluetooth and the bottom button.
- The Lemon Glass Panes Linux kiosk 0.1.0: your panes full screen in Chromium, pairing with a code, presence from the camera (numbers only), swipes between panes, the speaker as a media player, the Screen media player, and voice, wake word and Bluetooth proxy (all off until you switch them on). Updates come from Home Assistant, signed by this project.
- The release key, so the mirror only installs kiosk updates signed by this project.

What's never in it: Lululemon's files, Wi-Fi details, passwords, SSH host keys or a pairing. On first boot the mirror copies its Wi-Fi and speaker firmware from its own Android partitions, and the flasher writes your Wi-Fi and the `mirror` login's password into your copy only.

### Install

1. Get the mirror to its U-Boot prompt with its storage shared over USB (`ums 0 mmc 2`). This means opening the case. The guide links to the community's steps for the serial (UART) route.
2. Download `glass-panes-mirror11-flasher.zip` below and extract it.
   - **Windows:** double-click **`Flash Glass Panes Mirror 1.1.cmd`**. It downloads the image, checks it, offers the backup, and asks you to type **I HAVE A BACKUP** before it erases anything.
   - **macOS or Linux:** put `glass-panes-mirror11-rootfs.img.xz` and `glass-panes-mirror11-boot.img` in the extracted folder and run `sudo sh flash-mirror.sh /dev/sdX` (back up first with `--backup-to`).
3. On the serial console, type the two commands the flasher prints, then power the mirror off and on. The first boot takes a few minutes.
4. In Home Assistant: **Lemon Glass Panes > Mirrors > Add mirror**, then type the code and the address the mirror shows.

The full guide, with going back to stock, is [Installing Lemon Glass Panes on a Mirror 1.1](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-linux/install.md) (also on [lemon.glass](https://lemon.glass/guides/#doc/vpy/install)). Already running LemonadeMirror? You don't need this image: one command over SSH adds the kiosk (see the guide).

### Check your download

The flasher checks every file against the `SHA256SUMS` attached below before it writes anything. To check by hand: `sha256sum -c --ignore-missing SHA256SUMS` on Linux, `shasum -a 256` on macOS, or `Get-FileHash` in PowerShell. Never flash a file that doesn't match.

### Known limits

- This image has had little testing on real mirrors so far. Please report how it goes with the "Report your mirror" issue form, and don't post your mirror's serial number.
- The flasher's last step needs the serial console. If you got in through the `PROG1` pads instead, the community's scripts can write the same boot setting; see the [Mirror 1.1 guide](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-linux/install.md).
- Video playback isn't smooth on this board yet, and there's no touch panel.
- Voice and the wake word are built but still in testing.

### Licenses and credit

The image is built on [LemonadeMirror](https://github.com/ikiiftekhar2/lemonademirror) by ikiiftekhar2 (MIT for scripts and docs, GPL-2.0 for the kernel and its patches; `LICENSE-lemonademirror.txt` and `NOTICE.txt` are attached, and the kernel source is in that repository). Debian packages keep their own licences. Getting into this board was worked out by gouda-percha ([Making Lululemonade](https://failedattempts.neocities.org/)), and jmurzy's [mirror1.1](https://github.com/jmurzy/mirror1.1) notes helped with booting, backups, the camera and the kiosk. Thank you, and thanks to the Discord testers who flashed it first.
