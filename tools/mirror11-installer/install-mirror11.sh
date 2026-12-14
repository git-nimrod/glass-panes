#!/bin/sh
# Mac and Linux: Lemon Glass Panes on a Mirror 1.1. Needs python3.
#   sh install-mirror11.sh                 back up, then install (asks you to type INSTALL)
#   sh install-mirror11.sh check           read-only board check
#   sh install-mirror11.sh undo --backup <mirror11-emmc.img>
# Keeps pyserial in its own folder (~/.cache/lemonglass-mirror11), changes nothing else.
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
VENV="${XDG_CACHE_HOME:-$HOME/.cache}/lemonglass-mirror11"
command -v python3 >/dev/null || { echo "Needs python3 (Mac: run 'xcode-select --install')."; exit 1; }
[ -x "$VENV/bin/python" ] || python3 -m venv "$VENV"
"$VENV/bin/python" -m pip install -q --disable-pip-version-check pyserial
case "$1" in check|undo|install) CMD=$1; shift ;; *) CMD=install ;; esac
if [ "$CMD" = install ]; then set -- --tools-dir "${XDG_CACHE_HOME:-$HOME/.cache}/lemonglass" "$@"; fi
# Writing a whole disk needs root on Mac and Linux; the check only needs the serial port.
if [ "$(id -u)" != 0 ] && { [ "$CMD" != check ] || { [ "$(uname)" = Linux ] && ! id -nG | grep -qw dialout; }; }; then
  echo "This step needs administrator rights; running with sudo."
  exec sudo HOME="$HOME" "$VENV/bin/python" "$HERE/mirror11.py" "$CMD" "$@"
fi
exec "$VENV/bin/python" "$HERE/mirror11.py" "$CMD" "$@"
