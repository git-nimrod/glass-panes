#!/bin/bash
# Put the built recovery on p13 (lgrecovery): its own copy of the running kernel and device tree from
# the boot partition, the initramfs and the boot script. Because p13 keeps its own kernel, later kernel
# updates or image flashes on the boot partition don't break the recovery.
# Never changes the boot partition, boot.scr or the U-Boot environment.
#   sudo ./install.sh            install or update
#   sudo ./install.sh --remove   empty p13 (the partitions themselves stay)
set -euo pipefail

BASE="$(cd "$(dirname "$0")" && pwd)"
FWCONF="$BASE/fw_env.config"
BOOTDEV=/dev/mmcblk2p4
RECDEV=/dev/mmcblk2p13
ORIG='mmc dev 2; fatload mmc 2:4 0x40800000 /boot.scr; source 0x40800000'
BMNT=""; RMNT=""

die() { echo "STOPPED: $*"; exit 1; }
cleanup() {
    sync
    for m in "$BMNT" "$RMNT"; do
        [ -n "$m" ] && { umount "$m" 2>/dev/null || true; rmdir "$m" 2>/dev/null || true; }
    done
}
trap cleanup EXIT

[ "$(id -u)" = 0 ] || die "run as root: sudo $0"
grep -qai 'mirror' /proc/device-tree/model 2>/dev/null || die "this doesn't look like a Lululemon Mirror 1.1"
[ -b "$RECDEV" ] && [ "$(blkid -s PARTLABEL -o value $RECDEV)" = lgrecovery ] || die "no lgrecovery partition: run make-partitions.sh first"
command -v fw_printenv >/dev/null || die "fw_printenv missing: apt install libubootenv-tool"

CUR="$(fw_printenv -c "$FWCONF" bootcmd | sed "s/^bootcmd=//")" || die "can't read the U-Boot environment with $FWCONF"
[ "$CUR" = "$ORIG" ] || die "bootcmd is not the expected one, so nothing was changed. It is: $CUR"

RMNT="$(mktemp -d)"
mount -t vfat "$RECDEV" "$RMNT" || { rmdir "$RMNT"; RMNT=""; die "can't mount $RECDEV (unmount it first if it is mounted)"; }

if [ "${1:-}" = "--remove" ]; then
    rm -rf "$RMNT/Image" "$RMNT/imx8mm-mirror.dtb" "$RMNT/recovery.img" "$RMNT/boot-recovery.scr" "$RMNT/tools"
    echo "Recovery removed from $RECDEV. To delete the partitions too, restore mmcblk2-table-before.sfdisk with sfdisk."
    exit 0
fi

for f in recovery-crc32.img boot-recovery.scr; do
    [ -s "$BASE/$f" ] || die "$BASE/$f missing: run build.sh first"
done
file "$BASE/recovery-crc32.img" | grep -q 'CRC32' || die "recovery-crc32.img is not xz with CRC32"

# The initramfs has Wi-Fi modules for the running kernel, so copy that same kernel to p13.
BMNT="$(mktemp -d)"
mount -o ro -t vfat "$BOOTDEV" "$BMNT" || { rmdir "$BMNT"; BMNT=""; die "can't mount $BOOTDEV"; }
for f in Image imx8mm-mirror.dtb; do [ -f "$BMNT/$f" ] || die "$BOOTDEV has no /$f"; done
KVER="$(uname -r)"
grep -aq "Linux version $KVER " "$BMNT/Image" || die "the kernel on $BOOTDEV is not the running kernel ($KVER). Reboot into it, then rebuild and install."

cp "$BMNT/Image" "$RMNT/Image"
cp "$BMNT/imx8mm-mirror.dtb" "$RMNT/imx8mm-mirror.dtb"
cp "$BASE/recovery-crc32.img" "$RMNT/recovery.img"
cp "$BASE/boot-recovery.scr" "$RMNT/boot-recovery.scr"
# A spare copy of the scripts only. Never wifi.conf, host_key, authorized_keys or built images.
mkdir -p "$RMNT/tools"
for f in README.md build.sh install.sh enter-recovery.sh make-partitions.sh recovery-init dhcp.sh boot-recovery.txt fw_env.config authorized_keys.example; do
    [ -f "$BASE/$f" ] && cp "$BASE/$f" "$RMNT/tools/"
done
sync
cmp "$BMNT/Image" "$RMNT/Image" || die "Image didn't verify"
cmp "$BASE/recovery-crc32.img" "$RMNT/recovery.img" || die "recovery.img didn't verify"
cmp "$BASE/boot-recovery.scr" "$RMNT/boot-recovery.scr" || die "boot-recovery.scr didn't verify"

echo "Recovery installed on $RECDEV with kernel $KVER."
echo "Enter it with: sudo $BASE/enter-recovery.sh"
