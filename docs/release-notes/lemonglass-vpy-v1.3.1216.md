## lemon glass VPY v1.3.1216 (for the Mirror 1.1)

A fresh image for the **Mirror 1.1** (FCC ID `VPYLBEE5HY1MW`), LemonadeMirror's Debian with the Lemon Glass Panes Linux kiosk **0.1.5** already on it. If your mirror already runs an older image, you don't need to flash this: the kiosk updates itself from Home Assistant. Flash it on a new mirror. If v1.3.1215 never brought your mirror onto the network after the first boot, this one fixes that.

> [!CAUTION]
> Flashing erases the mirror's Android data (`boot_b` and `userdata`). The flasher offers a full backup first: take it, because it's the only way back to stock. Getting the mirror ready to flash means opening the case, and the board is mains powered.

> [!IMPORTANT]
> This image is for the Mirror 1.1 only. The Lululemon Studio mirror (FCC ID `2AOSD-RLSYM1R0`) uses the lemon glass panes 2AO image. Check yours with [Which board do I have?](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-app/hardware.md#which-board-do-i-have) You need the Lemon Glass Panes integration **1.0.0 or newer**, and 1.3.1 for the newest kiosk features.

### What changed since v1.3.1215

- **First boot finishes on every mirror** ([lemonademirror #3](https://github.com/ikiiftekhar2/lemonademirror/issues/3)). The first-boot setup copies each speaker amp's tuning table from the mirror's own Android partition, and it only knew the tables of one mirror. On a mirror with different tuning it stopped before setting up Wi-Fi and SSH, so the mirror never appeared on the network. Now it sets everything else up and logs which table it didn't recognise. An amp whose table wasn't recognised should stay silent rather than play with another mirror's tuning. If yours does, post the `mirror-firstboot` line from `journalctl -b -u mirror-firstboot` in an issue so its tables can be added.

### What changed since v1.0.1226 (in v1.3.1215)

- **`/var` belongs to root again** ([#48](https://github.com/git-nimrod/glass-panes/issues/48)). In v1.0.1226, `/var` and other system folders were owned by user 1001, which can trip up systemd and package scripts.
- **Logs survive a reboot** ([#48](https://github.com/git-nimrod/glass-panes/issues/48)). The system journal is kept on the mirror, capped at 50 MB, so a reboot that hangs leaves something to read.
- **Finds Home Assistant again after its address changes.** If a router restart gives Home Assistant a new IP, the mirror says **Can't reach Home Assistant at …** and Home Assistant 1.3.1 sends it the new address. **Pair again…** in Home Assistant can also bring the pairing code back, no SSH needed. Details in the [kiosk 0.1.5 notes](https://github.com/git-nimrod/glass-panes/releases/tag/kiosk-linux-v0.1.5).
- **Linux kiosk 0.1.4 features** (the last image had 0.1.0): bottom button actions, the Music Assistant player, screen orientation and wide panes, the wake chime, gesture setup, a start-up screen, one wake word per conversation, pairing again after Home Assistant was lost, and local HTTPS. Details in the [kiosk 0.1.4 notes](https://github.com/git-nimrod/glass-panes/releases/tag/kiosk-linux-v0.1.4).

Still never in the image: Lululemon's files, Wi-Fi details, passwords, SSH host keys or a pairing.

### Install

Same steps as before: download `glass-panes-mirror11-flasher.zip` below and follow [Installing Lemon Glass Panes on a Mirror 1.1](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-linux/install.md). On Windows the flasher downloads this release's files by itself. On macOS or Linux, put `glass-panes-mirror11-rootfs.img.xz` and `glass-panes-mirror11-boot.img` next to `flash-mirror.sh`.

### Check your download

The flasher checks every file against the `SHA256SUMS` attached below before it writes anything. By hand: `sha256sum -c --ignore-missing SHA256SUMS` on Linux, `shasum -a 256` on macOS, or `Get-FileHash` in PowerShell.

### Known limits

- Everything in [v1.0.1226's known limits](https://github.com/git-nimrod/glass-panes/releases/tag/lemonglass-vpy-v1.0.1226) still applies.

### Licenses and credit

Built on [LemonadeMirror](https://github.com/ikiiftekhar2/lemonademirror) by ikiiftekhar2 (MIT for scripts and docs, GPL-2.0 for the kernel; `LICENSE-lemonademirror.txt` and `NOTICE.txt` are attached). Debian packages keep their own licences. Thanks to gouda-percha ([Making Lululemonade](https://failedattempts.neocities.org/)), jmurzy's [mirror1.1](https://github.com/jmurzy/mirror1.1) notes, and tonyvan222 for reporting #48.
