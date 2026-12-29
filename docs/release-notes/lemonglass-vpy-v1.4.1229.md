## lemon glass VPY v1.4.1229 (for the Mirror 1.1)

A new image for the **Mirror 1.1** (FCC ID `VPYLBEE5HY1MW`), with bass and kiosk **0.1.8** on it.

Already running an older image? You don't need to flash this. Update the kiosk instead, the steps are in the [kiosk 0.1.8 notes](https://github.com/git-nimrod/glass-panes/releases/tag/kiosk-linux-v0.1.8).

> [!CAUTION]
> Flashing erases the mirror's Android data (`boot_b` and `userdata`). The flasher offers a full backup first: take it, because it's the only way back to stock. Getting the mirror ready to flash means opening the case, and the board is mains powered.

> [!IMPORTANT]
> This image is for the Mirror 1.1 only. The Lululemon Studio mirror (FCC ID `2AOSD-RLSYM1R0`) uses the lemon glass panes 2AO image. Check yours with [Which board do I have?](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-app/hardware.md#which-board-do-i-have) You need the Lemon Glass Panes integration **1.0.0 or newer**.

### What changed since v1.4.1217

- **The woofers play.** Older images only sent sound to the tweeters.
- **Kiosk 0.1.8:** a frozen screen comes back by itself, the screen dims again after a camera error, and status answers faster.

### Install

Download `glass-panes-mirror11-flasher.zip` below and follow [Installing Lemon Glass Panes on a Mirror 1.1](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-linux/install.md). On Windows the flasher downloads this release's files by itself. On macOS or Linux, put `glass-panes-mirror11-rootfs.img.xz` and `glass-panes-mirror11-boot.img` next to `flash-mirror.sh`.

The flasher checks every file against `SHA256SUMS` before it writes anything.

### Testing

The bass fix ran on one Mirror 1.1. The image itself hasn't been flashed on a mirror yet. As always, let me know how it goes on Gen 2.

### Known limits

- Some mirrors can hang on a restart. If yours isn't back after two minutes, unplug it for ten seconds.
- Everything in [v1.0.1226's known limits](https://github.com/git-nimrod/glass-panes/releases/tag/lemonglass-vpy-v1.0.1226) still applies.

### Licenses and credit

Built on [LemonadeMirror](https://github.com/ikiiftekhar2/lemonademirror) by ikiiftekhar2 (MIT for scripts and docs, GPL-2.0 for the kernel; `LICENSE-lemonademirror.txt` and `NOTICE.txt` are attached). Debian packages keep their own licences. Thanks to ril3y for finding the silent woofers, gouda-percha ([Making Lululemonade](https://failedattempts.neocities.org/)) and jmurzy's [mirror1.1](https://github.com/jmurzy/mirror1.1) notes.
