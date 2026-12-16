# Mirror app API: the control server and the presence webhook

The Mirror Kiosk app talks to the outside world in two ways:

1. A **control server** on the mirror (port 8099) that Home Assistant, a script or a browser can call.
2. A **presence webhook**: the app calls *Home Assistant* when someone is in front of the mirror.

To call the mirror from a Home Assistant automation, start at [Calling the control server from Home Assistant](#calling-the-control-server-from-home-assistant). Sections 0 to 3 are the reference for people writing a kiosk or a client.

For the Home Assistant side (services, the web API and the websocket API of the integration), see [../api.md](../api.md) and [../agents.md](../agents.md). Everything here uses plain HTTP on your home network. No pictures are sent; camera presence sends only numbers.

`esphome` (0.13.0+) is the `/esphome` document above.

---

## 0. The kiosk API contract (kiosk API 1)

The control server is a **contract** that any kiosk can implement: this Android app on the Qualcomm board, or a Linux kiosk on another board. If a kiosk speaks this contract, Home Assistant, the player and the builder treat it the same. The machine-readable copy is [`custom_components/glass_panes/schema/kiosk_api.json`](../../custom_components/glass_panes/schema/kiosk_api.json).

**Rules for every call:** port 8099, HTTP `GET`, JSON answers with `Content-Type: application/json`, `Access-Control-Allow-Origin` only for the paired player page, the `?key=` rule and the `400` / `403` / `404` errors described in section 1. A call a kiosk does not have answers `404 {"ok":false,"error":"not found"}`.

**`/status` must have:** `ok` (true), `app`, `version`, `platform` (`android` or `linux`), `board` (1 to 40 lowercase letters, digits, `_` `.` `-`, for example `msm8916`; `unknown` if the kiosk can't tell), `kiosk_api` (`1`), `capabilities` (the names below that this kiosk has, required ones included), `page_ok` and `uptime_s`. Everything else in the `/status` section below is optional.

**Required** calls are on every kiosk. **Optional** ones are there only when the kiosk lists their name in `capabilities`; Home Assistant and the player check that list before using them (for example, with no `video` the player plays a video in the page itself, and with no `screen` there is no Screen switch). A kiosk too old to send `capabilities` (the Android app before 0.13.0) is taken to be the Android app of its version.

| Name | | Paths | What it is |
|---|---|---|---|
| `status` | Required | `/status` | Everything about the kiosk in one document |
| `reload` | Required | `/reload` | Load the player page again |
| `log` | Required | `/log` | The kiosk's diary, kept across power cycles |
| `pair` | Required | `/pair` | Set the kiosk up from the code on its screen |
| `brightness` | Required | `/brightness/<n>` | Backlight 0 to 100, or `default` |
| `screen` | Optional | `/screen`, `/screen/on`, `/screen/off` | Screen on or off while the network stays up |
| `presence` | Optional | `/presence`, `/presence/on`, `/presence/off`, `/presence/tune`, `/presence/size` | Camera presence, numbers only |
| `video` | Optional | `/video/start`, `/video/stop` | A looping video played natively above the page |
| `camera` | Optional | `/camera/start`, `/camera/stop` | *(app 1.0.0)* A live camera picture played natively above the page, in a widget's box |
| `audio` | Optional | `/audio`, `/audio/play`, `/audio/pause`, `/audio/resume`, `/audio/stop`, `/audio/seek`, `/audio/volume` | The kiosk's own speaker |
| `recovery` | Optional | `/recovery`, `/recovery/tune` | Settings for getting unstuck and the still-alive message |
| `front` | Optional | `/front` | Bring the page back over another app's screen (0.13.1+) |
| `screen_capture` | Optional | `/screen/capture` | A picture of what the screen shows now (PNG), never the camera, kept nowhere (1.0.0+) |
| `presence_external` | Optional | `/presence/external` | Home Assistant's own presence sensor (chosen per display, none by default) says someone is there: `/presence/external?on=1|0`. It counts exactly as the camera seeing someone and lasts 15 minutes unless said again, so it never sticks on. `/presence` reports `external`. The Android app (test builds of 1.0) |
| `presence_zone` | Optional | `/presence/tune` | *(app 1.1.0)* Parts of the camera's view that do not count, for presence and for swipes: `zone_floor`, `zone_top`, `zone_left`, `zone_right` (0 to 45 per cent of the upright picture each) and `tall=0|1` (presence turns on only for movement that reaches head height). The `/presence` settings gain those, `head_line` (thousandths of the picture's height from the top, measured by `/gesture/setup`; 0 = not measured) and `low_ignored` (movements `tall` turned away). |
| `swipes` | Optional | `/presence/tune`, `/gesture`, `/gesture/swipes` | Swipe between panes: a quick sideways sweep of a hand (seen as motion only) shows the next pane (a sweep to the person's left) or the one before. `/presence/tune?swipes=1|0` turns it on or off; `/gesture/swipes?panes=a,b,c` sets the panes it steps through (empty: all). The kiosk changes the display's pane selector itself with its own login. Presence settings report `swipes` and `swipe_panes`. The Android app (test builds of 1.0) |
| `gesture_tuning` | Optional | `/gesture/tune` | Swipe tuning: arm sweeps and hand flicks each on or off (`arms=0|1`, `hands=0|1`; both off is refused), how far and fast a sweep must be (`sensitivity=low|normal|high`), and how the camera picture is turned (`rot=0|90|180|270`, `mirror=0|1`). Remembered. Answers the `/gesture` JSON with `tuning`; `/status` carries the same block as `gesture` (1.0.0+, the Linux kiosk) |
| `/gesture/setup` | one of `start`, `stop`, `forget` (each `=1`), or none to read | *(app 1.0.0)* The guided gesture setup on the mirror's own screen. `start` needs presence running and no setup running (409 otherwise); while it runs, swipes never change the pane. When it finishes it saves the camera turn, mirroring and how far and fast a sweep must be (`tuning` gains `arm_travel`, `arm_ms`, `hand_travel`, `hand_ms`; null = built-in), switches swipes on, and shows the result for 12 s. Answers the /gesture JSON; its `setup` block has `state` (`idle`, `running`, `done`, `failed`, `stopped`), while running `step`, `step_index`, `steps`, `count`, `target`, `seconds_left`, and always `sessions`, `samples`, `fitted` and `last` (the last result: `ok`, `problem`, `caught_arm` of `arms`, `caught_hand` of `hands`, the fitted numbers, `skipped` steps). |
| `gesture_setup` | Optional | `/gesture/setup` | Gesture setup led by the kiosk's own screen: `start=1` shows it (stand still, then ten arm sweeps towards the person's left and ten towards their right, then ten hand flicks each way, which end early when none come), `stop=1` ends it with nothing saved, `forget=1` drops every sample and fitted number. Kept as numbers only (kind, direction, travel, time, looks, changed squares, height; never a picture); every setup adds to the same pool. Answers the /gesture JSON with its `setup` block. The Linux kiosk has only the one-sweep-at-a-time setup (`step=`, `keep=1`, `redo=1`, `finish=1`) and refuses `place`, `mark` and `skip`. |
| `gesture_zone` | Optional | `/gesture/tune`, `/gesture/looks`, `/gesture/strokes` | *(app 1.1.0)* `/gesture/looks?from=N` and `/gesture/strokes` read the swipe detector's black box, kept in memory only and numbers only: the motion numbers it was given look by look (the last ten minutes, up to 400 rows a call; `next` says where to ask again), and what became of each stroke that went half way (`swipe`, or the first rule that turned it away). Never a picture. From app 1.1 hand flicks are no longer looked for: `hands` on `/gesture/tune` is accepted and ignored, and `arms=0` is refused. More swipe settings: the gesture zone (`band=50..100`, the middle part of the picture's width a sweep must begin in, 80 by default; `close=0|1`, only sweeps big enough to be made near the mirror, on by default), swipes up and down (`updown=off|event|panes|both`, off by default; `updown_panes=a,b,c`), how a pane change looks in the native renderer (`transition=none|fade|slide`) the arrow shown when a swipe is taken (`arrows=0|1`), and the pose check (`pose=0|1`: a swipe counts only when one look of a body-outline model finds someone standing close and in the middle; `/gesture/setup` measures the person and switches it on, and the `/gesture` JSON gains a `pose` block of counts). The kiosk also tells Home Assistant each swipe it takes (`POST /api/glass_panes/displays/<id>/gesture`). From app 1.1 `/gesture/setup` is one sweep at a time: after `start=1`, `step=<gesture>` picks the gesture to teach (`arm_left`, `arm_right`, `up`, `down`, `hand_left`, `hand_right`), the kiosk waits for stillness, records one sweep and holds it until `keep=1` or `redo=1` (a hand raised to the head also keeps it), and `finish=1` fits what was kept and saves it. The kiosk's screen shows the person as a stick figure drawn from body points only, and the camera runs at its quickest frame rate while the setup is open. `place=<spot>` starts a place step (`spot`: how to stand; `swipe_left`, `swipe_right`, `swipe_far`: the edges of where swipes should work; `presence_left`, `presence_right`: the sides of where presence should notice), answered by `mark=1` (also a hand raised to the head) or `skip=1`; a mark is saved at once. |
| `pane_fade` | Optional | `/light` | *(Mirror app and Linux kiosk, next release)* `/light` answers `{dark, fade_ms, lit}`. With `wait=<seconds, up to 25>&dark=0|1&lit=<n>` the call is held until dark or lit differs from what it sent (else until the wait ends), so the player on the kiosk makes about one call per 25 s at rest: it keeps the pane hidden while dark and fades it in from 0 to 100 % over the Fade in time when the light comes back. When someone walks up to a dark screen (away level 0) with Fade in set, the kiosk puts the light straight on at the level asked for and counts it in `lit`; from a lit away level the light still rises over the fade time. Open to the player page on the kiosk without the key |
| `presence_screen` | Optional | `/presence/tune` | The kiosk lights its own screen when the camera sees someone and dims it to an away level after the hold time, with no Home Assistant round trip (`/presence/tune?screen=1&away=<0-100>`); `/status` then keeps `brightness` (the level asked for) apart from `brightness_now` (what the screen shows). The Android app (1.0.0+) and the Linux kiosk |
| `display_fix` | Optional | `/display/fix` | Board-specific display clean-up |
| `rotation` | Optional | `/rotation/<value>` | Turn the kiosk's own picture |
| `mic_test` | Optional | `/mic/test` | How loud the microphone hears, numbers only |
| `bluetooth_test` | Optional | `/bluetooth/test` | Whether a Bluetooth radio works, counts only |
| `engine` | Optional | `/engine`, `/engine/tune`, `/engine/minimize`, `/renderer` | Memory switches for the kiosk's browser engine (they apply at the next start), and a "free what you can now" call |
| `app_update` | Optional | `/update`, `/update/install`, `/update/rollback` | The kiosk installs a newer version of itself that Home Assistant sends, and goes back to the last one that ran well (1.0.0+) |
| `cast` | Optional | `/cast`, `/cast/play`, `/cast/pause`, `/cast/resume`, `/cast/stop`, `/cast/seek`, `/cast/volume`, `/cast/fcast` | A video, song or picture full screen over the pane (Home Assistant's Screen media player), and FCast casting from phones on TCP port 46899, off until `/cast/fcast?on=1` (1.0.0+, the Linux kiosk) |
| `boot_screen` | Optional | `/boot/screen` | *(app 1.2.0)* The start-up screen: `/boot/screen?logo=1` or `logo=0` shows or hides the lemon tree logo above the loading bar (remembered; on by default). Without `logo=` it only reads the setting. Words show only when a start-up step is slow. `/status` reports `boot_screen: {logo}` |
| `music_player` | Optional | `/music`, `/music/on`, `/music/off` | *(app 1.3.0, Linux kiosk 0.1.4)* A Music Assistant player on the mirror (Sendspin): Music Assistant plays to it as one of its own speakers, in step with its other Sendspin speakers. `/music/on?name=Hall%20mirror` starts it (remembered; off by default) under the name Music Assistant lists it as, `/music/off` stops it, `/music` only reads it. The player finds Music Assistant itself and dials out; the mirror opens no port for it. Home Assistant 2026.11 and later hands Music Assistant its pairing token over the mirror's encrypted ESPHome connection, so the ESPHome server runs while it is on. `/status` reports `music: {on, state, paired, server, volume, status}`, never a key or a token |
| `page_address` | Optional | `/page/address` | *(app 1.3.1, Linux kiosk 0.1.5)* The Home Assistant address the page loads from. `/page/address` reads `{origin, cant_reach_s}` (also in `/status` as `page_address`). `/page/address?origin=http://192.0.2.20:8123`, only from Home Assistant with the key, moves the page there when Home Assistant's address changed: only the scheme, host and port change (the path and the display stay), only while the page is not loading, and only after the mirror loaded the page from the new address once (else 409 with the reason). The mirror then restarts on it. Home Assistant sends this by itself once the page has failed for 2 minutes |
| `pair_again` | Optional | `/pair/open` | *(app 1.3.1, Linux kiosk 0.1.5)* Pair again without a cable: `/pair/open`, only from Home Assistant with the key, makes a paired mirror show a new pairing code (the builder's **Show a code on the mirror**). The code still pairs it; the old login and key keep working until the new pairing replaces them |
| `key_header` | Optional | none | *(app 1.4.0, Linux kiosk 0.1.7)* The key can go in the `X-Glass-Panes-Key` header instead of `?key=`, and `/pair` takes the login in `X-Glass-Panes-Token` and the new key in `X-Glass-Panes-Key`. Home Assistant uses the headers when the mirror lists this; `?key=` still works for now |
| `events` | Optional | `/events` | *(app 1.4.0, Linux kiosk 0.1.7)* Wait for a change instead of asking every few seconds. `/events?since=N&wait=S` (S up to 25 seconds, N the `seq` of the last answer, 0 the first time) answers as soon as something changed: `{"ok":true,"seq":7,"changed":["presence"],"topics":{"presence":7,"audio":3,"screen":1,"page":2}}`. Subjects: `presence`, `audio`, `screen` (the Screen player and screen on or off), `page`, and `sign` on the Linux kiosk. Read `/presence`, `/audio`, `/cast` or `/status` for the new values. The Linux kiosk also holds `/sign?since=N&wait=S` the same way. At most 3 calls wait at once on the Android app |
| `button` | Optional | `/button` | *(Linux kiosk 0.1.4)* A physical button, the Gen 2 mirror's bottom button: `/button?tap=next&double=screen&hold=reload` sets what a tap, a double press and a hold do on the mirror (`none`, `screen` on/off, `reload` the page, `next` or `back` pane; remembered; each `none` by default). Without arguments it only reads them. Every press is also reported to Home Assistant as the display's Gesture event (`button_tap`, `button_double`, `button_hold`) with the display's own login. `/status` reports `button: {connected, last_event, last_report, tap, double, hold}` |
| `esphome` | Optional | `/esphome`, `/esphome/lock/on`, `/esphome/lock/off`, `/esphome/key/forget` | An ESPHome-style server on port 6053 for the Bluetooth proxy and voice (section 3) |
| `bluetooth_proxy` | Optional | `/esphome/bt/on`, `/esphome/bt/off` | Bluetooth proxy for Home Assistant, off by default |
| `voice` | Optional | `/esphome/voice/on`, `/esphome/voice/off`, `/voice/test` | The kiosk's mic and speaker as a Home Assistant voice assistant, off by default |
| `wake_word` | Optional | `/esphome/wake/on`, `/esphome/wake/off`, `/wake/selftest` | Listen for a wake word on the kiosk itself, off by default; needs voice |
| `wake_chime` | Optional | `/esphome/chime/on`, `/esphome/chime/off` | A short sound when the wake word is heard, on by default (Linux kiosk 0.1.4) |
| `custom_wake_word` | Optional | `/wakeword`, `/wakeword/custom`, `/wakeword/custom/forget` | One custom wake word (a microWakeWord model Home Assistant sends) next to the bundled ones |

The Android app (0.13.0 and later) lists all of them, except `app_update`, which it lists only when it can install by itself (the app built into the 2AO image, from mirror-android-3 on). Paths, parameters and answers are in section 1; a kiosk on another board answers in the same shapes.

**Three player endpoints that differ by kiosk:**

- `/sign` (Linux kiosk only; the Android app answers 404) answers `{"ok":true,"sign":"off|mic_open|listening|thinking"}`. The player asks it every second and shows the microphone sign itself (a dot while the mic listens for the wake word, "Listening…" and "Thinking…" during a turn). A 404 stops the asking at once.
- `/alive?pane=&want=` is the player's heartbeat every 30 seconds (both kiosks have it): which pane is showing and which one was asked for. Only the page on the device itself may call it. From player 1.2.0 on, once per pane it also carries the measured frame rate (`fps`, `p95`, `worst`, `fps_pane`), which the Android app writes to its log as `pane_fps`.
- `/frames?island=&fps=&p95=&worst=&fps_pane=` (Android app 1.2.0 and later): a browser box the app opened for one widget sends its frame rate here once, since it has no heartbeat. Logged as `island_fps`. Only the device itself may call it.

**Updates for a Linux kiosk.** Its releases are tagged `kiosk-linux-vX.Y.Z` (always pre-releases, like `app-v…`), with one file, `glass-panes-kiosk-linux-vX.Y.Z.tar`: a bundle of `payload.tar.gz` and its Ed25519 signature `payload.sig`. Home Assistant sends it to `/update/install?sha256=` exactly as it sends an APK, and the kiosk installs it only if the project's release key, pinned on the mirror, signed it.

**Check a kiosk against the contract.** [`mirror-app/tools/check_kiosk_contract.py`](../../mirror-app/tools/check_kiosk_contract.py) needs only Python 3:

```
python mirror-app/tools/check_kiosk_contract.py http://<kiosk address>:8099 --key <key>
```

It reads `/status`, calls the read-only paths of every listed capability, checks that unlisted ones answer 404, and says in plain lines what passes and what doesn't. It changes nothing on the kiosk unless you add `--write` (then it also calls `/reload` and `/brightness/default`).

---

## 1. The control server

`http://<mirror address>:8099/<path>`

- Every call is an HTTP **GET**. Every answer is JSON with `Content-Type: application/json`. Only the paired player page gets `Access-Control-Allow-Origin` (set to its own origin); a page from any other site gets `403`.
- **Key.** If you set one (`--es key '<password>'`, see [adb-commands.md](adb-commands.md)), calls from **other devices** must send it in the `X-Glass-Panes-Key` header (`key_header` capability), or add `?key=<password>` (older kiosks; still accepted). On the mirror itself only the player page and `/alive`, `/status`, `/sign`, `/video/stop` and `/brightness/<n>` skip it. A wrong or missing key gets `403 {"ok":false,"error":"bad key"}`.
- **Before pairing** (no key yet), other devices may call only `/pair`, `/status` and `/` (Linux kiosk 0.1.7; the app already did).
- **Host name.** The address you call must be an IP address, `localhost`, or a home-network name: one word, or ending in `.local`, `.lan`, `.home`, `.home.arpa`, `.internal` or `.localdomain`. Any other name gets `403` (app 1.4.0, Linux kiosk 0.1.7). This stops a web page from pointing its own name at the mirror (DNS rebinding). If you reach the mirror by another DNS name, use its IP address.
- **No key is set by default.** Until you set one, anyone on your home network can change brightness, play video and switch presence. It never exposes camera pictures. Keep the mirror on a network you trust.
- Errors: `400` for a bad value (with a short reason), `403` for a bad key, a foreign web page or address name, or a call before pairing, `404 {"ok":false,"error":"not found"}` for an unknown path.

### Endpoints

| Path | Parameters | What it does | Success answer |
|---|---|---|---|
| `/` or `/status` | none | Everything about the app in one document (below) | the status JSON |
| `/reload` | none | Loads the player page again | `{"ok":true}` |
| `/front` | none | 0.13.1+. Brings the page back to the front if another app's screen has covered it (a camera app that opens itself at boot, say), and puts the app's own rotation back. The page keeps running, nothing reloads. To have the app do this by itself, see `reclaim_front` under `/recovery/tune` | `{"ok":true,"was_in_front":false}` |
| `/pair` | `code`, and `url`, `token`, `key` (or `check=1` instead of those) | 0.12.0+. Sets the mirror up from the six-digit code on its screen. Works only while the mirror has no page address yet, or after `--es pair 1`; needs no key (the code is the credential: five wrong tries lock it for a minute and change the code, and a right code is used once). With `check=1` it only says whether the code is right. Home Assistant calls this for you from **Mirrors > Add mirror** (or **Pair with a code** on a mirror's card). | `{"ok":true}`, or 403 `wrong code`, 400 if the page address, token or key is not in the expected form |
| `/brightness/<n>` | `n` = `0` to `100`, or `default` | Backlight percent, or hand control back to Android. Remembered | `{"ok":true,"brightness":n}` (`-1` for default) |
| `/video/start` | `url=<video address>` (URL-encoded, `http` or `https` only from app 0.10.5) | Plays a looping video in Android's own player above the page. The address already playing is ignored. A different one swaps in place (app after 0.12.0): the last frame stays up until the new video draws its first, so there is no black gap. A video that has not opened after 20 s becomes `error -110/0` | `{"ok":true}` |
| `/video/stop` | none | Stops the video | `{"ok":true}` |
| `/camera/start` | `entity=<camera.x>`, `x`, `y`, `w`, `h` (the box in screen pixels), optional `radius` (px), `fit` (`cover` or `contain`), `label` (a name to show with a red Live dot), `id` (the widget) | *(app 1.0.0)* Plays a Home Assistant camera live in that box, above the page. The app asks Home Assistant for the camera's HLS stream itself (`camera/stream`, with the mirror's own login) and plays it with Android's ExoPlayer, video only; only one camera plays at a time (the mirror has one video decoder): a second start replaces the first. The same camera again only moves or resizes it. Nothing is drawn until the first frame; the app never keeps a picture. `/status` `camera` says `{"entity": ..., "state": "starting" \| "live" \| "off" \| "offline" \| "web" \| "error <why>" \| "stopped"}` (`off` = the camera said it is switched off; `web` = it offers only WebRTC, so the page must play it) | `{"ok":true}` |
| `/camera/stop` | optional `entity` (stop only if that camera is the one playing) | Stops the live camera and closes its session with Home Assistant | `{"ok":true}` |
| `/display/fix` | none | Runs the display clean-up again (turns off Qualcomm's adaptive backlight and post-processing, which stripe thin text) | `{"ok":true}` |
| `/presence` | none | Camera presence: the numbers and its settings (the same JSON the webhook sends) | the presence JSON |
| `/presence/on`, `/presence/off` | none | Switch camera presence on or off. Remembered | `{"ok":true,"presence":"on"}` or `"off"` |
| `/screen`, `/screen/on`, `/screen/off` | none | *(app 0.13.0)* Read, or switch the screen on or off. Off is Android's sleep: fully black on mirror-android-2 and later, while the network stays awake so you can switch it back on. On the 2AO image from mirror-android-3 on, the built-in app switches this on by itself. On older images, off needs a one-time step from a computer: `adb shell dpm set-active-admin com.nimrod.mirrorkiosk/.ScreenAdmin` (to uninstall the app later, switch it off first in Settings > Security > Device administrators). | `{"ok":true,"screen":"on"}` or `"off"`; `/screen` gives `{"ok":true,"screen":{"on":true,"off_ready":true}}`; off without the step: code 409 with the reason |
| `/presence/tune` | any of `scans`, `vscans`, `hold`, `thr`, `fps`, `report` | Presence settings, remembered (below) | `{"ok":true}` |
| `/presence/size` | `w=160` to `1920` | Camera picture width (default 320; bigger uses more CPU). Restarts the camera | `{"ok":true,"preview_w":w,...}` |
| `/gesture/tune` | any of `arms`, `hands` (0 or 1), `sensitivity` (`low`, `normal`, `high`), `rot` (0, 90, 180, 270), `mirror` (0 or 1) | *(app 1.0.0)* Swipe tuning, remembered. `high` counts a sweep 80 % as long with a quarter more time; `low` wants one a quarter longer and quicker. `rot` and `mirror` are how the camera picture is turned and whether it already looks like a mirror (the tested mirror: 270, not mirrored). The detectors start over with the new values. Both kinds of swipe off is refused (switch swipes off instead) | the `/gesture` JSON: `swipes_on`, `swipes`, `hand_swipes`, `last`, `seconds_since_swipe`, `near_misses` (by reason: `short`, `slow`, `few_looks`, `arm_back`, `same_sweep`, `body`, the newer walking reasons `kept_going`, `came_in`, `walked_out`, `still_moving`, and `hand`; older apps also send `too_early`, always 0 since Dec 2, 2026), `tuning` |
| `/rotation/<value>` | `auto`, `portrait`, `portrait_reverse`, `landscape`, `landscape_reverse` | Turns the app's own picture. Remembered. **Unproven**: it had no visible effect on a mirror whose Android rotation was already portrait, so use the `adb settings` commands instead | `{"ok":true,"orientation":"..."}` |
| `/log` | optional `boot=` (`previous`, `current`, a number, or `all`, the default) and `since=` (skip the first n lines) | The mirror's diary: what it did and when, kept in a file so it **survives a power cycle**. Each line has the boot number, the seconds into that boot (`t`), a kind and a short detail. Tokens and keys are never written. Newest 500 lines | `{"ok":true,"count":n,"events":[...]}` |
| `/audio` | none | The audio player (0.11.0+): `state` (`idle`, `buffering`, `playing`, `paused`, `error`), `volume` 0 to 100, `title`, `artist`, `position_s`, `duration_s` (-1 when not known), `error` | `{"state":"playing","volume":50,...}` |
| `/audio/play` | `url=` an `http://` or `https://` address, optional `title=`, `artist=`, `volume=0-100`, `start=` (seconds) | Plays that stream through the mirror's own speaker, replacing anything playing. Only web addresses: never files on the mirror. Write `&` and `?` inside the address as `%26` and `%3F` | `{"ok":true}` |
| `/audio/pause`, `/audio/resume`, `/audio/stop` | none | Pause, carry on, or stop and clear | `{"ok":true}` |
| `/audio/seek` | `s=` seconds from the start | Jump inside the track (kept inside its length) | `{"ok":true}` |
| `/audio/volume` | `v=0` to `100` | Speaker volume, remembered across restarts. It is the app's own level (a gentle curve), on top of the mirror's system volume | `{"ok":true,"volume":v}` |
| `/cast` | none | *(app 1.0.0)* What is cast to the screen: `state` (`idle`, `buffering`, `playing`, `paused`, `error`), `kind` (`video`, `audio`, `image`), `title`, `source` (`fcast` or `home_assistant`), `position_s`, `duration_s`, `volume` 0 to 100, `error`, `fcast` (casting from phones on), `senders` (phones connected now). Never the address being played. Also the `cast` block of `/status` | `{"state":"playing","kind":"video",...}` |
| `/cast/play` | `url=` an `http://`, `https://` or `rtsp://` address, optional `kind=` (`video`, `audio`, `image`; otherwise worked out from `container=` a MIME type, or the address's ending), `container=` (`application/dash+xml` or an HLS type tells the player the format when the address has no `.mpd` or `.m3u8` ending), `title=`, `start=` (seconds), `volume=0-100` | Shows it full screen over the pane, replacing anything cast before; the pane comes back when it ends. A native video or the speaker stops first. Plays video files, HLS, DASH and RTSP; a picture needs http or https. Refused: other schemes, the mirror's own addresses (`localhost`, `127.0.0.1`, `::1`), JSON and sent playlists. FCast senders may also send a DASH manifest inline (up to 32 000 bytes). The Linux kiosk plays http and https addresses with mpv (no youtube-dl) | `{"ok":true}` |
| `/cast/pause`, `/cast/resume`, `/cast/stop` | none | Pause, carry on, or stop (the pane shows again) | `{"ok":true}` |
| `/cast/seek` | `s=` seconds from the start | Jump inside the video or song | `{"ok":true}` |
| `/cast/volume` | `v=0` to `100` | The cast's own volume | `{"ok":true}` |
| `/cast/fcast` | `on=1` or `on=0` | Casting from phones (FCast v3 on TCP 46899, announced over mDNS as `_fcast._tcp`, named "Lemon Glass Panes <display>"). Remembered; Lemon Glass Panes 1.0 never switches it on (casting from phones is on the roadmap); **off by default**. Up to 4 phones at once; one that says nothing for 2 minutes is dropped. Packets over 32 000 bytes end the connection | the `/cast` JSON |
| `/mic/test` | optional `seconds=` 1 to 10 (default 3) | Listens for a few seconds and reports **how loud it was**: `rms_db`, `peak_db` (0 = loudest the format goes, -60 = silent), `zero_share`, and a `verdict` in plain words. It answers one question: does this mirror have a working microphone? Nothing is recorded, saved, sent or written to the diary. Needs the microphone permission once: `adb shell pm grant com.nimrod.mirrorkiosk android.permission.RECORD_AUDIO` | `{"ok":true,"rms_db":-31.2,"peak_db":-12.4,...,"verdict":"..."}` |
| `/bluetooth/test` | optional `seconds=` 1 to 15 (default 5) | Finds out whether the mirror has a working Bluetooth radio. Turns Bluetooth on if it was off, listens for a few seconds and reports **counts only**: `advertisements`, `devices_heard`, `strongest_rssi`, `turned_on`, and a `verdict` in plain words. No addresses or names of nearby devices are kept, logged or sent, and Bluetooth is switched off again if the test turned it on. Needs the location permission once (Android 6 requires it for scan results): `adb shell pm grant com.nimrod.mirrorkiosk android.permission.ACCESS_COARSE_LOCATION`, and Android's Location setting switched on | `{"ok":true,"turned_on":true,"advertisements":42,...,"verdict":"..."}` |
| `/recovery` | none | The settings for getting unstuck and for the "still alive" messages (below) | the settings JSON |
| `/recovery/tune` | any of `load_timeout`, `restart_after`, `reload_hours`, `alive_report`, `reclaim_front` | Change them, remembered. Out-of-range values are refused | `{"ok":true,"recovery":{...}}` |
| `/update` | none | *(app 0.13.0)* The self-updater: `can_install` (true only when the app is built into the mirror's Android image: the 2AO image from mirror-android-3 on), `state` (`idle`, `receiving`, `checking`, `installing`, `failed`), `detail` (the reason when it failed), `received_bytes`, `total_bytes`, `version_code`, `cert_sha256` (the installed app's signing certificate) | the update JSON |
| `/update/install` | **POST**, `sha256=` the file's SHA-256 (64 lower-case hex), the APK as the body with its `Content-Length` | *(app 0.13.0)* Home Assistant's **Mirror app** update sends a new version here. The mirror installs it only if the bytes match the SHA-256, it is this app, its version is newer, and it is signed with the same key as the installed app. Needs the control key (pairing sets one); refused from the mirror itself and from web pages. The app restarts as the new version about half a minute later, and the diary says `app_updated`. *(Not yet run on a mirror.)* | `{"ok":true,"state":"installing"}`, or 409 with the reason |
| `/update/rollback` | none | *(app 1.0.0)* Go back to the last version that ran well. The app keeps a copy of a version once it has run for 3 minutes (`good_version_code`); going back installs that copy (a lower version, allowed for this one case), or else removes the update so the version built into the mirror's image runs. The app also does this by itself when a new version starts 3 times without settling (`probation_starts`). `/update` adds `good_version_code`, `probation_starts`, `rolled_back_from` and `can_roll_back`. The Linux kiosk switches back to the version it kept (`previous`) and restarts | `{"ok":true}`, or 409 with the reason |
| `/esphome` | none | *(app 0.13.0)* The Bluetooth proxy, voice and wake word (section 3): the three switches, `encrypted` (Home Assistant has handed over its key), `voice_state` (`off`, `waiting_for_key`, `waiting_for_home_assistant`, `waiting_for_assist`, `ready`), `running` (port 6053 open), `name` (the mirror's name in Home Assistant's ESPHome integration), `ha_connected`, `link` (`none`, `plain`, `encrypted`), `mdns`, counts (`connections`, `refused`, `wrong_key`, `plaintext_refused`, `advertisements_sent`, `turns`), `mic_open`, `turn_active`, `last_turn`, `wake` (`model`, `phrase`, `listening`, `loaded`, `wakes`, `model_ms_per_s`), `java_heap_kb`, `native_heap_kb`, `error`. Never a key, a Bluetooth address or audio | `{"ok":true,"esphome":{...}}` |
| `/esphome/bt/on`, `/esphome/bt/off` | none | *(app 0.13.0)* The Bluetooth proxy switch. Remembered; off by default. Home Assistant's **Bluetooth proxy** switch calls it | `{"ok":true,"esphome":{...}}` |
| `/esphome/voice/on`, `/esphome/voice/off` | none | *(app 0.13.0)* The voice switch (**Voice** in Home Assistant). Remembered; off by default | `{"ok":true,"esphome":{...}}` |
| `/esphome/wake/on`, `/esphome/wake/off` | none | *(app 0.13.0)* The wake-word switch (**Wake word** in Home Assistant). Remembered; off by default. Does nothing while voice is off | `{"ok":true,"esphome":{...}}` |
| `/esphome/chime/on`, `/esphome/chime/off` | none | *(Linux kiosk 0.1.4)* The wake chime switch (**Wake chime** in Home Assistant). Remembered; on by default | `{"ok":true,"esphome":{...}}` |
| `/esphome/lock/on`, `/esphome/lock/off` | none | *(app 0.13.0)* On (the default): port 6053 takes connections only from the Home Assistant host of the paired page address. Switch it off if your Home Assistant reaches the mirror from another address. Home Assistant's **ESPHome lock** switch calls it | `{"ok":true,"esphome":{...}}` |
| `/esphome/key/forget` | none | *(app 0.13.0)* Forget the encryption key Home Assistant handed over. Use it only when the mirror moves to another Home Assistant, or its ESPHome entry was deleted there and re-added fails with "invalid encryption key": the next Home Assistant to connect hands over a new key. Home Assistant's **Forget ESPHome key** button calls it | `{"ok":true,"esphome":{...}}` |
| `/music` | none | *(app 1.3.0)* The Music Assistant player: `on`, `state` (`off`, `starting`, `connecting`, `looking_for_music_assistant`, `waiting_for_pairing`, `ready`, `ready_guest`, `playing`, `failed`), `paired`, `server` (Music Assistant's name), `volume` (Music Assistant's volume for this player, 0-100), `status` (one line). Never a key or a pairing token | `{"ok":true,"music":{...}}` |
| `/music/on`, `/music/off` | `name=` with `on` (optional; at most 40 characters) | *(app 1.3.0)* The **Music Assistant player** switch in Home Assistant calls it, with the display's name. Remembered; off by default. A new name restarts the player so Music Assistant sees it | `{"ok":true,"music":{...}}` |
| `/voice/test` | optional `source=` `vr` (default), `vc` or `mic`, `aec=0` or `1` | *(app 0.13.0)* Starts one voice conversation now, as if the wake word had been heard. `source` picks Android's mic mode and `aec` its echo canceller (both remembered; which works best is still being tried on a mirror). Needs voice ready (`voice_state` `ready`) and the microphone permission | `{"ok":true}`, or 409 with the reason |
| `/wake/selftest` | none | *(app 0.13.0)* Checks the wake-word models without the mic: runs a built-in test sound through each and compares with the answers TensorFlow Lite gave on a PC (`match`, `max_difference`), and says how long it took (`ms_for_3s_audio`) | `{"ok":true,"models":[...]}` |
| `/wakeword` | none | *(app 1.3.0)* The custom wake word, if any: its phrase, cutoff, window, language and size. Never the file | `{"ok":true,"custom":null}` or `{"ok":true,"custom":{"phrase":"Hey Mirror","cutoff":0.97,"window":5,"language":"en","kb":61}}` |
| `/wakeword/custom` | POST, `phrase`, `cutoff` (0.5 to below 1), `window` (1 to 20), `language` (optional, `en`), `sha256` | *(app 1.3.0)* The body is a microWakeWord `.tflite` model (at most 1 MB). Only from Home Assistant with the control key. The kiosk checks the hash, opens the model, checks it takes 40 int8 audio features and gives one uint8 probability, runs it once, and keeps it. It joins the wake word list as `custom` with its phrase, and the ESPHome connection drops so Home Assistant re-reads the list. Sending another replaces it. 409 with `error` when it is refused | as `/wakeword` |
| `/wakeword/custom/forget` | none | *(app 1.3.0)* Remove the custom wake word. A kiosk listening for it goes back to Okay Nabu | as `/wakeword` |
| `/engine` | none | *(app 0.13.0)* The browser engine's two memory switches: `gpu_process` (a separate drawing process, about 47 MB on the tested mirror) and `crash_helper` (Firefox's crash reporter process), and `restart_needed` when a saved change has not applied yet. both are off from app 1.2.0: `crash_helper` because nothing on the mirror reads its reports, `gpu_process` because the tested mirror drew as fast or faster without it and kept about 15–20 MB more free; `/engine/tune?gpu_process=1` puts Firefox's own back | `{"gpu_process":false,"crash_helper":false,"restart_needed":false}` |
| `/engine/tune` | any of `gpu_process`, `crash_helper`, `back_cache`, `keep_process` (`0` or `1`; `keep_process=0`, the default from app 1.0.0, lets the page process end when the last page or browser box closes; `1` keeps one alive as Firefox does), `image_cache` (`4`-`32`), `image_expire_s` (`5`-`60`), `frame_rate` (`15`-`60`); `0` puts Firefox's own value back; optional `restart=1` | *(app 0.13.0; the last four from app 1.0.0)* Change them, remembered. They apply when the app next starts; `restart=1` restarts it now. Measured on the tested mirror (Nov 2026): the picture-cache, Back-cache and frame-rate settings made no measurable difference, so all stay at Firefox's own values unless you are experimenting. | `{"ok":true,"engine":{...}}` |
| `/renderer` | optional `mode=native` or `web`, `restart=1` | *(app 1.0.0)* How the mirror draws panes: `native` (the default: Android views, with the browser engine only for the widgets the app can't draw itself, each in a small box over its spot; a pane that can't be shown that way goes to the web player) or `web` (every pane in the browser engine). Applies at the next start. If the app stops twice in native mode before it settles, that app version uses `web` until the next update or until `mode=native` is set again. | `{"ok":true,"renderer":"native","native":"showing morning"}` |
| `/screen/capture` | optional `scale` (`0.25`-`1`, default `0.5`) | *(app 1.0.0)* A PNG picture of what the screen shows right now: in native mode the app's own views, in web mode the browser engine's page (a native video on top is not in it). Drawn from the app's own window, never the camera; made only when asked and never stored. Only Home Assistant may ask: a request from a web page or from the page on the mirror is refused. Used to compare the native and web drawings of a pane. | PNG bytes (`Content-Type: image/png`) |
| `/engine/minimize` | none | *(app 1.0.0)* Ask the engine to free what it can now (caches, decoded pictures, unused script memory), like Firefox's "Minimize memory usage". The player calls it after a Home Assistant dashboard leaves the screen. | `{"ok":true,"started":true,"times":3}` |

`/presence/tune` values (leave out any you do not want to change):

| Parameter | Meaning | Allowed |
|---|---|---|
| `scans` | Looks per minute at the camera | 1 to 240 (default 120) |
| `vscans` | Looks per minute **while a video plays** (the mirror is tightest on memory then) | 1 to 240 (default 12) |
| `hold` | Seconds to stay "present" after the last movement | 5 to 600 (default 30) |
| `thr` | How big a change in brightness counts as movement (lower is more sensitive) | 2 to 60 (default 10) |
| `fps` | Camera frame rate (`0` = slowest the camera offers) | 0 to 30 (default 0) |
| `report` | Seconds between "still here" reports to Home Assistant | 10 to 3600 (default 60) |
| `swipes` | *(capability `swipes`)* `1` = swipe between panes: a quick sideways sweep of a hand, after someone has been in front of the mirror for 2 s, shows the next pane (towards the person's left) or the one before. Motion only, never while a video plays | 0 or 1 (default 0) |
| `screen` | *(app 1.0.0, capability `presence_screen`)* `1` = the app lights the screen itself the moment the camera sees someone and dims it to `away` after `hold` seconds, with no trip through Home Assistant. A camera that is off or not working never darkens the screen. `/status` then keeps `brightness` (the level asked for) apart from `brightness_now` (what the screen shows) | 0 or 1 (default 0) |
| `away` | *(app 1.0.0)* The level the screen dims to while nobody is there, when `screen=1`. Never brighter than the level asked for; on the tested mirror Android will not go below about 4 %, so `0` is as dark as the panel goes | 0 to 100 (default 0) |
| `fade` | *(app 1.0.0)* Milliseconds the light takes to rise from the away level when someone walks up, when `screen=1` (`0` = at once). Home Assistant sends the display's **Fade in** setting here; any other change of light is immediate | 0 to 3000 (default 0) |
| `zone_floor`, `zone_top`, `zone_left`, `zone_right` | *(app 1.1.0, capability `presence_zone`)* A strip of the camera's view, from that edge of the upright picture, that does not count for presence or swipes. The floor strip is where a pet near the mirror moves; a side or the top leaves out a television, a curtain or a doorway | 0 to 45 per cent each (default 0) |
| `tall` | *(app 1.1.0, capability `presence_zone`)* `1` = "someone there" turns on only for movement that reaches the head line `/gesture/setup` measured, or changes 12 % of the counted view or more (someone close up). Once someone is there, any movement keeps it on. Does nothing until a gesture setup has measured the head line | 0 or 1 (default 0) |

Example: `http://<mirror address>:8099/presence/tune?hold=60&scans=60`

`/recovery/tune` values (leave out any you do not want to change):

| Parameter | Meaning | Allowed |
|---|---|---|
| `load_timeout` | Seconds a page load may sit with no end (neither finished nor failed) before the browser is rebuilt and the load tried again, waiting 10 s, 30 s, 1 min, 2 min, then 5 min between tries | 30 to 600 (default 90) |
| `restart_after` | Minutes a start may take before the app restarts itself. At most once every 30 minutes. `0` = never | 0 to 240 (default 15) |
| `reload_hours` | Load the page again every this many hours. `0` = never | 0 to 168 (default 0) |
| `alive_report` | Seconds between "still alive" messages to Home Assistant (needs an alive webhook, see section 2). `0` = off | 0 to 3600 (default 60) |
| `reclaim_front` | 0.13.1+. When another app's screen has covered the page for this many seconds, come back to the front by itself (only while the screen is on; a screen Home Assistant turned off is left alone). Leave it off while you're working in Android's settings over `scrcpy`, or it takes the screen back. `0` = off | 0, or 5 to 3600 (default 0) |

The app cannot restart Android itself (there is no root on the mirror). A full power cycle needs a smart plug, controlled from Home Assistant.

**Loading bar.** While the launch screen is up, a bar under the boot animation fills as the steps finish: app started, control server, Wi-Fi, page loaded and, with Lemon Glass Panes 0.10.12 or newer, the selected pane showing. A step taking much longer than usual turns the bar amber and the line under it says which step. The same steps are in `/status` under `boot`.

### The `/status` document

```json
{
  "ok": true, "app": "mirror-kiosk", "version": "0.10.4",
  "page_ok": true, "seconds_since_page_load": 154,
  "brightness": 80, "orientation": "auto", "video": "stopped",
  "display_pp": "disabled", "display_pp_detail": "",
  "presence": { "present": false, "motion": 0, "state": "running", "last_report": "HTTP 200", "settings": { "...": "..." } },
  "memory": { "total_mb": 929, "available_mb": 303, "low_memory": false, "app_total_pss_mb": 280, "...": "..." },
  "uptime_s": 159
}
```

`boot` (0.11.0+) says how the start went: `boot_id` (counts every start of the app), `fully_booted` (the selected pane is showing; with an older player, the page has loaded), `seconds_to_ready`, `percent`, the step it is `waiting_for` and for how long, `stuck` (true when that step is taking longer than usual) and the seconds at which each step happened. `recovery` shows the settings above and `alive_report` the result of the last "still alive" message.

[../../mirror-app/README.md](../../mirror-app/README.md) explains every field (`/status` fields and `memory` fields). The ones to watch: `page_ok` (the player loaded), `presence.last_report` (`HTTP 200` is healthy; `no webhook set`, `HTTP 404` or `failed: ...` are not), and `memory.low_memory`.

---

## 2. The presence webhook (the mirror calls Home Assistant)

If you give the app a webhook id (`--es webhook '<id>'`), it **POSTs** to Home Assistant:

```
POST <Home Assistant address>/api/webhook/<webhook id>
Content-Type: application/json
```

The Home Assistant address comes from the player address the app was given (its scheme, host and port). The id is never built into the app and never shown; `/status` only says whether one is set.

**When it posts:** whenever `present` changes (at most once every 2 seconds), and as a heartbeat every `report` seconds (default 60) even when nothing changed. With no webhook set, nothing is sent and `last_report` says `no webhook set`.

**Body**, the same JSON as `GET /presence`:

```json
{
  "present": true,
  "distance_m": -1.0,
  "faces": 0,
  "motion": 0.18,
  "seconds_since_face": -1,
  "seconds_since_motion": 3,
  "state": "running",
  "cameras": 1,
  "hardware_faces": 0,
  "preview": "320x240",
  "fps": "15-15",
  "rotation": 0,
  "last_report": "HTTP 200",
  "settings": { "enabled": true, "scans_per_min": 120, "video_scans_per_min": 12, "hold_s": 30, "threshold": 10,
                "preview_w": 320, "preview_fps": 0, "report_interval_s": 60, "webhook_set": true }
}
```

| Field | Meaning |
|---|---|
| `present` | Someone is there (movement within the last `hold_s` seconds) |
| `motion` | The size of the latest change in light, about 0 to 1 |
| `seconds_since_motion` | Seconds since the last movement, `-1` if none yet |
| `state` | `off`, `starting`, `running`, `no camera`, `stalled` or `camera error <code>` (the camera went quiet or failed and is being reopened, app 0.10.7+) or `error: ...` |
| `seconds_since_frame` | Seconds since the camera last sent a picture (app 0.10.7+) |
| `camera_restarts` | Times the camera was reopened after an error or 30 s without pictures (app 0.10.7+) |
| `last_report` | The result of the previous report (`HTTP 200`, `HTTP 404`, `failed: ...`) |
| `settings` | The presence settings in force |
| `distance_m`, `faces`, `hardware_faces`, `seconds_since_face`, `rotation` | Kept so older automations keep working. Faces are no longer used, so these are always `-1`, `0` or `0` |

**No pictures.** Each look squashes the camera image into a grid of 16 by 12 brightness numbers, compares it with the last grid, and throws both away.

### The "still alive" message (0.11.0+)

Separately from presence, the app can tell Home Assistant it is running, so Home Assistant can tell "the mirror is gone" from "nobody is there", and keep the important lines of the diary even if the mirror later dies. Give the app its own webhook id (`--es alive_webhook '<id>'`, see [adb-commands.md](adb-commands.md)); with none set, nothing is sent. It is a separate webhook from the presence one, so an automation reading presence never receives it.

```
POST <Home Assistant address>/api/webhook/<alive webhook id>
{"type":"alive","version":"0.11.0","boot_id":12,"fully_booted":true,"seconds_to_ready":41,"waiting_for":null,
 "stuck":false,"pane":"house","page_ok":true,"uptime_s":3600,
 "events":[{"boot":12,"t":41,"kind":"fully_booted","detail":"41 s after the app started"}]}
```

It goes out every `alive_report` seconds (default 60), and a few seconds after something important happens (start finished, load stalled, app restarted, pane changed). `events` carries only the important lines not yet sent. Numbers and short words only: no pictures, no addresses, no tokens.

### The Home Assistant side

Create an automation with a **Webhook** trigger, set to **local only**, and note its webhook id. Give that id to the mirror. Use `trigger.json.present` in the actions:

```yaml
automation:
  - alias: Mirror presence
    triggers:
      - trigger: webhook
        webhook_id: <your webhook id>
        local_only: true
        allowed_methods: [POST]
    actions:
      - if:
          - condition: template
            value_template: "{{ trigger.json.present }}"
        then:
          - action: input_boolean.turn_on
            target: { entity_id: input_boolean.mirror_someone_there }
        else:
          - action: input_boolean.turn_off
            target: { entity_id: input_boolean.mirror_someone_there }
```

**Test it without the mirror** (PowerShell; a `200` means the id is right):

```powershell
Invoke-WebRequest -UseBasicParsing -Method Post -Uri "<Home Assistant address>/api/webhook/<webhook id>" -Body '{"present":true}' -ContentType "application/json" | Select-Object StatusCode
```

**If the mirror's `last_report` says `HTTP 404`:** Home Assistant does not know that webhook id. Check that the id was copied exactly (no spaces) and the automation is switched on. Then send the id again with `adb` (see [adb-commands.md](adb-commands.md)).

---

## 3. Bluetooth proxy, voice and wake word (port 6053, app 0.13.0)

The mirror can be a **Bluetooth proxy** and a **voice assistant** for Home Assistant. It does that by speaking ESPHome's own protocol on
port 6053, so Home Assistant's built-in **ESPHome** integration adds it like any ESPHome device, and HA's Bluetooth and Assist features
use it from there. Everything is off until you switch it on. Setup steps: [Voice assistant, wake word and Bluetooth proxy](../voice-and-bluetooth.md).

- **Switches.** Lemon Glass Panes gives each mirror three switches in Home Assistant: **Bluetooth proxy**, **Voice** and **Wake word**. All are
  off by default, and the mirror runs nothing for them while they are off: port 6053 is closed, Bluetooth is not scanning, the mic is
  closed and no model is loaded.
- **Adding it.** With Bluetooth proxy or Voice on, the mirror announces itself on the network (`_esphomelib._tcp`, named
  `glass-panes-xxxxxx`), and Home Assistant shows it under **Settings > Devices & services > Discovered**. Click **Add**. If it does not
  show up, use **Add integration > ESPHome** with the mirror's address and port 6053.
- **Encryption.** The mirror starts without a key and tells Home Assistant it can take one. On its first connection Home Assistant makes a
  random key itself and hands it over on an encrypted link (ESPHome's "zero-key handover"), then keeps it in the ESPHome entry. From then on
  the mirror accepts only encrypted connections with that key (Noise, as ESPHome devices use). Nobody types a key.
- **Voice needs the key.** Voice is offered to Home Assistant only on the encrypted connection, so mic audio never crosses the network
  unencrypted. Until the key is there, the Voice switch's `voice_state` says `waiting_for_key`.
- **What the mic does.** With Voice on and Wake word off, the mic opens only for a conversation that Home Assistant starts
  (`assist_satellite.start_conversation`, an announcement that asks a question) or `/voice/test`. With Wake word on, the mic stays open
  and the mirror itself listens for the wake word (microWakeWord models built into the app: "Okay Nabu", "Hey Jarvis", "Hey Mycroft";
  pick one in the ESPHome device's **Wake word** setting). Nothing leaves the mirror until the word is heard; then what you say goes to
  Home Assistant's Assist pipeline, and its spoken answer plays on the mirror's speaker. A small dot shows in the top-right corner while
  the mic listens for the wake word, and a **Listening…** sign at the top while what you say goes to Home Assistant.
- **Bluetooth proxy.** A passive scan: the mirror passes the advertisements it hears to Home Assistant (ESPHome's raw-advertisement
  format), for BLE sensors and presence. It does not connect to devices (Android 6 cannot offer that as a proxy). Bluetooth is switched
  on only while the proxy runs, and back off afterwards if the proxy switched it on.
- **Permissions.** Android needs the microphone permission (voice) and the location permission (Bluetooth scans) once, given from a
  computer: `adb shell pm grant com.nimrod.mirrorkiosk android.permission.RECORD_AUDIO` and
  `adb shell pm grant com.nimrod.mirrorkiosk android.permission.ACCESS_COARSE_LOCATION`, and Android's Location setting switched on
  for the scan (the app does not read your location). Without them the switches stay on but `/esphome` `error` says what is missing.

## Calling the control server from Home Assistant

Any normal Home Assistant mechanism works. For example, a `rest_command`:

```yaml
rest_command:
  mirror_brightness:
    url: "http://<mirror address>:8099/brightness/{{ level }}?key=<your key>"
    method: GET
```

Keep the key in `secrets.yaml`, not in a file you share.
