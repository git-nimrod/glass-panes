## Linux kiosk 0.1.3

Voice fixes for the Mirror 1.1, the same ones the Android app got in 1.2.1 and 1.2.2. No integration update needed. If you use voice on the mirror, grab this one.

### What changes

- **Home Assistant 2026.12 can hear you again** ([#35](https://github.com/git-nimrod/glass-panes/issues/35)). On 2026.12 the wake word fired, then nothing: the run sat there and gave up after 15 seconds. HA 2026.12 started reading a volume setting from the mirror that the kiosk never sent, so it read it as zero and turned everything you said into silence. The kiosk now sends normal volume with every request.
- **No more dropped connection every 90 seconds while voice or Bluetooth is on.** Home Assistant only checks in when it hasn't heard from the mirror, and a mirror that's streaming audio or Bluetooth is never quiet, so the kiosk gave up waiting and reconnected. It now checks in itself after 30 quiet seconds.
- **The assist satellite goes back to idle after it answers** ([#37](https://github.com/git-nimrod/glass-panes/issues/37)). After a spoken answer, the mirror's assist satellite entity stayed on "responding" until something else poked it. Home Assistant waits for the mirror to say the answer is done playing, and the kiosk only said that after announcements. Now it says it after every answer, so automations watching the satellite see it go back to idle.

### Install

Press **Install** on the mirror's update entity in Home Assistant, or run the one-line install from [Installing Lemon Glass Panes on a Mirror 1.1](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-linux/install.md) again.

### Known limits

- I haven't run these fixes on a Mirror 1.1 with HA 2026.12 yet. The Android app has the same fixes. If voice still doesn't work for you, [open an issue](https://github.com/git-nimrod/glass-panes/issues/new/choose).
- Everything listed under Linux kiosk 0.1.0's known limits still applies.
