# Install the kiosk by hand (LemonadeMirror only)

For a Gen 2 Mirror that already runs [LemonadeMirror](https://github.com/ikiiftekhar2/lemonademirror). No flashing is needed: the Lemon Glass Panes kiosk is added over SSH.[^gpinst] A mirror flashed with the lemon glass VPY image already has the kiosk and does not need this page.

| At a glance | Detail |
|---|---|
| What it does | Adds the kiosk and its helper to a running LemonadeMirror, or removes them |
| Who it is for | Owners who installed LemonadeMirror themselves |
| What is needed | SSH access to the mirror, Wi-Fi working, and Home Assistant with the Lemon Glass Panes integration 1.0.0 or newer |

## Install

SSH into the mirror and run:

```
sudo apt-get install -y curl && curl -fsSL https://raw.githubusercontent.com/git-nimrod/glass-panes/main/mirror-linux/get.sh | sudo sh
```

The script finds the newest kiosk release on GitHub, checks the download against the release's `SHA256SUMS`, and runs the installer, which:

- checks that it is on a Mirror 1.1 (it stops on anything else)
- installs its Debian dependencies (Chromium in `cage`, `mpv` for the speaker, `ffmpeg` for presence, BlueZ, avahi and a few others)
- adds its own user, `glasspanes`, with no password and no login
- sets up two services: `gp-kiosk` for the screen and `gp-agent`, the helper on port 8099 that Home Assistant talks to
- switches off any other `kiosk.service` it finds, and records that so uninstalling switches it back on

It does not touch the boot setup, the partitions or the Wi-Fi.

Expected result: the mirror shows Lemon Glass Panes and a six-digit code. Pair it as in [Pair it](install.md#pair-it).

## Without piping a script into sudo

Download `glass-panes-kiosk-linux-vX.Y.Z-install.tar.gz` and `SHA256SUMS` from the newest `kiosk-linux-v...` release on the [releases page](https://github.com/git-nimrod/glass-panes/releases), then on the mirror:

```
sha256sum -c --ignore-missing SHA256SUMS
tar xzf glass-panes-kiosk-linux-v*-install.tar.gz
sudo sh mirror-linux/install.sh
```

LemonadeMirror has no sftp, so when copying the files with `scp`, add `-O`.

## Add the Music Assistant player

`sudo sh install.sh --music` adds the mirror as one of Music Assistant's own speakers. See [Sound on the mirror's speakers](audio.md#music-assistant).

## Remove only Lemon Glass Panes

```
sudo sh /var/lib/glass-panes/installer/mirror-linux/install.sh --uninstall
```

This leaves LemonadeMirror as it was. It removes the services and the kiosk, and switches the earlier `kiosk.service` back on if there was one. Settings stay in `/etc/glass-panes` and `/var/lib/glass-panes`; delete those two folders as well to remove the pairing. The Debian packages it installed stay.

## Next

[Update the kiosk](update-kiosk.md), [Shell commands for the mirror](shell-commands.md).

[^gpinst]: git-nimrod, [Installing Lemon Glass Panes on a Mirror 1.1](install.md).
