#!/bin/sh
# Glass Panes kiosk installer for a Linux mirror. First run on a tester's mirror on Nov 23, 2026.
#
# Run on the mirror over SSH, from this folder:   sudo sh install.sh
# Undo everything:                                 sudo sh install.sh --uninstall
# Inside an image being built (chroot):             sh install.sh --image   (mirror-linux/image/build-image.sh runs this)
# Add the Music Assistant player (optional):        sudo sh install.sh --music
#
# It needs a mirror that already runs Linux (the NXP Lululemon mirror with LemonadeMirror). It does not touch the boot setup,
# the partitions or the Wi-Fi. What it does:
#   1. installs from Debian: cage, chromium, wlr-randr, python3 with python3-cryptography (encryption, update checks), mpv (speaker
#      and native video), ffmpeg (camera presence), alsa-utils (mic), bluez and python3-bleak (Bluetooth), avahi (so Home Assistant
#      finds the mirror for the Bluetooth proxy and voice), curl (the health checks in TESTING.md; LemonadeMirror has none). The wake word also needs pymicro-wakeword (pip, not in Debian): optional,
#      see the README.
#   2. adds a user "glasspanes" (no password, no login shell) for the kiosk and the agent
#   3. puts this version of the kiosk in /var/lib/glass-panes/app/<version> (with `current` pointing at it, so the mirror can update
#      itself later), the start guard and the release key in /usr/lib/glass-panes, and the services in /etc/systemd/system
#   4. lets that user set the screen light (a udev rule) and write Glass Panes' own Chromium policy file
#   5. stops any other kiosk.service found (remembered, so --uninstall can switch it back on)
#   6. adds LemonadeMirror's restart fix if this mirror doesn't have it (tools/fix-reboot.sh), so `sudo reboot` comes back by itself
#   7. starts the agent and the kiosk: the mirror shows a pairing code
#
# --music adds only the Music Assistant player: the Open Home Foundation's `sendspin` (Apache-2.0) from PyPI, pinned to one version,
# in its own folder /opt/sendspin (a Python venv), plus PortAudio from Debian. It needs the internet and about 150 MB. The agent
# offers the "Music Assistant player" switch once /opt/sendspin/bin/sendspin is there; it stays off until switched on.
set -eu

HERE=$(cd "$(dirname "$0")" && pwd)
LIB=/usr/lib/glass-panes
STATE=/var/lib/glass-panes
POLICY_DIR=/etc/chromium/policies/managed
NOTE="$STATE/install-notes"

SENDSPIN_VERSION=9.1.0                       # checked on Dec 11, 2026: Python 3.12+, works with Music Assistant 2.10.7 and newer
IMAGE=0
[ "${1:-}" = "--image" ] && IMAGE=1          # building the Mirror 1.1 image: nothing runs yet, so skip the board check and starting things

say() { printf '%s\n' "Lemon Glass Panes: $*"; }
die() { printf '%s\n' "Lemon Glass Panes: $*" >&2; exit 1; }

[ "$(id -u)" = 0 ] || die "run with sudo"

if [ "${1:-}" = "--uninstall" ]; then
  systemctl disable --now gp-kiosk.service gp-agent.service gp-netwatch.service 2>/dev/null || true
  rm -f /etc/systemd/system/gp-kiosk.service /etc/systemd/system/gp-agent.service /etc/systemd/system/gp-netwatch.service \
        /etc/udev/rules.d/99-glass-panes-backlight.rules /etc/pam.d/glass-panes-kiosk "$POLICY_DIR/glass-panes.json"         /usr/local/bin/glass-panes
  rm -rf "$LIB" "$STATE/app" /opt/sendspin /opt/sendspin.old
  if [ -r "$NOTE" ] && grep -q '^other_kiosk=1$' "$NOTE"; then
    systemctl enable --now kiosk.service || true
    say "switched the earlier kiosk.service back on"
  fi
  systemctl daemon-reload
  [ ! -f /usr/local/lib/mirror-reboot/added-by-glass-panes ] ||
    say "kept the restart fix, so the mirror still restarts by itself (tools/fix-reboot.sh --undo removes it)"
  say "removed. Settings and the diary stay in $STATE and /etc/glass-panes (delete them by hand to forget the pairing)."
  exit 0
fi

if [ "${1:-}" = "--music" ]; then
  say "adding the Music Assistant player (sendspin $SENDSPIN_VERSION)"
  apt-get update -q
  DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends python3-venv libportaudio2
  # a venv can't be moved (its scripts name their folder), so the old one waits aside until the new one works
  rm -rf /opt/sendspin.old
  [ -d /opt/sendspin ] && mv /opt/sendspin /opt/sendspin.old
  if python3 -m venv /opt/sendspin \
     && /opt/sendspin/bin/pip install --no-cache-dir --prefer-binary "sendspin==$SENDSPIN_VERSION" \
     && /opt/sendspin/bin/python -c "import sendspin.cli, sounddevice"; then
    rm -rf /opt/sendspin.old
  else
    rm -rf /opt/sendspin
    [ -d /opt/sendspin.old ] && mv /opt/sendspin.old /opt/sendspin
    die "sendspin did not install; nothing was changed"
  fi
  find /opt/sendspin -name __pycache__ -type d -prune -exec rm -rf {} +
  [ "${2:-}" = "--image" ] || systemctl restart gp-agent.service
  say "done. Switch it on in Home Assistant: the mirror's page, Speaker, Music Assistant player."
  exit 0
fi

if [ "$IMAGE" = 1 ]; then
  say "installing into an image"
else
MODEL=$(tr -d '\0' < /proc/device-tree/model 2>/dev/null || echo unknown)
case "$MODEL" in
  *"lululemon Mirror V1.1"*) say "found $MODEL" ;;
  *) say "this is '$MODEL', not the NXP Lululemon mirror this was made for."
     [ "${GP_FORCE:-0}" = 1 ] || die "set GP_FORCE=1 to install anyway" ;;
esac
fi

say "installing packages"
apt-get update -q
DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends   cage chromium wlr-randr python3 python3-cryptography procps kbd mpv ffmpeg alsa-utils bluez python3-bleak avahi-daemon avahi-utils curl grim

if ! id glasspanes >/dev/null 2>&1; then
  useradd --system --create-home --home-dir "$STATE/home" --shell /usr/sbin/nologin glasspanes
fi
for g in video render input audio bluetooth; do getent group "$g" >/dev/null && usermod -aG "$g" glasspanes; done

VERSION=$(sed -n 's/^VERSION = "\(.*\)"/\1/p' "$HERE/agent/gpagent/__init__.py")
[ -n "$VERSION" ] || die "could not read the kiosk's version"
APP="$STATE/app"
say "installing kiosk $VERSION"
install -d -m 700 -o glasspanes -g glasspanes "$STATE"
mkdir -p "$APP/$VERSION/agent" "$APP/$VERSION/system"
rm -rf "$APP/$VERSION/agent/gpagent"
cp -r "$HERE/agent/gpagent" "$APP/$VERSION/agent/gpagent"
rm -rf "$APP/$VERSION/agent/gpagent/__pycache__"
install -m 755 "$HERE/system/kiosk-session.sh" "$APP/$VERSION/system/kiosk-session.sh"
echo "$VERSION" > "$APP/$VERSION/VERSION"
# never step back over a newer version the mirror already updated itself to
NOW=$(cat "$APP/current/VERSION" 2>/dev/null || echo 0.0.0)
if [ "$(printf '%s\n%s\n' "$NOW" "$VERSION" | sort -V | tail -n1)" = "$VERSION" ]; then
  ln -sfn "$VERSION" "$APP/.current.new" && mv -Tf "$APP/.current.new" "$APP/current"
else
  say "keeping the newer $NOW that is already installed"
fi
rm -f "$APP/trial"
chown -R glasspanes:glasspanes "$APP"
# The hub: what lets this mirror run with no Home Assistant (agent/gpagent/hub.py). Its player, builder and shipped panes are the
# integration's own files, gathered into shared/ by tools/stage_shared.py when the installer folder is made. Root-owned and outside
# the versioned folder, so a kiosk update keeps them. An installer folder without them still installs: that mirror just needs Home Assistant.
if [ -d "$HERE/shared/glass_panes" ] && [ -f "$HERE/hub/index.html" ]; then
  say "installing the parts that run the mirror without Home Assistant"
  install -d -m 755 /usr/lib/glass-panes
  rm -rf /usr/lib/glass-panes/shared.new
  mkdir -p /usr/lib/glass-panes/shared.new
  cp -r "$HERE/shared/glass_panes" /usr/lib/glass-panes/shared.new/glass_panes
  cp -r "$HERE/hub" /usr/lib/glass-panes/shared.new/hub
  chown -R root:root /usr/lib/glass-panes/shared.new
  chmod -R a+rX,go-w /usr/lib/glass-panes/shared.new
  rm -rf /usr/lib/glass-panes/shared.old
  [ -d /usr/lib/glass-panes/shared ] && mv /usr/lib/glass-panes/shared /usr/lib/glass-panes/shared.old
  mv /usr/lib/glass-panes/shared.new /usr/lib/glass-panes/shared
  rm -rf /usr/lib/glass-panes/shared.old
fi

mkdir -p "$LIB"
install -m 755 "$HERE/system/update-guard.sh" "$LIB/update-guard.sh"
install -m 755 "$HERE/system/glass-panes" /usr/local/bin/glass-panes        # `sudo glass-panes set <name> <value>`
if [ -r "$HERE/release-key.pub" ]; then
  install -m 644 "$HERE/release-key.pub" "$LIB/release-key.pub"       # only bundles signed by its private half can update this mirror
else
  say "no release key in this copy: the mirror can't update itself until a release that has one is installed"
fi
install -m 644 "$HERE/system/gp-agent.service" /etc/systemd/system/gp-agent.service
install -m 644 "$HERE/system/gp-kiosk.service" /etc/systemd/system/gp-kiosk.service
# the network watchdog runs as root, so it is installed root-owned here and is never part of the kiosk's self-update
install -m 755 "$HERE/system/net-watch.py" "$LIB/net-watch.py"
install -m 644 "$HERE/system/gp-netwatch.service" /etc/systemd/system/gp-netwatch.service
install -m 644 "$HERE/system/pam-glass-panes-kiosk" /etc/pam.d/glass-panes-kiosk
install -m 644 "$HERE/system/99-glass-panes-backlight.rules" /etc/udev/rules.d/99-glass-panes-backlight.rules

install -d -m 700 -o glasspanes -g glasspanes /etc/glass-panes
install -d -m 755 "$POLICY_DIR"
[ -e "$POLICY_DIR/glass-panes.json" ] || echo '{}' > "$POLICY_DIR/glass-panes.json"
chown glasspanes:glasspanes "$POLICY_DIR/glass-panes.json"
chmod 644 "$POLICY_DIR/glass-panes.json"

# the screen light: apply the rule now as well as at every boot
if [ "$IMAGE" = 0 ]; then
  udevadm control --reload
  udevadm trigger --subsystem-match=backlight --action=add || true
fi

# another kiosk (for example the one from the community notes) would fight ours for the screen
: > "$NOTE"
if systemctl list-unit-files kiosk.service >/dev/null 2>&1 && systemctl is-enabled kiosk.service >/dev/null 2>&1; then
  systemctl disable --now kiosk.service
  echo "other_kiosk=1" >> "$NOTE"
  say "switched off the existing kiosk.service (--uninstall switches it back on)"
fi

# Without LemonadeMirror's restart fix this board hangs on `sudo reboot` until it is unplugged. Images carry it already; a mirror set up
# another way may not. Never a reason to stop the install: the kiosk works without it.
RESTART_OK=1
if [ "$IMAGE" = 0 ]; then
  sh "$HERE/tools/fix-reboot.sh" || RESTART_OK=0
fi

[ "$IMAGE" = 1 ] || systemctl daemon-reload
systemctl set-default graphical.target
systemctl enable gp-agent.service gp-kiosk.service gp-netwatch.service
if [ "$IMAGE" = 1 ]; then
  say "installed into the image; the mirror shows its pairing code after its first boot"
  exit 0
fi
# restart, not just start: on a second run the old agent is still running the old code with its old groups
systemctl restart gp-agent.service
systemctl restart gp-kiosk.service
systemctl restart gp-netwatch.service

ADDR=$(hostname -I 2>/dev/null | awk '{print $1}')
say "done. The mirror should show a six-digit code."
say "In Home Assistant: Lemon Glass Panes > Mirrors > Add mirror > Pair with a code, address ${ADDR:-<mirror address>}:8099"
say "Health: http://${ADDR:-<mirror address>}:8099/status   Diary: http://${ADDR:-<mirror address>}:8099/log"
if [ ! -e "${GP_CAMERA:-/dev/video10}" ]; then
  say "the camera (${GP_CAMERA:-/dev/video10}) isn't there yet. Presence keeps looking for it; if it still says \"no camera\" in a"
  say "few minutes, reboot the mirror once (sudo reboot)."
fi
if [ "$RESTART_OK" = 0 ]; then
  say "NOTE: the restart fix is not on this mirror (the reason is above). \"sudo reboot\" may hang: if the mirror isn't back after two"
  say "minutes, unplug it for ten seconds and plug it back in."
fi
