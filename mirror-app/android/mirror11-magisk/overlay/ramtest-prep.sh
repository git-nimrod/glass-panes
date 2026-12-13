#!/system/bin/sh
# RAM test boot only: /data on /dev/block/ram0 (size from ramdisk_size= on the kernel command line).
TMP="$1"
FSTAB=/vendor/etc/fstab.freescale
NEW="$TMP/ramtest.fstab"
/system/bin/mke2fs -t ext4 -O encrypt,quota -b 4096 /dev/block/ram0 || exit 1
# The /data line: device -> ram0; no block checkpoint (it needs the real userdata).
awk '$2 == "/data" { $1 = "/dev/block/ram0"; gsub(/,checkpoint=block/, "", $5) } { print }' "$FSTAB" > "$NEW" || exit 1
grep -q '^/dev/block/ram0 /data ' "$NEW" || exit 1
chcon u:object_r:vendor_configs_file:s0 "$NEW"
mount -o bind "$NEW" "$FSTAB"
