## Mirror app 1.4.1

A fix for the Screen switch on Gen 1, and the last bits of the 1970 clock fix. Use it with Lemon Glass Panes 1.4.1.

### Fixes

- **The screen stays off when you switch it off** ([#63](https://github.com/git-nimrod/glass-panes/issues/63)). With Android's stock Swipe lock screen, the screen lit again 10-100 ms after going dark, because the app kept telling Android to turn the screen on and the lock screen's rotation made Android act on it. The app now drops that request just before it switches the screen off, and if the screen still lights within 3 seconds, it switches it off once more. Thanks to th1nkd1fferent, who tracked down the cause.
- **Home Assistant sees every screen change.** The app counts each time Android turns the screen on or off, so even a wake that lasts a moment reaches Home Assistant right away. Each of those quick wakes is written to the mirror's log (`screen_woke`).
- **Clock behind Home Assistant** ([#62](https://github.com/git-nimrod/glass-panes/issues/62)). When the mirror starts in 1970 and the app may not set the clock, the mirror's status now says how far behind it is, and Home Assistant shows it as a sensor. The weather effects' season also uses Home Assistant's time now. Thanks to zarif98 for the report.

### Install

On the mirror's page in the builder, update the Mirror app to 1.4.1.

### Known limits

- Tried on one Gen 1 mirror, where the screen lit 1.3 seconds after going off before this fix. If yours still comes back on, set **Settings > Security > Screen lock** to **None** on the mirror; that stops it for sure.
- The browser box and pictures fetched over https still see Android's own clock until Android's time sync catches up.
