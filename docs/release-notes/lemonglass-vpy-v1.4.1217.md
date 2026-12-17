## lemon glass VPY v1.4.1217 (for the Mirror 1.1)

A fresh image for the **Mirror 1.1** (FCC ID `VPYLBEE5HY1MW`), LemonadeMirror's Debian with the Lemon Glass Panes Linux kiosk **0.1.7** and its network watchdog already on it. If your mirror already runs an older image, you don't need to flash this: the kiosk updates itself from Home Assistant, and running the one-line install again adds the watchdog. Flash it on a new mirror.

> [!CAUTION]
> Flashing erases the mirror's Android data (`boot_b` and `userdata`). The flasher offers a full backup first: take it, because it's the only way back to stock. Getting the mirror ready to flash means opening the case, and the board is mains powered.

> [!IMPORTANT]
> This image is for the Mirror 1.1 only. The Lululemon Studio mirror (FCC ID `2AOSD-RLSYM1R0`) uses the lemon glass panes 2AO image. Check yours with [Which board do I have?](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-app/hardware.md#which-board-do-i-have) You need the Lemon Glass Panes integration **1.0.0 or newer**, and 1.4.0 for the newest kiosk features.

### What changed since v1.3.1216

- **Linux kiosk 0.1.7:** live updates to Home Assistant instead of polling, the bottom button follows the Pane order, the walk-up fade, tighter access rules and CPU/GPU in Diagnostics. Details in the [kiosk 0.1.7 notes](https://github.com/git-nimrod/glass-panes/releases/tag/kiosk-linux-v0.1.7).
- **Network watchdog** (`gp-netwatch`, root): notices a dropped connection and brings it back. Restarting the board when the network stays down is off unless you set `REBOOT_AFTER_MIN` in `/etc/default/glass-panes-netwatch`.
- **The flasher can check a board before writing** (`--check`), and a storage size outside the usual range no longer refuses a board by itself. See [Board revisions](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-linux/board-a08.md).

Still never in the image: Lululemon's files, Wi-Fi details, passwords, SSH host keys or a pairing.

### Install

Same steps as before: download `glass-panes-mirror11-flasher.zip` below and follow [Installing Lemon Glass Panes on a Mirror 1.1](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-linux/install.md). On Windows the flasher downloads this release's files by itself. On macOS or Linux, put `glass-panes-mirror11-rootfs.img.xz` and `glass-panes-mirror11-boot.img` next to `flash-mirror.sh`.

### Check your download

The flasher checks every file against the `SHA256SUMS` attached below before it writes anything. By hand: `sha256sum -c --ignore-missing SHA256SUMS` on Linux, `shasum -a 256` on macOS, or `Get-FileHash` in PowerShell.

### Known limits

- **This image hasn't been flashed on a Mirror 1.1 yet.** It's built the same way as v1.3.1216, with the newer kiosk on it.
- Everything in [v1.0.1226's known limits](https://github.com/git-nimrod/glass-panes/releases/tag/lemonglass-vpy-v1.0.1226) still applies.

### Licenses and credit

Built on [LemonadeMirror](https://github.com/ikiiftekhar2/lemonademirror) by ikiiftekhar2 (MIT for scripts and docs, GPL-2.0 for the kernel; `LICENSE-lemonademirror.txt` and `NOTICE.txt` are attached). Debian packages keep their own licences. Thanks to gouda-percha ([Making Lululemonade](https://failedattempts.neocities.org/)) and jmurzy's [mirror1.1](https://github.com/jmurzy/mirror1.1) notes.
