# Install lemon glass VPY from Linux or macOS

> [!CAUTION]
> Flashing erases part of the mirror's storage. Take the backup in [step 3](#3-back-up): it is the only way back to stock Android.

> [!WARNING]
> Getting the mirror ready to flash means opening the case, and the board is mains powered. Unplug the mirror before opening it.

This runbook flashes the lemon glass VPY image to a Gen 2 Mirror with `flash-mirror.sh` on Linux or macOS.[^gpinst] The Windows flasher is in [Install lemon glass VPY from Windows](install.md). Board check, prerequisites, pairing and troubleshooting are the same on every computer and live on that page.

| At a glance | Detail |
|---|---|
| What it does | Backs up the mirror's storage, writes the image, and sets the mirror to start it |
| Who it is for | Gen 2 owners (FCC ID `VPYLBEE5HY1MW`) with a Linux or macOS computer |
| What is needed | Everything in [Prerequisites](install.md#what-you-need), and about 20 GB free for the backup |

## 1. Confirm the board

Do the checks in [Confirm the board](../mirror-app/hardware.md#which-board-do-i-have) first. A board marked "EVT rev A0B" needs a question on the Discord before anything is written.

## 2. Share the mirror's storage over USB

Follow [step 1 of the Windows guide](install.md#2-share-the-mirrors-storage-over-usb): at the `u-boot=>` prompt, `ums 0 mmc 2`, then connect the micro-USB cable.

Find the mirror's disk:

| Computer | Command | Name to use |
|---|---|---|
| Linux | `lsblk` | `/dev/sdX` |
| macOS | `diskutil list` | `/dev/rdiskN` (faster than `/dev/diskN`) |

Expected result: a disk of about 16 GB that was not there before.

> [!WARNING]
> Check the disk name twice. The flasher checks that the disk is a Mirror 1.1 before it writes, but a wrong name is still the main risk in this guide.

## 3. Back up

Download `glass-panes-mirror11-flasher.zip`, `glass-panes-mirror11-rootfs.img.xz` and `glass-panes-mirror11-boot.img` from the newest lemon glass VPY release on the [releases page](https://github.com/git-nimrod/glass-panes/releases). Extract the zip and put the two image files in the extracted folder. Checksums are on [Image releases and checksums](https://lemon.glass/docs/images/).

```
sudo ./flash-mirror.sh /dev/sdX --backup-to mirror11-emmc-backup.img
```

Expected result: a backup file of the whole eMMC. Keep it; [Going back to stock](install.md#going-back-to-stock-android) needs it.

## 4. Flash

```
sudo ./flash-mirror.sh /dev/sdX
```

The flasher writes only two partitions, `boot_b` and `userdata`. The bootloader, Android and the partition table stay as they are.

Expected result: a completed write, and two lines printed for the mirror's bootloader.

## 5. Tell the mirror to start it

On the serial console, press Ctrl+C to leave USB mode, type the two lines the flasher printed one at a time, then cut the power and plug it back in.

### Without a serial console

k8rgrl's [lulumirror1.1](https://github.com/DungeonMasterZoo/lulumirror1.1) reaches the storage through the `PROG1` pads, in Docker, from Linux or Windows. A Mac is untested: see its [macOS](https://github.com/DungeonMasterZoo/lulumirror1.1/blob/main/docs/macos.md) page. Read the `PROG1` warning in [step 1 of the Windows guide](install.md#2-share-the-mirrors-storage-over-usb) first.

1. Follow lulumirror1.1's steps up to and including **Test persistent USB boot**, including its backup.
2. Instead of its **Flash** and **Boot Linux** steps, run:

   ```
   sh flash-mirror.sh /dev/sdX --set-boot
   ```

   This writes the image as in step 4, then sets the mirror's start command on its storage. It changes only that one setting and refuses when it cannot find the mirror's saved settings.
3. Disconnect the USB cable, cut power and plug it back in.

This route is new and has not been tried on a mirror by the project yet.[^gpinst]

## 6. First boot and pairing

Continue with [First boot](install.md#5-first-boot) and [Pair it](install.md#pair-it).

## Rollback

| Situation | Action |
|---|---|
| The write was interrupted | Share the storage again (step 2) and rerun step 4 |
| Return to stock Android | Restore the backup from step 3. See [Going back to stock](install.md#going-back-to-stock-android) |

## Next

[Update the kiosk](update-kiosk.md), [Shell commands for the mirror](shell-commands.md), [Sound on the mirror's speakers](audio.md).

[^gpinst]: git-nimrod, [Installing Lemon Glass Panes on a Mirror 1.1](install.md).
