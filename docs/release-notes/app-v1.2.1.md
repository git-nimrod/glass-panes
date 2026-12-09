## Mirror app 1.2.1

The app side of the two widget fixes in [v1.2.1](v1.2.1.md), plus a voice fix for Home Assistant 2026.12 and better screen captures.

- **Voice works again on Home Assistant 2026.12** ([#35](https://github.com/git-nimrod/glass-panes/issues/35)). The wake word fired and the mirror showed Listening, but Home Assistant never heard a word and gave up after 15 seconds. 2026.12 started reading a volume setting the app never sent, took it as zero, and turned all the mic audio into silence. The app now sends it with every conversation.
- **The ESPHome link stops dropping every 90 seconds** ([#35](https://github.com/git-nimrod/glass-panes/issues/35)). While the mirror was busy sending (Bluetooth proxy data, mic audio), Home Assistant sent nothing back, and the app took that silence as a dead connection. It now pings Home Assistant when things go quiet, the way ESPHome devices do.
- **Screen captures include browser boxes** ([#33](https://github.com/git-nimrod/glass-panes/issues/33)). They used to come out white. If a box doesn't answer within 3 seconds, the capture fills it with the box's background and the words "browser box (not captured)" instead of waiting forever.
- **Script errors in browser boxes go in the mirror's log** as `island_error`, with the widget's id, at most 5 per box. Read them with **Show log…** on the mirror's page ([#34](https://github.com/git-nimrod/glass-panes/issues/34)).
- **The memory reading says when a browser box is at risk** ([#32](https://github.com/git-nimrod/glass-panes/issues/32)). The app now reports Android's last "free memory" level and how many browser boxes are on screen, and the `engine_low_memory` log line names the browser boxes too.
- Entity value's new **Keep line breaks** option draws one line per line break in the value, the same as the web player. Without it a value stays on one line, like 1.2.0.
- A sports final stays on screen until noon the next day (or 18 hours after the start, if that's later) instead of disappearing 18 hours after the game started.

### Install

Update the integration to 1.2.1 first. Then, on the mirror's page in the builder, update the Mirror app to 1.2.1.

### Known limits

- Video plays in software on the 2AO mirror right now. If your video is slow or stuttery, [open an issue](https://github.com/git-nimrod/glass-panes/issues/new/choose) and I'll personally reach out.
- The same voice fix is in the Linux kiosk's code for the Mirror 1.1, but it ships with the next Linux kiosk release, not this one.

- With an integration older than 1.2.1, the builder has no Keep line breaks switch, so there's nothing for the app to draw differently.
