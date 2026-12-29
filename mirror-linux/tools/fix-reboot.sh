#!/bin/sh
# Restart fix for a Mirror 1.1 (Linux) that switches off its network on `sudo reboot` and never comes back until it is unplugged.
#
#   sudo sh fix-reboot.sh            add the fix if this mirror doesn't have it
#   sudo sh fix-reboot.sh --check    only say whether it is there
#   sudo sh fix-reboot.sh --undo     take away what this script added
#
# On this board the kernel's own way of restarting gets stuck. LemonadeMirror (ikiiftekhar2) found a way round it, in its images since
# Nov 4, 2026: as the very last step of a shutdown, load a tiny kernel module that asks the board's firmware for the restart directly,
# with the hardware watchdog as a 60 s backstop. Their notes: docs/drivers/reboot.md in github.com/ikiiftekhar2/lemonademirror.
# This script fetches those three files from that project, at one fixed commit, and only installs them if they are byte for byte
# the ones we checked. The module (GPL-2.0, source in tools/mirror-reboot there) fits one kernel only, so any other kernel is left alone.
# install.sh runs this too. Files that are already on the mirror are never overwritten.
set -eu

COMMIT=900b4ca4c0f7152be96108bb7f4a2d15bd10c1bb
FROM="${GP_REBOOT_FROM:-https://raw.githubusercontent.com/ikiiftekhar2/lemonademirror/$COMMIT/rootfs/overlay}"      # the tests point it elsewhere
ROOT="${GP_ROOT:-}"                                    # "" = this mirror; the tests use a folder
KERNEL=6.18.60-dirty                                   # what the module was built for
ADDED="$ROOT/usr/local/lib/mirror-reboot/added-by-glass-panes"
HOOK=usr/lib/systemd/system-shutdown/mirror-reboot
MODULE=usr/local/lib/mirror-reboot/mirror_reset_now.ko
CONF=etc/systemd/system.conf.d/mirror-reboot.conf

say() { printf '%s\n' "Lemon Glass Panes: $*"; }
die() { printf '%s\n' "Lemon Glass Panes: $*" >&2; exit 1; }

sum_of() {
  case "$1" in
    "$HOOK") echo 1ec88451f67510e5dd0e18b9f78602cdafbe612bc45a533c74e0d0056ac9e5a7 ;;
    "$MODULE") echo fbcb6cbe237d532293bc0abe8d565290ee7b31cf1e0d4ab40f2afacc377f0c32 ;;
    "$CONF") echo e883f20e75540a303e78165754de13d3c60154ef2ad8d043b2da4f7f4b620891 ;;
  esac
}

present() { [ -x "$ROOT/$HOOK" ] && [ -s "$ROOT/$MODULE" ]; }      # the two that do the restart; the watchdog file is the backstop

case "${1:-}" in
  --check)
    if present; then say "the restart fix is there"; exit 0; fi
    say "the restart fix is missing: a restart may hang until the mirror is unplugged"
    exit 1 ;;
  --undo)
    [ "$(id -u)" = 0 ] || die "run it with sudo"
    [ -f "$ADDED" ] || { say "nothing to undo: this script added nothing here"; exit 0; }
    while read -r f; do
      case "$f" in "$HOOK"|"$MODULE"|"$CONF") rm -f "$ROOT/$f" ;; esac
    done < "$ADDED"
    rm -f "$ADDED"
    say "removed the restart fix"
    exit 0 ;;
  "") ;;
  *) die "unknown option $1 (use --check or --undo)" ;;
esac

[ "$(id -u)" = 0 ] || die "run it with sudo"
if present; then say "the restart fix is already there"; exit 0; fi
[ "$(uname -r)" = "$KERNEL" ] || die "the restart fix is made for kernel $KERNEL and this mirror runs $(uname -r); nothing was changed"

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
# fetch and check everything before touching the mirror: all of it goes in, or none of it
for f in "$HOOK" "$MODULE" "$CONF"; do
  [ -e "$ROOT/$f" ] && continue
  mkdir -p "$WORK/$(dirname "$f")"
  curl -fsSL --max-time 60 -o "$WORK/$f" "$FROM/$f" || die "could not download the restart fix from GitHub; nothing was changed"
  echo "$(sum_of "$f")  $WORK/$f" | sha256sum -c --status || die "the restart fix's $(basename "$f") is not the file we checked; nothing was changed"
done
# the hook goes in last: with it in place and no module, a restart would do nothing but wait for the watchdog
for f in "$CONF" "$MODULE" "$HOOK"; do
  [ -e "$WORK/$f" ] || continue
  mode=644; [ "$f" = "$HOOK" ] && mode=755
  mkdir -p "$ROOT/$(dirname "$f")"
  install -m "$mode" "$WORK/$f" "$ROOT/$f.new"
  mv -f "$ROOT/$f.new" "$ROOT/$f"
  mkdir -p "$(dirname "$ADDED")"
  echo "$f" >> "$ADDED"
done
sync
present || die "the restart fix is not complete: $ROOT/$HOOK is there but can't be run (sudo chmod 755 it)"
[ -n "$ROOT" ] || systemctl daemon-reexec || true      # so the 60 s watchdog also covers the very next restart
say "added the restart fix. A restart takes about 40 seconds."
