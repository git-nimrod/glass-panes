#!/bin/sh
# Mac and Linux: install Lemon Glass Panes on a Gen 1 mirror. Needs python3 (Mac: xcode-select --install).
# Same steps as the Windows installer. Run from this folder: sh install-mirror.sh
HERE=$(cd "$(dirname "$0")" && pwd)
command -v python3 >/dev/null || { echo "Needs python3 (Mac: run 'xcode-select --install')."; exit 1; }
exec python3 "$HERE/install-mirror.py" --guided "$@"
