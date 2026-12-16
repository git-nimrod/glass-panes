#!/bin/sh
# Camera fix for a Mirror 1.1 (lemon glass VPY image) whose camera never starts because its sensor is an OV5645, not the OV5640
# the stock device tree names. Worked out and tested on one mirror by tonyvan222 (public issue #46). Run it on the mirror as root:
#
#   sudo sh fix-ov5645-camera.sh            check the sensor, and fix only if it is an OV5645
#   sudo sh fix-ov5645-camera.sh --check    only say which sensor this mirror has
#   sudo sh fix-ov5645-camera.sh --undo     put the saved originals back
#
# What the fix changes (each original is kept next to it as *.before-ov5645):
#   1. the device tree on the boot partition: compatible ovti,ov5645, the power pin as enable-gpios active high (it is
#      backwards as powerdown-gpios), the supply names the ov5645 driver asks for, clock-frequency 24 MHz;
#   2. a boot service, mirror-camera.service, that switches the camera's media links on and sets 1920x1080 UYVY before camhub;
#   3. camhub's own scripts, which look for an entity called ov5640.
# A mirror whose sensor is an OV5640 is left alone. Reboot after the fix.
set -eu

NODE=/soc@0/bus@30800000/i2c@30a40000/camera@3c
BUS=2
ADDR=0x3c
PIN=7                     # GPIO1_IO07: the sensor's power pin, high = on on this board
UNIT=/etc/systemd/system/mirror-camera.service
SETUP=/usr/local/sbin/mirror-camera-setup
SAVE=.before-ov5645

say() { echo "$*"; }
die() { echo "fix-ov5645-camera: $*" >&2; exit 1; }

[ "$(id -u)" = 0 ] || die "run it as root (sudo sh $0)"

find_dtb() {
  for f in /boot/imx8mm-mirror.dtb /boot/firmware/imx8mm-mirror.dtb /boot/efi/imx8mm-mirror.dtb; do
    [ -f "$f" ] && { echo "$f"; return 0; }
  done
  return 1
}

camhub_scripts() {
  for f in $(systemctl cat camhub.service 2>/dev/null | sed -n 's/^ExecStart=-\{0,1\}\([^ ]*\).*/\1/p') /usr/local/bin/camhub.sh /usr/local/bin/camset.sh \
           /usr/local/sbin/camhub.sh /usr/local/sbin/camset.sh /opt/camhub/camhub.sh /opt/camhub/camset.sh; do
    [ -f "$f" ] && echo "$f"
  done | sort -u
}

# The sensor's chip id (registers 0x300a/0x300b), read with its power pin held high. Prints 5640, 5645 or nothing.
# When a camera driver is already bound to the sensor (a mirror that is already fixed), the driver owns the power pin and
# keeps it high, so gpioset would only fail with "Device or resource busy": read the id without touching the pin.
chip_id() {
  command -v i2ctransfer >/dev/null || die "i2ctransfer is missing (apt install i2c-tools)"
  held=""
  if [ ! -e "/sys/bus/i2c/devices/$BUS-00${ADDR#0x}/driver" ]; then
    command -v gpioset >/dev/null || die "gpioset is missing (apt install gpiod)"
    if gpioset --help 2>&1 | grep -q -- '--chip'; then            # libgpiod 2
      gpioset --chip gpiochip0 "$PIN=1" & held=$!
    else                                                           # libgpiod 1
      gpioset --mode=signal gpiochip0 "$PIN=1" & held=$!
    fi
    sleep 0.3
  fi
  id=$(i2ctransfer -f -y "$BUS" w2@"$ADDR" 0x30 0x0a r2 2>/dev/null | tr -d ' ' | sed 's/0x//g') || id=""
  if [ -n "$held" ]; then
    kill "$held" 2>/dev/null || true
    wait "$held" 2>/dev/null || true
  fi
  echo "$id"
}

undo() {
  n=0
  for f in "$(find_dtb || true)" $(camhub_scripts); do
    [ -n "$f" ] && [ -f "$f$SAVE" ] && { mv -f "$f$SAVE" "$f"; say "put back $f"; n=$((n + 1)); }
  done
  if [ -f "$UNIT" ]; then
    systemctl disable mirror-camera.service >/dev/null 2>&1 || true
    rm -f "$UNIT" "$SETUP" /etc/systemd/system/camhub.service.d/after-mirror-camera.conf
    systemctl daemon-reload
    say "removed mirror-camera.service"; n=$((n + 1))
  fi
  [ "$n" -gt 0 ] && say "Done. Reboot to use the original camera setup." || say "Nothing to undo."
}

case "${1:-}" in
  --undo) undo; exit 0 ;;
  --check|"") ;;
  *) die "unknown option $1 (use --check or --undo)" ;;
esac

id=$(chip_id)
case "$id" in
  5645) say "Camera sensor: OV5645." ;;
  5640) say "Camera sensor: OV5640. This mirror does not need the fix."; exit 0 ;;
  *) die "no answer from the camera at I2C bus $BUS address $ADDR with its power pin high (got '${id:-nothing}'). Nothing changed." ;;
esac
[ "${1:-}" = "--check" ] && exit 0

command -v fdtput >/dev/null || die "fdtput is missing (apt install device-tree-compiler)"
command -v media-ctl >/dev/null || die "media-ctl is missing (apt install v4l-utils)"
DTB=$(find_dtb) || die "imx8mm-mirror.dtb not found under /boot. Mount the boot partition on /boot and run it again."

# 1. The device tree (only once: a second run finds ovti,ov5645 and leaves it).
if [ "$(fdtget -t s "$DTB" "$NODE" compatible 2>/dev/null)" = "ovti,ov5645" ]; then
  say "Device tree already fixed: $DTB"
else
  pd=$(fdtget -t x "$DTB" "$NODE" powerdown-gpios) || die "$NODE has no powerdown-gpios in $DTB: not the layout this fix knows. Nothing changed."
  gpio_ref=$(echo "$pd" | awk '{print $1}')
  [ -f "$DTB$SAVE" ] || cp -p "$DTB" "$DTB$SAVE"
  fdtput -t s "$DTB" "$NODE" compatible ovti,ov5645
  fdtput -d "$DTB" "$NODE" powerdown-gpios
  fdtput -t x "$DTB" "$NODE" enable-gpios "$gpio_ref" "$PIN" 0
  for pair in DOVDD:vdddo AVDD:vdda DVDD:vddd; do
    ref=$(fdtget -t x "$DTB" "$NODE" "${pair%%:*}-supply" 2>/dev/null) && fdtput -t x "$DTB" "$NODE" "${pair#*:}-supply" "$ref"
  done
  fdtput -t u "$DTB" "$NODE" clock-frequency 24000000
  say "Device tree fixed: $DTB (original kept as $DTB$SAVE)"
fi

# 2. The boot service: links on and the format set, before camhub opens the camera.
cat > "$SETUP" <<'EOF'
#!/bin/sh
# Set up the OV5645 camera pipeline (fix-ov5645-camera.sh). Waits up to 30 s for the sensor to show in the media graph.
dev=/dev/media0
for i in $(seq 30); do media-ctl -d "$dev" -p 2>/dev/null | grep -q "ov5645 2-003c" && break; sleep 1; done
csis=$(media-ctl -d "$dev" -p | sed -n 's/.*entity [0-9]*: \(csis-[^ ]*\) .*/\1/p' | head -n1)
[ -n "$csis" ] || { echo "mirror-camera: no MIPI receiver in the media graph" >&2; exit 1; }
media-ctl -d "$dev" -l "'ov5645 2-003c':0 -> '$csis':0[1]"
media-ctl -d "$dev" -l "'$csis':1 -> 'csi':0[1]" 2>/dev/null || true
media-ctl -d "$dev" -l "'csi':1 -> 'csi capture':0[1]" 2>/dev/null || true
media-ctl -d "$dev" -V "'ov5645 2-003c':0 [fmt:UYVY8_1X16/1920x1080]"
media-ctl -d "$dev" -V "'$csis':0 [fmt:UYVY8_1X16/1920x1080]"
EOF
chmod 755 "$SETUP"
cat > "$UNIT" <<EOF
[Unit]
Description=Set up the OV5645 camera for camhub (Lemon Glass Panes camera fix)
Before=camhub.service

[Service]
Type=oneshot
ExecStart=$SETUP

[Install]
WantedBy=multi-user.target
EOF
mkdir -p /etc/systemd/system/camhub.service.d
printf '[Unit]\nAfter=mirror-camera.service\nWants=mirror-camera.service\n' > /etc/systemd/system/camhub.service.d/after-mirror-camera.conf
systemctl daemon-reload
systemctl enable mirror-camera.service >/dev/null
say "Added mirror-camera.service (runs before camhub)"

# 3. camhub's scripts look for the entity by the OV5640's name.
for f in $(camhub_scripts); do
  if grep -q 'ov5640' "$f"; then
    [ -f "$f$SAVE" ] || cp -p "$f" "$f$SAVE"
    sed -i 's/ov5640/ov5645/g' "$f"
    say "camhub script fixed: $f"
  fi
done

say "Done. Reboot, then check that /dev/video10 is there. To go back: sudo sh $0 --undo"
