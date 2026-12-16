#!/bin/bash
# Reboot once into the RAM recovery on p13 (SSH on port 2222).
# The new bootcmd puts the original bootcmd back and saves it before it loads the recovery, so the
# reboot after that, or any power cut, returns to normal Linux.
set -euo pipefail

BASE="$(cd "$(dirname "$0")" && pwd)"
FWCONF="$BASE/fw_env.config"
RECDEV=/dev/mmcblk2p13
ORIG='mmc dev 2; fatload mmc 2:4 0x40800000 /boot.scr; source 0x40800000'
# U-Boot partition numbers are hex: p13 is 2:d.
ONESHOT="setenv bootcmd \"$ORIG\"; if saveenv; then mmc dev 2; if fatload mmc 2:d 0x40800000 /boot-recovery.scr; then source 0x40800000; fi; fi; run bootcmd"

die() { echo "STOPPED: $*"; exit 1; }

[ "$(id -u)" = 0 ] || die "run as root: sudo $0"
CUR="$(fw_printenv -c "$FWCONF" bootcmd | sed "s/^bootcmd=//")" || die "can't read the U-Boot environment"
[ "$CUR" = "$ORIG" ] || die "bootcmd is not the expected one, so nothing was changed. It is: $CUR"

MNT="$(mktemp -d)"
mount -o ro -t vfat "$RECDEV" "$MNT" || { rmdir "$MNT"; die "can't mount $RECDEV: run make-partitions.sh and install.sh first"; }
OK=1
for f in recovery.img boot-recovery.scr Image imx8mm-mirror.dtb; do
    [ -f "$MNT/$f" ] || { echo "missing /$f on $RECDEV"; OK=0; }
done
umount "$MNT"; rmdir "$MNT"
[ "$OK" = 1 ] || die "run build.sh and install.sh first"

IP="$(ip -4 -o addr show wlan0 2>/dev/null | awk '{print $4}' | cut -d/ -f1 | head -1)"

fw_setenv -c "$FWCONF" bootcmd "$ONESHOT"
[ "$(fw_printenv -c "$FWCONF" bootcmd | sed "s/^bootcmd=//")" = "$ONESHOT" ] || die "the one-shot bootcmd didn't read back. Check it with fw_printenv before rebooting."
sync

echo "Rebooting into recovery. In about 2 minutes:"
echo "  ssh -i <your recovery key> -p 2222 root@${IP:-<mirror IP>}"
echo "Leave recovery with: busybox reboot -f"
reboot
