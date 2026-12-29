# Shell commands for the mirror

Commands for a mirror running the lemon glass VPY image.[^gpinst] The Gen 1 counterpart is [adb commands for the mirror](../mirror-app/adb-commands.md).

## Conventions

- Commands run on the mirror over SSH unless the table says otherwise.
- Text in `<angle brackets>` is a placeholder. Replace it, brackets included.
- Risk levels:

| Risk | Meaning |
|---|---|
| None | Reads information or changes nothing persistent |
| Reversible | Changes the mirror, and the change is easy to undo |
| Destructive | Erases something. Read the linked guide first |

## Connecting

| Command | What it does | Risk |
|---|---|---|
| `ssh mirror@<mirror address>` | Opens a shell on the mirror with the `mirror` login and the password set during the flash | None |
| `http://<mirror address>:8099/status` (browser) | The kiosk's state. No passwords or keys, so it can be pasted into an issue | None |
| `http://<mirror address>:8099/log` (browser) | The kiosk's log, also safe to paste | None |

## The kiosk

Two services run it: `gp-kiosk` (the screen) and `gp-agent` (the helper on port 8099 that Home Assistant talks to).

| Command | What it does | Risk |
|---|---|---|
| `sudo systemctl restart gp-agent` | Restarts the helper. Needed after every `glass-panes set` | Reversible |
| `sudo systemctl restart gp-kiosk` | Restarts the screen | Reversible |
| `journalctl -u gp-kiosk -b --no-pager \| tail -80` | The screen service's log since boot, for an issue report | None |
| `curl -s http://127.0.0.1:8099/setup/state` | Shows the pairing code when the screen does not (kiosks before 0.1.4) | None |
| `sudo reboot` | Restarts the mirror, about 40 seconds. Never `reboot -f`: it can hang until the mirror is unplugged | Reversible |

## Settings set by hand

Most settings come from Home Assistant. These are set with `sudo glass-panes set <name> <value>`, followed by `sudo systemctl restart gp-agent`. A value is never printed back.

| Name | Values | What it does | Risk |
|---|---|---|---|
| `button_tap`, `button_double`, `button_hold` | `none`, `screen`, `reload`, `next`, `back` | What the bottom button does. Also on the mirror's device page from kiosk 0.1.4 | Reversible |
| `pairing` | `on`, `off` | `on` lets Home Assistant pair the mirror again. Then restart `gp-agent gp-kiosk` | Reversible |
| `default_brightness` | 0 to 100 | The backlight level the mirror starts with | Reversible |
| `presence_screen`, `away_brightness` | `on`/`off`, 0 to 100 | Screen follows presence. Usually set from Home Assistant | Reversible |
| `gesture_rot`, `gesture_mirror` | `0`, `90`, `180`, `270`; `on`/`off` | How the camera picture is turned for swipes | Reversible |
| `native_video` | `on`, `off` | Plays videos with mpv above the page. Switch on only if it is smoother | Reversible |
| `presence_webhook`, `alive_webhook` | a webhook id | Optional reports to a Home Assistant automation. Not needed for presence | Reversible |
| `key` | text | The mirror's control key. Pairing sets it; leave it alone otherwise | Reversible |

Never post a webhook id or the key.

## Screen and camera

| Command | What it does | Risk |
|---|---|---|
| `curl -s http://localhost:8099/brightness/80` | Turns the backlight on at 80. LemonadeMirror starts with it off | Reversible |
| `echo GP_TRANSFORM=270 \| sudo tee /etc/default/glass-panes-kiosk` then restart `gp-kiosk` | Turns an upside-down picture | Reversible |
| `sudo sh /var/lib/glass-panes/installer/mirror-linux/tools/fix-ov5645-camera.sh --check` | Says whether the camera is an OV5640 or an OV5645. Changes nothing | None |
| The same script without `--check`, then reboot | Sets up an OV5645 camera. Keeps the original files; `--undo` puts them back. Run it again after reflashing | Reversible |
| `sudo sh /var/lib/glass-panes/installer/mirror-linux/tools/fix-reboot.sh --check` | Says whether the restart fix is there. Changes nothing | None |
| The same script without `--check` | Adds the restart fix if it is missing; `--undo` removes it | Reversible |
| `sudo systemctl edit gp-agent`, add `[Service]` and `Environment=GP_CAMERA_FORMAT=yuyv422` | For "camera error": reads the picture in the other byte order | Reversible |

## Sound

The script is in `/var/lib/glass-panes/installer/mirror-linux/tools/`. An installer folder from kiosk 0.1.7 or older doesn't have it.

| Command | What it does | Risk |
|---|---|---|
| `sudo sh fix-woofers.sh --test` | Is the bass working? Plays two quiet low tones and answers PASS or FAIL. Changes nothing | None |
| `sudo sh fix-woofers.sh --check` | Plays four quiet beeps and says which amplifier got each one. Changes nothing | None |
| `sudo sh fix-woofers.sh`, then `sudo systemctl restart gp-agent gp-kiosk` | Sends sound to the woofers as well as the tweeters. `--undo` puts the original file back | Reversible |

## Installing and removing

| Command | What it does | Risk |
|---|---|---|
| `curl -fsSL https://raw.githubusercontent.com/git-nimrod/glass-panes/main/mirror-linux/get.sh \| sudo sh` | Installs or updates the kiosk. See [Update the kiosk](update-kiosk.md) | Reversible |
| `sudo sh /var/lib/glass-panes/installer/mirror-linux/install.sh --uninstall` | Removes the kiosk and leaves LemonadeMirror. See [Install the kiosk by hand](install-kiosk-by-hand.md#remove-only-lemon-glass-panes) | Reversible |

## At the bootloader and on the computer

| Command | Where | What it does | Risk |
|---|---|---|---|
| `ums 0 mmc 2` | `u-boot=>` prompt | Shares the mirror's storage with the computer as a USB disk | None |
| `sudo ./flash-mirror.sh /dev/sdX --backup-to <file>` | Computer | Copies the whole eMMC into a backup file | None |
| `sudo ./flash-mirror.sh /dev/sdX` | Computer | Writes `boot_b` and `userdata`. See [Install from Linux or macOS](install-from-linux-or-mac.md) | Destructive |
| `sudo ./flash-mirror.sh /dev/sdX --restore-from <file>` | Computer | Writes the backup back. See [Going back to stock](install.md#going-back-to-stock-android) | Destructive |

The bottom button is not a command, but it has one rule: never hold it for 5 seconds or more. That is the board's own power-off.

[^gpinst]: git-nimrod, [Installing Lemon Glass Panes on a Mirror 1.1](install.md).
