# Update the kiosk

The Gen 2 counterpart of the Mirror app is the Lemon Glass Panes kiosk: two services on the mirror's Linux, released as `kiosk-linux-vX.Y.Z`.[^gpinst] Updating it does not need the case open and does not reflash the image. A mirror on an older lemon glass VPY image does not need flashing again to get a newer kiosk.

| At a glance | Detail |
|---|---|
| What it does | Replaces the kiosk on the mirror with a newer release |
| Who it is for | Gen 2 owners on the lemon glass VPY image, or on LemonadeMirror with the kiosk added |
| What is needed | The mirror paired in Home Assistant. For the SSH route, the `mirror` login set during the flash |

## From Home Assistant

1. Open **Settings > Devices & services > Lemon Glass Panes** and the mirror's device.
2. When a new kiosk release exists, an update is offered. Press **Install**.

The mirror checks that the update is signed by the project's pinned release key before installing. If a new version fails to start three times, it returns to the previous one.[^gpinst]

Expected result: the update entity shows the new version, and the mirror reloads its pane.

## Over SSH

Run the install command again. It installs the newest release over the old one and keeps the settings and the pairing:

```
curl -fsSL https://raw.githubusercontent.com/git-nimrod/glass-panes/main/mirror-linux/get.sh | sudo sh
```

The by-hand version without piping a script is in [Install the kiosk by hand](install-kiosk-by-hand.md#without-piping-a-script-into-sudo).

## Verify

Open `http://<mirror address>:8099/status` from a computer on the same network. It reports the running kiosk version and contains no passwords or keys.

## Which kiosk version a feature needs

| Feature | Kiosk |
|---|---|
| Bottom button actions, guided gesture setup, wake chime, OV5645 camera tool | 0.1.4 |
| **Pair again** from the mirror's page, following a changed Home Assistant address (with integration 1.3.1) | 0.1.5 |
| OV5645 tool `--check` works on an already fixed Mirror | 0.1.6 |

## Update the Home Assistant side

The integration updates through HACS, separately from the kiosk. See [Lemon Glass Panes](../../README.md).

## Troubleshooting

| Symptom | Action |
|---|---|
| No update is offered | The integration must be 1.0.0 or newer; older versions do not recognise Linux mirrors |
| The mirror came back on the old version | The new version failed to start three times and was rolled back. Open an issue with `http://<mirror address>:8099/log` |

[^gpinst]: git-nimrod, [Installing Lemon Glass Panes on a Mirror 1.1](install.md).
