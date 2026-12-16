#!/bin/bash
# Create the two recovery partitions in the free space at the end of the Mirror 1.1 eMMC (once):
#   p13 lgrecovery  128 MiB  vfat  the recovery's own kernel, device tree, initramfs and boot script
#   p14 lgstage       1 GiB  vfat  room to stage an image for flashing from the recovery
# Only adds partitions after the last one (vbmeta_b). Nothing existing is moved, resized or written.
# Uses sfdisk --append; the partition table is re-read with partx, so no reboot is needed.
#   sudo ./make-partitions.sh
set -euo pipefail

DISK=/dev/mmcblk2
REC_MIB=128
STAGE_MIB=1024
TYPE=EBD0A0A2-B9E5-4433-87C0-68B6B72699C7   # basic data, which U-Boot's fatload reads

die() { echo "STOPPED: $*"; exit 1; }

[ "$(id -u)" = 0 ] || die "run as root: sudo $0"
grep -qai 'mirror' /proc/device-tree/model 2>/dev/null || die "this doesn't look like a Lululemon Mirror 1.1"
for c in sfdisk partx mkfs.vfat blkid; do command -v $c >/dev/null || die "$c missing: apt install fdisk util-linux dosfstools"; done
[ -b $DISK ] || die "$DISK not found"

# Already done?
if [ -b ${DISK}p13 ] && [ "$(blkid -s PARTLABEL -o value ${DISK}p13 2>/dev/null)" = lgrecovery ]; then
    echo "p13 lgrecovery already exists. Nothing to do."
    exit 0
fi

# Expect the stock layout: exactly 12 partitions, the last one vbmeta_b.
N=$(sfdisk -d $DISK | grep -c '^/dev/')
[ "$N" = 12 ] || die "expected 12 partitions on $DISK, found $N. Not touching an unexpected layout."
sfdisk -d $DISK | grep '^/dev/mmcblk2p12 ' | grep -q 'name="vbmeta_b"' || die "partition 12 is not vbmeta_b"

# Free space after the last partition.
DUMP="$(sfdisk -d $DISK)"
LAST_LBA=$(echo "$DUMP" | awk '/^last-lba:/{print $2}')
P12_END=$(echo "$DUMP" | awk -F'[=,]' '/^\/dev\/mmcblk2p12 /{gsub(/ /,""); print $2+$4}')
FREE_MIB=$(( (LAST_LBA - P12_END) / 2048 ))
NEED=$((REC_MIB + STAGE_MIB + 2))
[ "${FREE_MIB:-0}" -ge "$NEED" ] || die "not enough free space at the end of $DISK (need $NEED MiB, have ${FREE_MIB:-0} MiB)"

echo "This adds p13 lgrecovery (${REC_MIB} MiB) and p14 lgstage (${STAGE_MIB} MiB) after vbmeta_b on $DISK."
echo "A copy of the current partition table is saved to $PWD/mmcblk2-table-before.sfdisk first."
read -r -p "Type YES to continue: " A
[ "$A" = YES ] || die "cancelled"

sfdisk -d $DISK > "$PWD/mmcblk2-table-before.sfdisk"
printf 'size=%sMiB, type=%s, name="lgrecovery"\nsize=%sMiB, type=%s, name="lgstage"\n' \
    "$REC_MIB" "$TYPE" "$STAGE_MIB" "$TYPE" | sfdisk --append --no-reread $DISK
partx -a --nr 13:14 $DISK 2>/dev/null || partx -u $DISK
udevadm settle 2>/dev/null || sleep 2
[ -b ${DISK}p13 ] && [ -b ${DISK}p14 ] || die "the new partitions didn't appear; reboot once and check with lsblk"

mkfs.vfat -n LGRECOVERY ${DISK}p13 >/dev/null
mkfs.vfat -F 32 -n LGSTAGE ${DISK}p14 >/dev/null
lsblk -o NAME,SIZE,PARTLABEL,FSTYPE $DISK
echo "Done. Next: ./build.sh, then ./install.sh"
