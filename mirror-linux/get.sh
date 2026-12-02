#!/bin/sh
# Glass Panes kiosk for a Linux mirror: the one-line install.
#
#   curl -fsSL https://raw.githubusercontent.com/git-nimrod/glass-panes/main/mirror-linux/get.sh | sudo sh
#
# It finds the newest Linux kiosk release (tags kiosk-linux-vX.Y.Z) on GitHub, downloads its installer, checks it against the
# release's SHA256SUMS, unpacks it and runs install.sh (see install.sh for everything that does). Run it again to update by hand.
#
# Pick a version:      ... | sudo GP_VERSION=0.1.0 sh
# Undo everything:     sudo sh /var/lib/glass-panes/installer/mirror-linux/install.sh --uninstall
set -eu

REPO="git-nimrod/glass-panes"
API="https://api.github.com/repos/$REPO/releases?per_page=30"
DOWNLOAD="https://github.com/$REPO/releases/download"
KEEP="${GP_INSTALLER_DIR:-/var/lib/glass-panes/installer}"     # where the installer stays (the tests point it elsewhere)

say() { printf '%s\n' "Lemon Glass Panes: $*"; }
die() { printf '%s\n' "Lemon Glass Panes: $*" >&2; exit 1; }

[ "$(id -u)" = 0 ] || die "run it with sudo (curl ... | sudo sh)"
command -v curl >/dev/null 2>&1 || die "this needs curl: sudo apt-get install -y curl, then run the line again"
command -v sha256sum >/dev/null 2>&1 || die "this needs sha256sum (Debian's coreutils)"
command -v tar >/dev/null 2>&1 || die "this needs tar"

VERSION="${GP_VERSION:-}"
if [ -z "$VERSION" ]; then
  say "looking for the newest Linux kiosk release"
  # releases come newest first; kiosk releases are pre-releases, so GitHub's "latest" never points at them
  VERSION=$(curl -fsSL "$API" | grep -o '"tag_name": *"kiosk-linux-v[0-9]*\.[0-9]*\.[0-9]*"' | head -n1 | sed 's/.*kiosk-linux-v//; s/"$//') ||
    die "could not reach GitHub to find the newest release"
fi
printf '%s' "$VERSION" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+$' || die "no Linux kiosk release found (or GP_VERSION isn't like 0.1.0)"

TAG="kiosk-linux-v$VERSION"
FILE="glass-panes-kiosk-linux-v$VERSION-install.tar.gz"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

say "downloading kiosk $VERSION"
curl -fsSL -o "$WORK/$FILE" "$DOWNLOAD/$TAG/$FILE" || die "could not download $FILE from the $TAG release"
curl -fsSL -o "$WORK/SHA256SUMS" "$DOWNLOAD/$TAG/SHA256SUMS" || die "could not download SHA256SUMS from the $TAG release"

say "checking the download"
grep " $FILE\$" "$WORK/SHA256SUMS" > "$WORK/check" || die "SHA256SUMS doesn't list $FILE"
(cd "$WORK" && sha256sum -c --quiet check) || die "the download doesn't match SHA256SUMS; nothing was installed"

say "unpacking"
rm -rf "$KEEP"
mkdir -p "$KEEP"
(cd "$KEEP" && tar -xzf "$WORK/$FILE" --no-same-owner)
[ -f "$KEEP/mirror-linux/install.sh" ] || die "the download has no installer in it"

sh "$KEEP/mirror-linux/install.sh"
