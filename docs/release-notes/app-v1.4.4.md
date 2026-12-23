## Mirror app 1.4.4

For the Gen 1. Use it with Lemon Glass Panes 1.4.4.

### Fixes

- **Custom widgets come back when the screen wakes.** They could stay black until you tapped the screen ([#66](https://github.com/git-nimrod/glass-panes/issues/66)). Thanks th1nkd1fferent for the report.
- **Reload page** now reloads custom widgets too.
- **A Gen 1 that starts with Wi-Fi off turns it back on by itself.** It could sit on Waiting for Wi-Fi forever.

### Efficiency

- **The mirror does less while the screen is dark.** Videos, radar and animations stop, and the clock and sensors are checked once a minute instead of every second. It all updates when the light comes back. A camera set to always live keeps running.
- **Panes only redraw for the entities they use.**
- **Status checks are cheaper.** The app measures its memory once a minute at most, instead of nearly every time it's asked.

On my mirror, drawing panes in the dark went from about 3.6 seconds of processor time every five minutes to under 0.2.

### Testing

I've been running most of this on my Gen 1, and moving panes start again after the screen goes dark. I haven't tried the Wi-Fi fix on a mirror yet.

### Install

On the mirror's page in the builder, update the Mirror app to 1.4.4. Update the integration too, because the fix for controls going unavailable is in there.
