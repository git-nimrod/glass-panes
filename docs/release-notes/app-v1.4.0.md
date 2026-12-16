## Mirror app 1.4.0

Fewer calls, faster recovery after a power cut, and an end to "Paused to save memory" on a mirror with plenty free. Use it with Lemon Glass Panes 1.4.0.

### New

- **Live updates.** The app tells Home Assistant about presence, audio, screen and page changes the moment they happen (`events`), so Home Assistant stops polling it every few seconds.
- **Network watchdog.** The app notices a dropped connection, reconnects, and turns Wi-Fi off and on if it has to. As soon as the network is back the pane is drawn again; on the tested mirror the pane now shows 0.6 s after Wi-Fi comes up, where it used to wait up to 48 s.
- **Walk-up fade.** At level 0 with Fade in set, the screen comes on and the pane fades in from black. Because Android won't dim the backlight below about 4 %, a pane at level 0 is now hidden instead of showing faintly.
- **Request counts** in the mirror's Diagnostics, per path, so you can see what talks to the mirror.

### Fixes

- **Right time after a power cut.** If the mirror starts with its clock wrong (it can come up in 1970 when Wi-Fi is slow), it now takes the time from Home Assistant, so clocks and calendars on the pane are right.
- **"Paused to save memory" only when memory is really low,** and paused widgets come back by themselves.
- **Every font weight is drawn natively.** Thin (100) and extra-bold (800, 900) text no longer opens a browser box. On the tested mirror the Commute pane went from 326 MB to 71 MB.
- **Less work every second.** The pane is laid out once a minute instead of every second, and entity changes are drawn together every 250 ms.
- Requests from web pages and host names the mirror doesn't know are refused, and the control key can come in a header.

### Install

On the mirror's page in the builder, update the Mirror app to 1.4.0. It wants integration 1.4.0 for the live updates; with an older integration it works as 1.3.2 did.

### Known limits

- The walk-up fade hasn't been watched by eye yet: the backlight may show a faint grey through the glass for a moment before the pane fades in.

- After a browser box closes, the browser engine keeps its memory until the app restarts.
- An image that has the app built in can't let an update set the system clock (Android only gives a built-in app the permissions its first copy asked for), so 1.4.0 draws Home Assistant's time on its panes instead. The mirror's own clock stays wrong until Android's time sync catches up, and until then pictures fetched over https (like a weather radar) can fail.
