## Linux kiosk 0.1.5

The Mirror 1.1 finds Home Assistant again after its address changes. Use it with Lemon Glass Panes 1.3.1.

### New

- **Home Assistant's new address reaches the mirror.** If a router restart gives Home Assistant a new IP, the mirror used to show Chromium's error page. Now it stays on the start-up screen and says **Can't reach Home Assistant at …**, and after 2 minutes Home Assistant sends it the new address. The kiosk switches only once the page loads from there.
- **Show a code on the mirror.** Home Assistant's **Connection > Pair again…** can make the mirror show a new pairing code, so you don't need SSH for `glass-panes set pairing on`.

### Install

Press **Install** on the mirror's update entity in Home Assistant, or run the one-line install from [Installing Lemon Glass Panes on a Mirror 1.1](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-linux/install.md) again.

### Known limits

- Not tried on a Mirror 1.1 yet.
