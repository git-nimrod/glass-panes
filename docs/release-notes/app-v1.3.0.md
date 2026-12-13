## Mirror app 1.3.0

The 2AO mirror app catches up with integration 1.3.0. It draws more widgets natively, uses less memory, and can be a Music Assistant speaker.

### New

- **Music Assistant player.** Turn on the mirror's **Music Assistant player** switch and Music Assistant plays to it as one of its own speakers, in sync with the others (Sendspin). Needs Music Assistant 2.10.7 or newer. Home Assistant 2026.11 or newer pairs the two by itself.
- **More widgets drawn natively.** Weather particles, the Home Assistant card widget, and HACS cards Vitro has no native version of now run in up to 4 small browser islands per mirror instead of sending the whole pane to the web player. Vitro is updated to Glassworks main (`e4592a4`). Thanks to Eduardo (aguilaair) and Glassworks.
- **Your own wake word.** One microWakeWord model of your own next to Okay Nabu, Hey Jarvis and Hey Mycroft. The app runs it once to check it before keeping it. Thanks to zarif98 ([#54](https://github.com/git-nimrod/glass-panes/issues/54)).
- The calendar grid's rolling week start and the gap under today's circle are drawn natively too (zarif98, [#41](https://github.com/git-nimrod/glass-panes/pull/41), [#42](https://github.com/git-nimrod/glass-panes/pull/42)).

### Fixes

- **Less memory on a Gen 1.** The lily pond decodes smaller pictures, there's one picture loader instead of several, and a few leaks are fixed. When memory stays critical, widgets in a browser box show as paused until it recovers.
- **Stuck on the lemon logo:** an address with a dot at the end (`http://<ip>.:8123`) works now.
- The pairing screen shows the mirror's address as soon as Wi-Fi is up.
- A wide pane gets handed to the web player instead of being drawn wrong.

### Install

On the mirror's page in the builder, update the Mirror app to 1.3.0. Use Lemon Glass Panes 1.3.0 for the new switches and settings.

### Known limits

- Video plays in software on the 2AO mirror right now. If your video is slow or stuttery, [open an issue](https://github.com/git-nimrod/glass-panes/issues/new/choose) and I'll personally reach out.
