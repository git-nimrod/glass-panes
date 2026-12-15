## Mirror app 1.3.1

The mirror now finds Home Assistant again after its address changes, plus two drawing fixes from zarif98.

- **Home Assistant's new address reaches the mirror.** After a router restart moves Home Assistant, the loading screen says **Can't reach Home Assistant at …** instead of just loading, and Home Assistant 1.3.1 sends the mirror its new address after 2 minutes. The mirror tests the new address before it switches. Home Assistant can also make the mirror show a new pairing code (**Show a code on the mirror** under **Pair again…**), so no adb needed.
- **Today's events show on the calendar grid** ([#57](https://github.com/git-nimrod/glass-panes/pull/57)). A calendar grid with event names in the cells drew today's events in the colour meant for the number inside today's circle. On a dark pane that's black on black, so today looked empty even when it had events. Only today's number is inverted now. If you set `per_calendar` colours to work around it, you can drop them.
- **The Brightness slider stays where you put it.** A pane's own brightness is applied when the mirror switches to that pane, not again on every redraw or restart, so it no longer undoes the slider.
- **News feed summaries are smaller than their headlines** ([#60](https://github.com/git-nimrod/glass-panes/pull/60)), matching the browser player in integration 1.3.1.

### Install

On the mirror's page in the builder, update the Mirror app to 1.3.1. The address fix and the news fix also want integration 1.3.1.

### Known limits

- Video plays in software on the 2AO mirror right now. If your video is slow or stuttery, [open an issue](https://github.com/git-nimrod/glass-panes/issues/new/choose) and I'll personally reach out.
