#!/bin/bash
# Build the Mirror 1.1 RAM recovery image for the kernel that is running now.
# Output: recovery-crc32.img and boot-recovery.scr in this folder. Writes nothing to the boot partition.
#
# Wi-Fi, first match wins:
#   1. an existing wifi.conf in this folder (wpa_supplicant format)
#   2. WIFI_SSID and WIFI_PSK in the environment (WIFI_PSK empty = open network)
#   3. the active NetworkManager Wi-Fi connection on wlan0 (or NM_CONNECTION=name)
set -euo pipefail
umask 077

BASE="$(cd "$(dirname "$0")" && pwd)"
CONF="$BASE/config"
KVER="$(uname -r)"

[ "$(id -u)" = 0 ] || { echo "Run as root: sudo $0"; exit 1; }

missing=""
for cmd in mkinitramfs dropbear dropbearkey wpa_supplicant wpa_cli wpa_passphrase iw rfkill xz mkimage busybox file; do
    command -v "$cmd" >/dev/null 2>&1 || missing="$missing $cmd"
done
if [ -n "$missing" ]; then
    echo "Missing:$missing"
    echo "Install: apt install initramfs-tools dropbear-bin wpasupplicant iw rfkill xz-utils u-boot-tools busybox file"
    exit 1
fi
[ -d "/lib/modules/$KVER" ] || { echo "No /lib/modules/$KVER for the running kernel"; exit 1; }

# SSH: your public key(s) are required; the host key is made once and kept.
if [ ! -s "$BASE/authorized_keys" ]; then
    echo "Put your SSH public key in $BASE/authorized_keys first (see authorized_keys.example)."
    exit 1
fi
chmod 600 "$BASE/authorized_keys"
if [ ! -s "$BASE/host_key" ]; then
    dropbearkey -t ed25519 -f "$BASE/host_key"
    dropbearkey -y -f "$BASE/host_key" | grep '^ssh-' > "$BASE/host_key.pub"
fi

# Wi-Fi configuration.
if [ -s "$BASE/wifi.conf" ]; then
    echo "Using existing $BASE/wifi.conf"
else
    if [ -n "${WIFI_SSID:-}" ]; then
        SSID="$WIFI_SSID"
        PSK="${WIFI_PSK:-}"
    else
        NAME="${NM_CONNECTION:-}"
        if [ -z "$NAME" ]; then
            NAME="$(nmcli -t -f NAME,TYPE,DEVICE connection show --active \
                | awk -F: '$2=="802-11-wireless" && $3=="wlan0" {print $1; exit}')"
        fi
        [ -n "$NAME" ] || { echo "No active Wi-Fi connection found. Set WIFI_SSID and WIFI_PSK, or NM_CONNECTION."; exit 1; }
        SSID="$(nmcli -g 802-11-wireless.ssid connection show "$NAME")"
        PSK="$(nmcli --show-secrets -g 802-11-wireless-security.psk connection show "$NAME" 2>/dev/null || true)"
    fi
    [ -n "$SSID" ] || { echo "Empty Wi-Fi name"; exit 1; }
    if [ -n "$PSK" ]; then
        printf '%s\n' "$PSK" | wpa_passphrase "$SSID" | sed '/^[[:space:]]*#psk=/d' > "$BASE/wifi.conf"
    else
        printf 'network={\n\tssid="%s"\n\tkey_mgmt=NONE\n}\n' "$SSID" > "$BASE/wifi.conf"
    fi
    unset PSK
    echo "Wrote $BASE/wifi.conf for network: $SSID"
fi
chmod 600 "$BASE/wifi.conf"

# initramfs-tools config: only the listed modules, plus Wi-Fi.
rm -rf "$CONF"
mkdir -p "$CONF/hooks" "$CONF/scripts"
cp /etc/initramfs-tools/initramfs.conf "$CONF/"
sed -i "s/^MODULES=.*/MODULES=list/" "$CONF/initramfs.conf"
cp /etc/initramfs-tools/modules "$CONF/modules"
printf 'brcmfmac\nbrcmfmac_wcc\n' >> "$CONF/modules"

cat > "$CONF/hooks/mirror-recovery" <<EOF
#!/bin/sh
set -e
case "\${1:-}" in prereqs) exit 0 ;; esac
. /usr/share/initramfs-tools/hook-functions
BASE="$BASE"
EOF
cat >> "$CONF/hooks/mirror-recovery" <<'EOF'
copy_exec /usr/sbin/dropbear
copy_exec /usr/sbin/wpa_supplicant
copy_exec /usr/sbin/wpa_cli
copy_exec /usr/sbin/iw
copy_exec /usr/sbin/rfkill
copy_exec /usr/bin/xz
copy_exec /usr/bin/ip
copy_exec /usr/sbin/modprobe
manual_add_modules brcmfmac
manual_add_modules brcmfmac_wcc
manual_add_modules vfat nls_cp437 nls_iso8859_1
mkdir -p "$DESTDIR/lib/firmware"
cp -a /lib/firmware/brcm "$DESTDIR/lib/firmware/"
mkdir -p "$DESTDIR/proc" "$DESTDIR/sys" "$DESTDIR/dev" "$DESTDIR/run" "$DESTDIR/tmp" \
    "$DESTDIR/root/.ssh" "$DESTDIR/etc/dropbear"
chmod 700 "$DESTDIR/root/.ssh"
chmod 1777 "$DESTDIR/tmp"
install -m 600 "$BASE/authorized_keys" "$DESTDIR/root/.ssh/authorized_keys"
install -m 600 "$BASE/host_key" "$DESTDIR/etc/dropbear/host_key"
install -m 600 "$BASE/wifi.conf" "$DESTDIR/etc/recovery-wifi.conf"
install -m 755 "$BASE/recovery-init" "$DESTDIR/recovery-init"
install -m 755 "$BASE/dhcp.sh" "$DESTDIR/dhcp.sh"
echo 'root:x:0:0:root:/root:/bin/sh' > "$DESTDIR/etc/passwd"
echo 'root:x:0:' > "$DESTDIR/etc/group"
echo 'root:*:20000:0:99999:7:::' > "$DESTDIR/etc/shadow"
chmod 600 "$DESTDIR/etc/shadow"
EOF
chmod 700 "$CONF/hooks/mirror-recovery"

mkinitramfs -d "$CONF" -c gzip -o "$BASE/recovery.img" "$KVER"

# The kernel's xz decoder does not accept the CRC64 that xz uses by default.
zcat "$BASE/recovery.img" | xz --check=crc32 -9e -T1 > "$BASE/recovery-crc32.img"
rm -f "$BASE/recovery.img"
chmod 600 "$BASE/recovery-crc32.img"
file "$BASE/recovery-crc32.img" | grep -q 'CRC32' || { echo "recovery-crc32.img is not xz/CRC32"; exit 1; }

mkimage -A arm64 -O linux -T script -C none -a 0x40800000 -e 0x40800000 \
    -n "Mirror 1.1 Recovery v0.4" -d "$BASE/boot-recovery.txt" "$BASE/boot-recovery.scr" >/dev/null

echo
echo "Built for kernel $KVER:"
ls -lh "$BASE/recovery-crc32.img" "$BASE/boot-recovery.scr"
echo "Next: sudo $BASE/install.sh"
