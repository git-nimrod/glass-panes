# Keep the mirror running smoothly

The 2AO mirror has about 950 MB of memory, shared by Android, the mirror app, its browser engine and the camera. A pane that asks for more than that makes Android restart the page.

Most of it is about the 2AO mirror (Android). The VPY mirror (Linux) draws every pane in its browser and has fewer settings; see [The VPY mirror](#the-vpy-mirror).

## See what the mirror is using

- **On the mirror's page:** open **Lemon Glass Panes** in the sidebar, open the mirror's page (the gear on its chip in the top bar), and open **Diagnostics**: **Memory available**, **Mirror app memory**, how long the app has been running, and its version.
- **In Home Assistant:** the same readings are sensors on the mirror's device, under **Diagnostic**. Automations and history graphs can use them.
- **With a plain verdict:** in **Developer tools > Actions**, run `glass_panes.get_mirror_status` with the mirror's display id. Its `verdict` says **ok**, **tight** (little room above the level where Android calls memory low) or **low** (Android says memory is low right now), with the numbers.

Read them with the pane you care about on screen, since each pane uses a different amount.

## What uses the most

| Thing on a pane | Why |
|---|---|
| A [Home Assistant dashboard](dashboards.md) the app can't draw itself (HACS cards, or a dashboard Home Assistant makes up by itself) | Loads Home Assistant's whole frontend in a browser box |
| Any widget the app can't draw itself | Goes in a small browser box over its spot, which starts the browser engine |
| A [live camera](cameras.md) | Video decoding. Set it to go live only while someone is at the mirror (the default) |
| Video widgets and the [Screen player](screen-player.md) | Video decoding |
| Camera presence | A small, steady cost. **Measure what presence costs…** (below) gives the number |

## Settings that help

### Draw panes natively (the default)

From Mirror app 1.0.0, the app draws most widgets itself with Android views, which uses far less memory than the browser engine. Only a widget it can't draw goes in a browser box, and the browser's page process ends when the last box closes. From Mirror app 1.3.0, if memory stays critical for a couple of minutes, the mirror stops opening browser boxes: a widget that would need one shows **Paused to save memory** in its spot. From Mirror app 1.4.0, this happens only while less than 200 MB is free, and the widget gets its box back by itself once memory recovers (before 1.4.0: at the next pane change, and it could trip with plenty of memory free). The mirror's memory reading in **Diagnostics** says when this is happening.

This is the `native` renderer. To compare with the old way, run `glass_panes.set_mirror_renderer` with `mode: web` (every pane in the browser engine) and `restart: true`. Switch back with `mode: native`.

### Update style

On the mirror's page, **Update style** sets how often the pane redraws:

- **Live** redraws as things change.
- **Calm** gathers changes and redraws at most every 10 seconds.
- **Still (e-ink)** redraws about once a minute and stops animations.

Calm and Still give the mirror more quiet time between redraws.

### Free memory now

`glass_panes.free_mirror_memory` asks the browser engine to drop its caches, decoded pictures and unused script memory. It is safe to run at any time, for example from an automation when **Memory available** drops. While Android reports low memory, the app also does this by itself every 2 minutes.

### Browser engine settings (advanced)

`glass_panes.tune_mirror_engine` changes how the mirror's browser engine (Firefox's GeckoView) uses memory. Every setting stays as Firefox has it until you change it, and `0` puts Firefox's value back. The settings apply when the app starts again, so add `restart: true` (the screen goes blank for about half a minute).

| Setting | Effect |
|---|---|
| `keep_process` | Off (the default from Mirror app 1.0.0) lets the engine's page process end when the last browser box closes. On keeps one running, so the next browser box appears a little faster |
| `image_cache` | Decoded pictures may use 1/N of the memory, 4 to 32 (Firefox uses 4, a quarter). A higher number leaves more for the rest |
| `image_expire_s` | Seconds before a picture nobody draws may be dropped, 5 to 60 (Firefox uses 60) |
| `back_cache` | Off frees memory after a reload. The mirror never goes back a page |
| `gpu_process` | Off (the default from Mirror app 1.2.0) draws in the app's own process instead of a separate one. On the tested mirror that left about 15 MB more free with the same frame rate |
| `crash_helper` | Off (the default from Mirror app 1.2.0) leaves out Firefox's crash reporter |
| `frame_rate` | 15 to 60 frames a second. 0 is the screen's own rate |

Change one at a time and read **Memory available** before and after.

### Measure what presence costs

On the mirror's page, under **Advanced**, **Measure what presence costs…** asks first, then turns presence off for about 20 seconds, compares the memory before and after, and turns presence back on. It shows the numbers the mirror reported. The `glass_panes.measure_presence_cost` action does the same.

## Signs the mirror is short of memory

- The pane goes blank and comes back (Android restarted the page).
- **Memory available** stays near the level `get_mirror_status` calls low.
- Switching panes gets slow.
- A dashboard card in a browser box stays blank while other cards in the same view draw, with no error. On app 1.2.1 and later the mirror's memory reading in **Diagnostics** says so when Android has asked the app to free memory and the pane on screen has a browser box, and the mirror log's `engine_low_memory` line counts the browser boxes. Move that dashboard to a pane of its own.

Try, in this order: set the camera widget to go live only while someone is there, move a heavy dashboard to its own pane, choose **Calm**, run `free_mirror_memory`, and then the engine settings above. If the page still restarts, open [an issue](https://github.com/git-nimrod/glass-panes/issues/new/choose) with the **Diagnostics** readings and which pane was showing.

## The VPY mirror

The VPY mirror runs the Linux kiosk, which shows panes in Chromium. The renderer and engine settings above are for the Android app and don't apply. **Update style** works on both. Video playback is not smooth on this board yet.

All of these actions are also available to agents: [Agents and automations](agents.md). The full list of actions is in [Services and APIs](api.md).
