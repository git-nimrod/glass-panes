## Mirror app 1.4.3

Two fixes for panes the app draws itself. Use it with Lemon Glass Panes 1.4.3.

### Fixes

- **Weather fills in by itself.** If Home Assistant had no forecast yet when a pane opened, which is common right after a restart, the high and low could stay blank for half an hour. The app now asks again after a minute, then less often, until the forecast arrives.
- **Glows are no longer cut off.** The glow around status dots, light dots, the picture of someone at home and progress rings had flat edges, and the one behind album art was a hard frame.

### Also new since 1.4.1

If you skipped 1.4.2, you get its changes too ([full 1.4.2 notes](https://github.com/git-nimrod/glass-panes/blob/main/docs/release-notes/app-v1.4.2.md)):

- **Team logos load after a power cut**, when the mirror's clock starts in 1970.
- Now playing uses less of the processor.
- The app's part of **Widgets that share a spot** ([#64](https://github.com/git-nimrod/glass-panes/issues/64)) and **Refresh a picture** ([#65](https://github.com/git-nimrod/glass-panes/issues/65)). Thanks to zarif98.

### Install

On the mirror's page in the builder, update the Mirror app to 1.4.3.

### Known limits

- Both fixes were checked on one Gen 1 mirror, in a test build. The glow behind album art hasn't been seen on a mirror yet. Widgets that share a spot and Refresh a picture haven't been tried on a mirror yet.
