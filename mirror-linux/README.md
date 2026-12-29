# Lemon Glass Panes kiosk for Linux mirrors

The third part of this repo, kept apart from the other two (the integration in `custom_components/`, the Android app in `mirror-app/`).
It turns a mirror that already runs Linux into a Lemon Glass Panes display, here the NXP Lululemon mirror (FCC ID `VPYLBEE5HY1MW`)
running the community's LemonadeMirror port. It ships two ways: built into the **lemon glass VPY** image (made from `image/`, which flashes LemonadeMirror with the kiosk already on it), or installed over SSH on a mirror that already runs LemonadeMirror.

**Status:** released, in the lemon glass VPY image and as `kiosk-linux-v0.1.8`. Tested on a PC (including with ESPHome's own client and the project's contract checker) and on a tester's Mirror 1.1, where pairing, panes, the kiosk API check and presence worked.

## What is in here

| Path | What it is |
|---|---|
| `agent/gpagent/` | The **agent**: the control server on port 8099 and everything behind it. It speaks kiosk API 1 (`custom_components/glass_panes/schema/kiosk_api.json`), the same calls as the Android Mirror Kiosk app, so Home Assistant treats both mirrors the same. Python 3; the only extra libraries are Debian packages the installer adds. |
| `system/` | What the installer puts on the mirror: the two systemd services, the kiosk launch script (cage + Chromium, turned to portrait), the backlight permission rule, the PAM file and the update start guard. |
| `tools/kiosk_bundle.py` | Makes the release key (once) and builds + signs an update bundle (every release). |
| `tools/camera_check.py` | Run on a mirror: a guided check of how its camera does lit and dim (picture brightness, swipe frame rate, what became of each sweep). Prints numbers only. |
| `tools/fix-ov5645-camera.sh` | Run on a Mirror 1.1 whose camera never starts (no `/dev/video10`): checks whether the sensor is an OV5645 and, only then, fixes the device tree, adds a boot service that sets up the camera links, and points camhub at the OV5645. Keeps every original; `--check` only looks, `--undo` puts them back. Tested on one mirror; run it again after reflashing the image. |
| `tools/fix-woofers.sh` | Run on a Mirror 1.1 whose woofers are silent (LemonadeMirror, and lemon glass VPY images up to v1.4.1217): opens the speakers with 4 channels so both amplifiers get sound. `--check` plays four quiet beeps and reads which amplifier got each one, `--test` says PASS or FAIL for the bass, `--undo` puts the original back. Tried on one mirror so far (LemonadeMirror, Dec 29, 2026). |
| `tools/fix-reboot.sh` | Adds LemonadeMirror's restart fix when a Mirror 1.1 lacks it (fetched from their repository at a fixed commit, checked by SHA-256, kernel `6.18.60-dirty` only). `install.sh` runs it; `--check` only looks, `--undo` removes what it added. Not yet run on a mirror. |

| `get.sh` | The one-line install: finds the newest kiosk release, checks the download against its `SHA256SUMS` and runs `install.sh`. |
| `install.sh` | The installer, run on the mirror over SSH. |

## What the agent does

| Part | Calls | How, on Linux |
|---|---|---|
| Status, pairing, diary, recovery | `/status`, `/pair`, `/log`, `/recovery`, `/reload`, `/alive` | Ported from the Android app. A page that never beats or goes quiet gets the kiosk restarted, with growing waits |
| Screen light | `/brightness/<n>`, `/screen/on`, `/screen/off` | `/sys/class/backlight/backlight` (0-100) |
| Presence | `/presence/*` + the presence webhook | The camera (`/dev/video10`, shared by LemonadeMirror's camera hub) shrunk to a 16 x 12 brightness grid; numbers only, never a picture |
| Speaker | `/audio/*` | mpv over its control socket, on ALSA |
| Music Assistant player | `/music`, `/music/on`, `/music/off` | The Open Home Foundation's `sendspin daemon` (Sendspin, Music Assistant's own synced protocol), in its own venv in `/opt/sendspin` (`sudo sh install.sh --music`). The agent starts and stops it and reads its log lines; off by default |
| Checks | `/mic/test`, `/bluetooth/test` | `arecord` (loudness numbers only), `bluetoothctl` (counts only) |
| Still alive | the alive webhook | The Android app's message and timing |
| Native video | `/video/*` | mpv as a second window in cage, above the page. **Off by default** (the page plays videos itself); switch it on only if it is smoother |
| Self-update | `/update`, `POST /update/install` | Home Assistant sends a signed bundle; the mirror checks the signature against the pinned release key, unpacks it into its own version folder and switches. The start guard switches back after three failed starts |
| Bluetooth proxy, voice, wake word | `/esphome/*`, `/voice/test`, `/wake/selftest`, port 6053 | ESPHome's own protocol, encrypted (Noise), with the zero-key handover, as the Android app. Bluetooth through BlueZ (`bleak`), the mic through `arecord`, the wake word through `pymicro-wakeword`, found by Home Assistant through avahi. All off until switched on from Home Assistant |
| The bottom button | `/button` | tap / double / hold can show the next or previous pane, switch the screen or reload the page (set from the mirror's device page in Home Assistant); every press also fires the display's Gesture event (`button_tap`, `button_double`, `button_hold`) |
| The mic sign | `/sign` | The player asks every second and shows a dot / "Listening…" / "Thinking…" itself |

`/status` lists under `capabilities` only what this mirror has (a missing program or library means that part isn't offered);
any other call answers `404 {"ok":false,"error":"not found"}`. Check a mirror with
`python mirror-app/tools/check_kiosk_contract.py http://<mirror>:8099`.

## Settings you set by hand

The Android app takes these from `adb ... --es`; here, on the mirror over SSH, then restart the agent (a value is never printed back):

```
sudo glass-panes set presence_webhook <webhook id>
sudo systemctl restart gp-agent
```

Names: `presence_webhook`, `alive_webhook`, `key`, `pairing` (`on` lets Home Assistant pair it again),
`native_video` (`on`/`off`), `default_brightness` (0-100), `button_tap` / `button_double` / `button_hold` (`none`, `screen`, `reload`, `next`, `back`),
`presence_screen` (`on`/`off`), `away_brightness` (0-100), `gesture_rot` (`0`, `90`, `180`, `270`), `gesture_mirror` (`on`/`off`).
What each one does: [Settings you set by hand](../docs/mirror-linux/install.md#settings-you-set-by-hand).
The Bluetooth proxy, voice and wake word are switched from Home Assistant, like on the Android mirror.

The wake word needs one library that isn't a Debian package: `sudo pip install --break-system-packages pymicro-wakeword`. Without it
the mirror still does voice (started from Home Assistant) but not the wake word.

## Installing

On a Mirror 1.1 running LemonadeMirror, over SSH:

```
sudo apt-get install -y curl && curl -fsSL https://raw.githubusercontent.com/git-nimrod/glass-panes/main/mirror-linux/get.sh | sudo sh
```

The whole guide (what you need first, pairing, updates, undoing it) is [Installing Lemon Glass Panes on a Mirror 1.1](../docs/mirror-linux/install.md).
Releases are tagged `kiosk-linux-vX.Y.Z`, always as pre-releases, separate from the integration and the Android app. Home Assistant
sends a mirror its updates as a signed bundle, and the mirror only installs bundles signed with the key in `release-key.pub`.
