## Linux kiosk 0.1.7

Live updates, a network watchdog, tighter access and a smoother walk-up. Use it with Lemon Glass Panes 1.4.0.

### New

- **Live updates.** The kiosk tells Home Assistant about presence, audio, screen and page changes as they happen (`events`), so Home Assistant stops polling it every few seconds. The sign and the walk-up fade wait for a change too, instead of asking over and over.
- **Network watchdog** (`gp-netwatch`). It runs as root, notices a dropped connection and brings it back. It can restart the board only if you turn that on (`REBOOT_AFTER_MIN` in `/etc/default/glass-panes-netwatch`). It comes with the installer and new images, not with the kiosk's own update: run the one-line install again to get it.
- **The bottom button follows the Pane order,** a list on the mirror's page that you can set even with swipes off.
- **Walk-up fade.** When someone walks up to a mirror that's dark at level 0 with Fade in set, the backlight comes straight on and the pane fades in, instead of a grey screen brightening.
- **CPU and GPU in Diagnostics.**

### Fixes

- Only Home Assistant (with the key) can install an update. Before pairing, other devices can reach only the pairing page and the status. Requests from web pages and host names the kiosk doesn't know are refused.
- `glass-panes call "/path"` sends a local call with the key.

### Install

Press **Install** on the mirror's update entity in Home Assistant. For the network watchdog, run the one-line install from [Installing Lemon Glass Panes on a Mirror 1.1](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-linux/install.md) again.

### Known limits

- **Nothing in this release has run on a Mirror 1.1 yet.** It passes its tests, but nobody has tried it on the hardware.
- When the backlight snaps on, the LCD's black may leak a faint grey through the glass.
- A mirror reached by a DNS name outside the usual home ones (.local, .lan, .home and so on) needs its IP address.
