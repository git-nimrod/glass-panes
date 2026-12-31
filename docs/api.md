# Lemon Glass Panes: displays, panes, services and APIs

## The model
- A **pane** is a layout (see `docs/pane-schema.md`). Three are shipped as files (`mirror`, `house` and `video`). A pane **saved from the builder** is kept in Home Assistant's storage. A saved pane with the same id as a shipped one *replaces* it. Delete the saved one and the shipped one comes back.
- A **display** is a screen, normally your mirror: with an `id`, a `name`, an optional `timezone` for the times it shows (empty follows Home Assistant's own zone, which the display record also reports as `ha_timezone`), and the pane it is showing now.
- Each display also gets a **`button` entity per pane** (for dashboards, voice and scenes). Pressing it shows that pane on that display. Its visible name follows the pane's name, but its entity id is fixed when it is created (for example `button.glass_panes_mirror_movie_night`). Buttons for the built-in panes start **disabled**, so a fresh install does not add a screenful of entities. Enable them in the entity settings. Buttons for panes you create start enabled and are removed with the pane.
- Each display gets one **`select` entity** whose options are all the panes and whose state is the pane it is showing. Its device is called "Lemon Glass Panes <name>", so a display named "Mirror" is `select.glass_panes_mirror`. Choosing an option switches the display. The option is the pane's permanent id, so renaming a pane never breaks an automation. That means every native Home Assistant trigger already works for switching panes: a state change, a time, a presence sensor, a scene. Example automation action:
  ```yaml
  action: select.select_option
  target: { entity_id: select.glass_panes_mirror }
  data: { option: house }
  ```
- A display that has a mirror also gets controls on the same device: Brightness (`number`), Presence detection and Screen (`switch`), Screen mode (`select`: `manual`, `auto`, `on`, `off`) and the screen's quiet hours (two `time` entities). Screen mode and quiet hours are kept in Home Assistant (`glass_panes.screen`) and need nothing on the mirror beyond `/screen/on|off`. See "Controls Home Assistant gets for a mirror" in `docs/getting-started.md`.
- **Bindings** say which entity feeds which widget (see `docs/pane-schema.md`).

## Services
| Service | Who | What it does |
|---|---|---|
| `glass_panes.set_pane_bindings` | administrators | `pane`, `bindings` (widget id -> slot -> entity). Replaces the entities of that one pane and leaves every other pane's alone; an empty object clears it. Prefer this to `set_bindings`. |
| `glass_panes.get_schema` | anyone | Returns the pane schema, the widget catalogue, the canvas, grid and safe-zone numbers, and notes: what an agent needs to write a valid pane. The notes and `pane_schema` cover `show_when` rules and `when_hidden`, and a `show_when_example` shows a fallback pair (a widget that shows while another is empty). See `docs/agents.md`. |
| `glass_panes.reload_widgets` | administrators | Reads `config/glass_panes/widgets/` again after a custom widget was added or changed, and returns `folder`, `widgets` (the `custom:<name>` types found) and `problems` (folders that were skipped, with the reason). See [custom-widgets.md](custom-widgets.md). |
| `glass_panes.list_media` | anyone | Returns the uploaded pictures and videos in the library (id, name, kind, size). Use an id as `options.media` on an image or video widget. Services cannot upload files; a person uploads them in the builder. |
| `glass_panes.start_draft` | administrators | Start building a pane in a private draft: `name`, or `copy_from` a pane, or `edit` a working copy of one. Returns the draft's id. Up to 10 drafts. See [agents.md](agents.md). |
| `glass_panes.add_widget`, `update_widget`, `place_widget`, `remove_widget`, `align_widgets`, `bind_widget`, `set_pane` | administrators | One checked step on a draft each: add a widget, change it, move or resize it, remove it, line widgets up, bind an entity to a slot, change the pane's name, theme, background or brightness. A step that would make an invalid pane is refused with the reasons and changes nothing. |
| `glass_panes.add_group` | administrators | `draft`, `group`. Adds a widget group someone saved in the builder (widgets with their look and entities) to the draft, with new widget ids, in the first free spot. An unknown group id is refused with the list of saved groups. |
| `glass_panes.find_entities` | administrators | Any of `domain`, `area` (its name), `text` (words that must all appear in the entity id, name or area), `widget` (a widget type: only entities made for it), `limit` (1-200, default 50). Returns entity ids, names and areas, and which widget slots each fits. Never states. Use it instead of guessing an entity id. |
| `glass_panes.get_widget` | administrators | `type`. Returns everything about one widget type: its entity slots, every option with its allowed values and default, and its named looks. |
| `glass_panes.preview_draft` | administrators | `draft`, `display`, optional `seconds` (10-600, default 120). Shows a draft on a display for that long, then the display goes back to its own pane by itself. Nothing is saved. It takes over a screen in someone's home, so ask first. |
| `glass_panes.stop_preview` | administrators | `display`. Ends a preview early; the display goes back to its own pane. Nothing is saved or discarded. |
| `glass_panes.get_draft`, `glass_panes.list_drafts` | administrators | The whole draft (pane and bindings), or a list of drafts. |
| `glass_panes.finish_draft` | administrators | Save the draft as a **new** pane. A draft started with `edit` overwrites that pane only when you pass `replace: true`. The draft is removed. |
| `glass_panes.discard_draft` | administrators | Throw a draft away. |
| `glass_panes.list_panes` | anyone | Returns every pane (id, name, description, source, widget count). |
| `glass_panes.get_pane` | anyone | `pane`. Returns the pane, where it came from, and the entities bound to it. |
| `glass_panes.create_pane` | administrators | `name`, optional `description`, optional `copy_from`, or instead optional `dashboard` (a Home Assistant dashboard view's address, like `dashboard-mirror/today`) with optional `dashboard_options` (`dark`, `hide_header`, `transparent`, `zoom`). Returns the new pane (blank, a copy, or one dashboard widget filling the pane); its id comes from the name. The websocket command `glass_panes/panes/create` takes the same fields. |
| `glass_panes.save_pane` | administrators | `pane` (a whole pane). Same checks as the builder. A pane that is not valid is refused with the reasons, and nothing is saved. |
| `glass_panes.delete_pane` | administrators | `pane`. Only a saved pane; refused while a display shows it. |
| `glass_panes.show_pane` | anyone | `display`, `pane`. Same as choosing the option on the select entity. |
| `glass_panes.step_pane` | anyone | `display` (id or its pane select), `direction` (`next`, the default, or `previous`). Shows the next or previous pane in the mirror's Pane order (the list its swipes and bottom button step through; every pane when it is empty), wrapping around. Returns `{pane}`. Same as the display's **Next pane** and **Previous pane** buttons. |
| `glass_panes.show_camera` | anyone | `display`, `entity` (a `camera.` entity), optional `seconds` (5 to 600, default 30), `corner` (`top_left`, `top_right`, `bottom_left`, `bottom_right`, default `bottom_right`), `size` (`small`, `medium`, `large`: 360, 480 or 640 px wide, 16:9). A live camera in a corner over whatever pane is showing, then gone by itself. A second call replaces the first and restarts the time. While it is up, the display's select carries `camera_overlay: {entity, corner, size}`. |
| `glass_panes.hide_camera` | anyone | `display`. Takes the corner camera away now. |
| `glass_panes.refresh_picture` | anyone | `entity_id` (one entity or a list of up to 20), optional `display` (every mirror when left out). Image widgets showing those entities' pictures fetch them again now, for a picture whose entity state doesn't change when it's redrawn (a Local File camera a script rewrites). The display's select carries `picture_revisions: {entity: number}`; the number goes up with each call (kept in memory, the newest 20 entities). Needs Mirror app 1.4.2 for panes the Android app draws itself; the player page follows it with any app. |
| `glass_panes.get_mirror_status` | administrators | `display`. Returns the live status of the display's mirror app, as read by Home Assistant: `ok`, `page_ok`, `presence` (`present`, `state`, `last_report`, `settings`), `memory` (real measured megabytes: `total_mb`, `available_mb`, `threshold_mb`, `app_total_pss_mb`, `engine_pss_mb`, `low_memory`, `presence_enabled`, and from app 1.2.1 `trim_level` and `browser_boxes`, and from app 1.3.0 `boxes_paused`, ...), `measured_at` and a plain-language `verdict` (`level` ok, tight, low or unknown, and `text`; it warns when Android has asked the app to free memory while the pane on screen has a browser box, and says when widgets are shown as paused because memory stayed critical). It never returns the key or the mirror's address. If the mirror cannot be reached, the call fails with the reason. |
| `glass_panes.get_mirror_log` | administrators | `display`, `boot` (optional: `current`, the default, `previous`, or a run number). Returns `{ok, events}`: the last 200 lines of the mirror app's diary for that run, the same as **Show log…** in the builder. Each event has `ms`, `kind` and `detail`; `island_error` lines (app 1.2.1) are script errors inside a browser box, with the widget's id. Never contains a token. |
| `glass_panes.set_mirror_presence` | administrators | `display`, `enabled` (true/false). Turns camera presence on or off on that mirror. |
| `glass_panes.tune_mirror_presence` | administrators | `display` and any of `scans` (looks per minute, 1-240), `vscans` (looks per minute while a video plays, 1-240), `hold` (seconds to stay present, 5-600), `thr` (sensitivity threshold, 2-60, lower is more sensitive), `fps` (0-30, 0 = slowest), `report` (seconds between reports, 10-3600). These are the same ranges the app enforces. A value out of range is refused before anything is sent. |
| `glass_panes.set_mirror_brightness` | administrators | `display`, `brightness` (0-100). |
| `glass_panes.rollback_mirror_app` | administrators | `display`. Puts the mirror back on the last version of its app that ran well: the copy it kept when that version had run for 3 minutes, or else the version built into its image. The mirror restarts on it. A mirror also does this automatically when a new version fails to start three times. Fails with the mirror's reason when there is nothing to go back to. Mirror app 1.0.0 and the Linux kiosk (capability `app_update`). |
| `glass_panes.measure_presence_cost` | administrators | `display`, `confirm` (must be `true`). Reads the mirror's memory, turns presence OFF, waits about 20 seconds, reads again, then turns presence back ON (always, even if a step fails). Returns `before`, `after` (each with `measured_at`), `difference` (`app_total_mb`, `available_mb`, `text`) and `presence_restored`. If presence was already off nothing is touched. Presence is off for about half a minute, so only run it on purpose. |
| `glass_panes.save_display` | administrators | `name` (needed to create one), `id`, `timezone`, `pane`, `endpoint` (the mirror app's address as `host` or `host:port`, port 8099 if left out; empty removes it), `presence_sensor` (optional: a `binary_sensor` that also counts as someone at the mirror, for a room too dark for the camera; empty: the camera alone, the default), `walk_up_pane` (a pane id to show when someone walks up; empty: stay on the same pane), `walk_up_after` (1, 2, 5 or 10: minutes with nobody there before it goes back; default 2). The mirror **key cannot be set here** (see below). Creates a display (the id is made from the name if you give none) or changes the one with that id. Only the fields you give are changed. Returns the display. |
| `glass_panes.set_mirror_swipes` | administrators | `display` and any of `enabled` (true/false), `panes` (pane ids in the order a swipe steps through them; an empty list means every pane), `arms` (true/false), `hands` (accepted and ignored from Mirror app 1.1.0, which no longer looks for hand flicks), `sensitivity` (`low`, `normal`, `high`; high counts shorter, slower sweeps), `rotation` (`0`, `90`, `180`, `270`: how the camera picture is turned from upright; 270 on the tested 2AO mirror), `mirrored` (true when the camera picture already looks like a mirror). Needs a mirror with swipes (the tuning fields: Mirror app 1.0.0 or the Linux kiosk). Guide: [Swipe between panes](swipes.md). |
| `glass_panes.set_up_mirror_gestures` | administrators | `display`, `action` (`start`, the default; `stop`; or `forget`). Starts the guided gesture setup that the mirror's own screen leads (one sweep at a time from Mirror app 1.1.0). Stop ends it with nothing saved; forget drops everything it learned. Keeps movement numbers only. Mirror app 1.0.0, and the Linux kiosk 0.1.4 (one sweep at a time; it has no `place:` steps). |
| `glass_panes.set_mirror_renderer` | administrators | `display`, `mode` (`native` or `web`), optional `restart` (true restarts the mirror app now). `native` (the default from Mirror app 1.0.0) draws panes with Android views and uses the browser engine only for a widget it can't draw itself, in a small box over its spot. `web` draws every pane in the browser engine. Applies when the app next starts. Mirror app 1.0.0. Guide: [Keep the mirror running smoothly](performance.md). |
| `glass_panes.tune_mirror_engine` | administrators | `display` and any of `gpu_process` (off, the default from Mirror app 1.2.0, draws in the app's own process), `crash_helper` (off, the default from Mirror app 1.2.0, leaves out Firefox's crash reporter), `back_cache` (off frees memory after a reload), `keep_process` (off, the default from Mirror app 1.0.0, lets the engine's page process end when the last browser box closes), `image_cache` (decoded pictures may use 1/N of the memory, 4-32; 0 = Firefox's own value), `image_expire_s` (5-60 seconds before an unused picture may be dropped; 0 = Firefox's own), `frame_rate` (15-60; 0 = the screen's own rate), `restart` (true restarts the app so they apply, about half a minute). Every other setting stays as Firefox has it until you change it. Mirror app 1.0.0. |
| `glass_panes.free_mirror_memory` | administrators | `display`. Asks the mirror's browser engine to free what it can now: caches, decoded pictures, unused script memory. Mirror app 1.0.0. |
| `glass_panes.delete_display` | administrators | `display`. Removes the display, its select entity and its device. Deleting the display's device in Home Assistant (device page, **⋮ > Delete**) does the same. |
| `glass_panes.set_bindings` | administrators | `bindings`: pane id -> widget id -> slot -> entity id(s). Replaces all bindings. |
| `glass_panes.get_bindings` | anyone | Returns the bindings document. |

## Entities for a mirror

After a display is connected to a mirror, Home Assistant adds these entities to the display's device:

| Entity | What it is | Notes |
|---|---|---|
| `number.glass_panes_<display>_brightness` | The backlight, 0 to 100 % | Shows the mirror's setting, read every 10 seconds. Unknown until something sets it. 0 is the panel's lowest light, not off. |
| `switch.glass_panes_<display>_presence_detection` | Camera presence on or off | Follows the mirror, including changes made on the mirror's page. Numbers only, never pictures. |
| `binary_sensor.glass_panes_<display>_someone_there` | On while the mirror sees someone | Home Assistant reads it every 3 seconds. No webhook needed. |
| `sensor.glass_panes_<display>_room_light` | How light the room looks to the presence camera, 0 to 100 % | A rough level for automations (dim the mirror in a dark room), not lux. Numbers only, read every 30 seconds. Unavailable while presence detection is off. |
| `event.glass_panes_<display>_gesture` | A swipe was made at the mirror (Mirror app 1.1) | Fires with `swipe_left`, `swipe_right`, `swipe_up` or `swipe_down`. Use it as an automation trigger. Sideways swipes also change the pane by themselves. |
| `switch.glass_panes_<display>_screen` | The screen on or off (mirror app 0.13.0 and later) | Off is fully black on mirror-android-2 and later, and the mirror stays on the network. On images older than mirror-android-3, run `adb shell dpm set-active-admin com.nimrod.mirrorkiosk/.ScreenAdmin` once before the first "off". Unavailable with an older app. |
| `select.glass_panes_<display>_screen_mode` | **Manual**, **Off in quiet hours**, **Always on**, **Always off** | Starts on Manual. See "Quiet hours" below. |
| `time.glass_panes_<display>_screen_quiet_hours_start` / `..._end` | When quiet hours start and end | Used only in Auto. Home Assistant's time zone. Default 23:00 to 07:00. The same time for both means no quiet hours. |
| `switch.glass_panes_<display>_bluetooth_proxy` | The mirror as a Bluetooth proxy (mirror app 0.13.0 and later) | Off by default. See [Voice and Bluetooth](voice-and-bluetooth.md). |
| `switch.glass_panes_<display>_voice` | The mirror as a voice assistant (mirror app 0.13.0 and later) | Off by default. Its `voice_state` attribute shows what it is waiting for ([what each value means](voice-and-bluetooth.md#voice_state-values)). |
| `switch.glass_panes_<display>_music_assistant_player` | The mirror as a Music Assistant speaker (Sendspin; the mirror app 1.3.0, the Linux kiosk 0.1.4) | Off by default. Its `state` attribute says where pairing stands. Home Assistant 2026.11 or newer pairs it with Music Assistant by itself. See [Audio](mirror-app/audio.md). |
| `switch.glass_panes_<display>_wake_word` | Listen for a wake word on the mirror (mirror app 0.13.0 and later) | Off by default. Needs Voice on. |
| `switch.glass_panes_<display>_esphome_lock` | Accept ESPHome connections only from the paired Home Assistant (mirror app 0.13.0 and later) | On by default. A setting, under **Configuration**. See [Voice and Bluetooth](voice-and-bluetooth.md#home-assistant-cannot-connect-on-port-6053). |
| `media_player.glass_panes_<display>_speaker` | The mirror's speaker (mirror app 0.11.0 and later) | Sound only; Music Assistant can use it. See [Play music through the mirror](mirror-app/audio.md). |
| `media_player.glass_panes_<display>_screen` | A video, picture or song full screen over the pane (mirror app 1.0.0 and later) | See [Show videos and pictures on the mirror](screen-player.md). |
| `select.glass_panes_<display>_presence_sensitivity` | How big a change in light counts as someone: **Up close only**, **Near**, **Normal**, **Across the room**, **Anything it sees** | Same as **Notice people** under **Presence** on the mirror's page. |
| `select.glass_panes_<display>_presence_stays_on_for` | How long **Someone there** stays on after the last movement: 30 seconds to 10 minutes | Same as **Stays on after they leave** on the mirror's page. |
| `select.glass_panes_<display>_update_style` | How often the pane redraws: **Live**, **Calm**, **Still (e-ink)** | See [Keep the mirror running smoothly](performance.md). |
| `select.glass_panes_<display>_fade_in` | How gently the pane fades in when the light comes on: **Off** to **3 seconds** | |
| `switch.glass_panes_<display>_screen_follows_presence`, `number.glass_panes_<display>_away_brightness`, `sensor.glass_panes_<display>_brightness_now` | The mirror lights its own screen when it sees someone (mirror app 1.0.0, the Linux kiosk) | See "Screen follows presence" above. |
| `update.glass_panes_<display>_mirror_app` | A new mirror app or Linux kiosk release, installed when you press **Install** | Installing by itself needs the lemon glass panes 2AO image (or mirror-android-3), or the Linux kiosk. See [Update the mirror app](mirror-app/update-app.md). |
| `binary_sensor.glass_panes_<display>_page_loaded`, `sensor.glass_panes_<display>_memory_available`, `..._mirror_app_memory`, `..._mirror_app_running_for`, `..._mirror_app_version`, `..._clock_behind_home_assistant` | Diagnostic readings: whether the pane page loaded, memory, how long the app has run, its version, and how far the mirror's own clock is behind Home Assistant's (Mirror app 1.4.1) | Under **Diagnostic** on the device. See [Keep the mirror running smoothly](performance.md). |
| `switch.glass_panes_<display>_swipe_between_panes` | Swipe between panes (mirror app 1.0.0 and later) | Off by default. Needs presence detection on with the Linux kiosk, or with a Mirror app older than 1.1.0. See [Swipe between panes](swipes.md). |
| `switch.glass_panes_<display>_startup_logo` | Start-up logo (mirror app 1.2.0 and later) | On by default: the lemon tree logo above the loading bar while the mirror starts. Off shows only the bar. Words show only when a step is slow. |
| `select.glass_panes_<display>_screen_orientation` | Which way up the picture is: **Portrait**, **Landscape**, or either one upside down (mirrors whose app or kiosk can turn its picture) | Under **Configuration**. For a mirror hung on its side or upside down. Make the panes wide to fill a sideways screen (step 3). See [compatibility](compatibility.md). |
| `button.glass_panes_<display>_reload_page` | Load the mirror's page again (any mirror app version, the Linux kiosk) | Under **Configuration**. For a page that looks stuck or out of date; the mirror shows its current pane again. Also **Reload page** under **Diagnostics** on the mirror's page in the builder. |
| `button.glass_panes_<display>_forget_esphome_key` | Make the mirror forget its ESPHome encryption key (mirror app 0.13.0 and later) | Under **Configuration**. For when adding the mirror in ESPHome again fails with a key error. See [Voice and Bluetooth](voice-and-bluetooth.md#home-assistant-says-invalid-encryption-key). |

These entities need mirror app 0.10.3 or newer, unless the table says otherwise. They appear when a display has a mirror address and disappear when it is removed. For a few seconds after Home Assistant starts they show an unknown value.

### Voice and Bluetooth proxy (mirror app 0.13.0)

The mirror can be a voice assistant with its own microphone and speaker, listen for a wake word, and act as a Bluetooth proxy. All three are off until you switch them on. Setup, what the mirror shows while it listens, privacy and troubleshooting are in [Voice assistant, wake word and Bluetooth proxy](voice-and-bluetooth.md).

### Quiet hours (screen off at night)

1. Open **Settings > Devices & services > Lemon Glass Panes**, then the display's device.
2. Set **Screen quiet hours start** and **Screen quiet hours end** (for example 23:00 and 07:00).
3. Set **Screen mode** to **Off in quiet hours**. On the mirror's page, choose **Screen: Off in quiet hours** and set the two times there.

How each mode behaves:
- **Off in quiet hours:** the screen turns off when quiet hours start and on when they end. In between, you can turn the **Screen** switch on; this mode changes it again at the next start or end.
- **Always on** and **Always off:** Lemon Glass Panes puts the screen back within 30 seconds if the mirror restarts or something else switches it, and the Screen switch refuses the other state until you pick Manual or Off in quiet hours.
- **Manual** (default): Lemon Glass Panes does not switch the screen.

To switch the screen on another signal (nobody home, a bedtime scene), leave the mode on Manual and switch **Screen** from your own automation.

#### Different days or times

Quiet hours are the same every day. For anything else (work nights only, a later start at the weekend), set **Screen mode** to
**Manual** (**You or your automations decide** on the mirror's page) and let two automations switch **Screen**. This one turns it
off at 23:00 from Sunday to Thursday; make a second one with `switch.turn_on` for the mornings.

```yaml
alias: Mirror screen off on work nights
triggers:
  - trigger: time
    at: "23:00:00"
conditions:
  - condition: time
    weekday: [sun, mon, tue, wed, thu]
actions:
  - action: switch.turn_off
    target:
      entity_id: switch.glass_panes_<display>_screen
```

In the automation editor: **When** > Time, **And if** > Time and location > Time (tick the days), **Then do** > Switch > Turn off.
A [Schedule helper](https://www.home-assistant.io/integrations/schedule/) works too: draw the week, then switch **Screen** on when
the schedule turns on and off when it turns off.

## Web API (a login is required for all of it)
Any logged-in user can read, so a display runs as a read-only user.
- `GET /api/glass_panes/bindings`, `PUT /api/glass_panes/bindings` (administrators)
- `GET /api/glass_panes/panes/<pane id>`: one pane (a saved one wins over the shipped one)
- `GET /api/glass_panes/displays`, `GET /api/glass_panes/displays/<id>`: includes the `entity_id` that switches it
- `POST /api/glass_panes/displays/<id>/pane` with `{"pane": "<pane id>"}`: the display now shows that pane (its select follows). Allowed for that display's own login and for administrators; the mirror app and the Linux kiosk call it after a swipe. `403` for anyone else, `404` for an unknown display or pane
- `POST /api/glass_panes/displays/<id>/gesture` with `{"gesture": "swipe_up"}` (`swipe_left`, `swipe_right`, `swipe_up` or `swipe_down`): a gesture was made at that display's mirror. Its **Gesture** event entity (`event.glass_panes_<display>_gesture`) fires with that event type, for automations. Allowed for that display's own login and for administrators; the mirror app calls it for every swipe it takes (Mirror app 1.1). Only the word is sent. `400` for another gesture, `404` for an unknown display.
- `GET /api/glass_panes/slideshow?folder=<folder>&w=<width>&h=<height>` (optional `name`): the photos in a Home Assistant media folder, as expiring signed addresses of copies shrunk to that size. `GET /api/glass_panes/photo` serves one of them (shrunk and cached; it needs a login or one of those signed addresses).
- `GET /api/glass_panes/picture_url?entity=<entity id>&w=<width>&h=<height>`: an expiring signed address for the current picture of an `image` or `camera` entity, or a media player's cover art. `GET /api/glass_panes/picture` serves it, shrunk to fit and never cached.
- `GET /api/glass_panes/feed?pane=<id>&widget=<id>`: the stories of that saved pane's news feed (`rss`) widget: `title`, `items` (`title`, `link`, `time`, `summary`, newest first, plain text), `hash` (changes only when the stories do) and `problem`. Home Assistant fetches the feed when its copy is older than the widget's `refresh_minutes` and never on a timer; the address always comes from the saved pane, so a display's login cannot make Home Assistant fetch anything else. A failed fetch keeps the last stories and says why
- `GET /api/glass_panes/forecast?entity_id=<weather entity>&type=<daily|hourly|twice_daily>` and `GET /api/glass_panes/todo?entity_id=<todo entity>&status=<needs_action|completed>`: the answer of `weather.get_forecasts` or `todo.get_items` for one entity, in the same shape as `/api/services/...?return_response` (`{"service_response": {<entity>: ...}}`). Any signed-in login that may read the entity can use them, so a display keeps its read-only login: Home Assistant refuses a read-only login every service call and logs each refusal as a failed login. A forecast type the entity does not offer answers an empty `forecast` list. The player and the mirror app read forecasts and to-do items over the websocket first and use these while it is not connected yet.

The player, the shipped panes and the schemas are also served **without** a login at `/glass_panes/player/`, `/glass_panes/panes/` and `/glass_panes/schema/`, and the icon shapes at `/glass_panes/icons?names=home,thermometer`; those only ever hold layouts and code, never entities.

## Websocket API (used by the sidebar builder panel, `/glass-panes`, admins only)
Any logged-in user can read. Every command that changes something needs an administrator. A refused or invalid request gets an error with a plain-language reason, and nothing is changed.

| Command | Fields | Result |
|---|---|---|
| `glass_panes/panes/list` | | `panes`: id, name, description, `source` (`shipped` or `user`), `customized`, widget count |
| `glass_panes/panes/get` | `pane_id` | `pane`, `source` |
| `glass_panes/panes/save` (admin) | `pane` | the list. Checked against the schema and the extra rules (unique widget ids, on the canvas, flow references) |
| `glass_panes/panes/create` (admin) | `name`, optional `description`, optional `copy_from` | `pane` and the list. A blank pane or a copy of one; the id is made from the name (`Movie Night` -> `movie_night`, then `_2`, ...) and never changes |
| `glass_panes/panes/update` (admin) | `pane_id`, optional `name`, optional `description` | the list. Renames only the label: the id, so every automation that uses it, stays the same |
| `glass_panes/panes/delete` (admin) | `pane_id` | the list. Only a saved pane; refused while a display is showing it |
| `glass_panes/displays/list` | | `displays` |
| `glass_panes/preview_pane` (admin) | `display_id`, `pane` (a whole pane, unsaved), optional `bindings`, optional `seconds` (10-600, default 120) | `{ok, seconds}`. Shows the pane on the display for that long, then puts the display's own pane back. Nothing is saved. The builder's live preview on a mirror uses it |
| `glass_panes/cards/status` (admin) | none | `{url_path, title, icon, ready, count}`: whether the dashboard that holds the `ha_card` widgets' cards (`glass-panes-cards`) exists, and how many card widgets the saved panes have. Home Assistant only lets a person make a dashboard (`lovelace/dashboards/create`, which the builder sends); after that every pane change rewrites its views, unless someone edited it (`state` is then `edited`) |
| `glass_panes/cards/sync` (admin) | optional `force` (true: also replace a dashboard someone edited) | the status plus `result`: `saved`, `same`, `missing` (no dashboard yet), `not_storage` (a YAML dashboard has that address; never written over), `edited` (it holds something Lemon Glass Panes didn't write, so it is left alone and a repair issue is raised) or `failed` |
| `glass_panes/cards/parse` (admin) | `text` (a card as YAML or JSON, up to 64 KB) | `{card}`, or an error saying why it is not one card. No `!secret` / `!include` |
| `glass_panes/groups/list` (admin) | none | `groups`: reusable widget groups you saved (each with `id`, `name`, `widgets`, `bindings`) |
| `glass_panes/groups/save` (admin) | `name`, `widgets`, `bindings` | `group` and `groups`. The widgets are checked as a pane would be; their bindings may hold your entity ids, so groups are private storage and never shipped |
| `glass_panes/groups/delete` (admin) | `group_id` | `groups` |
| `glass_panes/displays/save` (admin) | `display` | `display` (same fields as the service) |
| `glass_panes/displays/delete` (admin) | `display_id` | `displays` |
| `glass_panes/displays/login/create` (admin) | `display_id` | `token` (shown once, never stored), `user`, `display`. Makes a dedicated read-only, home-network-only user for the display with one long-lived token; replaces an existing login. Websocket only: there is deliberately no service for this |
| `glass_panes/displays/login/revoke` (admin) | `display_id` | `display`. Removes the display's user and so its token |
| `glass_panes/mirror/pair` (admin) | `display_id`, `endpoint` (the address on the mirror's screen; empty when pairing a mirror again keeps the saved one), `code` (the six-digit code on its screen), `base_url` (the Home Assistant address the mirror should load) | `display`. Pairs the mirror: Home Assistant makes the display's read-only login and hands it to the mirror directly. The token goes nowhere else. This is **Pair with a code** in the builder |
| `glass_panes/mirror/show_code` (admin) | `display_id` | Pair again without a cable: Home Assistant asks the mirror, with its key, to show a new pairing code (`/pair/open`, the mirror's `pair_again` capability: app 1.3.1, Linux kiosk 0.1.5). The code still pairs it. Answers the mirror's `{ok, note}`. |
| `glass_panes/mirror/connect` (admin) | `display_id`, `endpoint`, optional `key`, optional `clear_key` | `display`. Saves the mirror app's address (`host`, `host:port`, `http://host:port`; nothing else: a login, path or query in it is refused; an empty address disconnects). `key` is **write-only**: it is stored and never returned by anything, only `key_set` (true/false). Giving a different address drops the saved key, so a key made for one device is never sent to another. |
| `glass_panes/mirror/status` (admin) | `display_id` | Same as the `get_mirror_status` service, plus `endpoint` and `key_set` (admin only). |
| `glass_panes/mirror/presence` (admin) | `display_id`, `enabled` | `{ok, presence}` |
| `glass_panes/mirror/tune` (admin) | `display_id`, any of `scans`, `vscans`, `hold`, `thr`, `fps`, `report` | `{ok, applied}` |
| `glass_panes/mirror/swipe_panes` (admin) | `display_id`, `panes` (pane ids in swipe order, at most 30; `[]` = all panes) | `{ok, panes}` |
| `glass_panes/mirror/gesture_tune` (admin) | `display_id`, any of `arms`, `hands`, `sensitivity` (`low`, `normal`, `high`), `rotation` (0, 90, 180, 270), `mirrored` | The mirror's answer. Same as the tuning fields of `set_mirror_swipes` |
| `glass_panes/mirror/gesture_setup` (admin) | `display_id`, `action` (`start`, `stop` or `forget`) | The mirror's answer. Same as `set_up_mirror_gestures` |
| `glass_panes/mirror/brightness` (admin) | `display_id`, `level` (0-100) | `{ok, brightness}` |
| `glass_panes/mirror/audio` (admin) | `display_id`, `action` (`status`, `pause`, `resume`, `stop` or `volume`), `level` (0-100, with `volume`) | `{ok, audio}` where `audio` is the speaker's state (`state`, `volume`, `title`, `artist`, `position_s`, `duration_s`, `error`) for `status`, and `null` for the others. Needs Mirror Kiosk app 0.11.0. |
| `glass_panes/mirror/measure` (admin) | `display_id`, `confirm` (true) | Same as the `measure_presence_cost` service. Takes about half a minute. |
| `glass_panes/mirror/log` (admin) | `display_id`, `boot` (`current`, the default, `previous`, or a run number) | `{ok, events}`: the last 200 lines of the mirror app's diary for that run (what it did and why: page loads, restarts, native mode). The app never writes a token there. |
| `glass_panes/mirror/screen_capture` (admin) | `display_id`, `percent` (25-100, default 50: the picture's size) | `{ok, image, bytes}`: a picture of what the mirror's screen shows now, as a PNG `data:` address. Taken by the mirror app from its own window (never the camera), passed straight back and stored nowhere. Websocket only, because the picture can show calendars and names. Needs Mirror app 1.0.0 or the Linux kiosk 0.1.0. |
| `glass_panes/media/list` | | `media`: every uploaded picture and video (id, name, kind, size, created) with an expiring signed `url` a display can load without a login |
| `glass_panes/slideshow/list` | `folder`, optional `w`, `h`, `name` | `items` (expiring signed addresses of copies shrunk to w by h), `names` (the file names, same order) and `count` for the photos in a media folder; with `name`, only that one photo (`problem: photo_not_found` when it is not there). Also `GET /api/glass_panes/slideshow?folder=&w=&h=&name=`. Used by the Photo slideshow widget and a pane's `photo_background` |
| `glass_panes/feed/get` | `pane`, `widget`, optional `url` (administrators only: try an address not saved yet) | Same as `GET /api/glass_panes/feed` |
| `glass_panes/media/add` (admin) | `file_id`, optional `name` | `media`, `all`. Takes a file the browser already sent to Home Assistant's `/api/file_upload` into the library. Checked by its contents (JPEG, PNG, GIF, WebP images up to 25 MB; MP4, MOV, WebM videos up to 100 MB); anything else is refused with the reason |
| `glass_panes/media/delete` (admin) | `media_id` | `all`. Refused while a saved pane uses the file |
| `glass_panes/bindings/get` | | the bindings document |
| `glass_panes/bindings/set` (admin) | `bindings` | the bindings document |
| `glass_panes/widgets/list` | | `widgets`: every widget type and the entity slots it takes (what the builder's palette and entity picker are made from), custom widgets included; `custom`: the custom widgets folder, what was found there and what was skipped |
| `glass_panes/widgets/reload` (admin) | | the same answer, after reading `config/glass_panes/widgets/` again (the builder's **Look again**) |

### The mirror's Screen (casting)
A display whose mirror has the `cast` capability (Mirror app 1.0.0, the Linux kiosk) gets a second media player, **Screen** (`media_player.glass_panes_<display>_screen`), next to its Speaker. `media_player.play_media` with a video, a picture or a song shows it full screen over the pane; the pane comes back when it ends or is stopped. It takes an `http://` or `https://` address, or an item from Home Assistant's media browser (the browser lists only videos, pictures and music; Home Assistant signs the address when it points at itself). Pause, play, stop, seek and volume work as on any media player. `extra: {title: ...}` names it. Nothing else is sent: never a file on the mirror, never an address on the mirror itself.

Casting straight from a phone (FCast) is not available yet; it is on the [roadmap](roadmap.md). The Screen's `source` attribute says what is playing (`home_assistant`).

## Display settings: how Home Assistant talks to a mirror
A display can have the address (and optionally a key) of a Mirror Kiosk app's control server ([mirror app API](mirror-app/api.md)). Only Home Assistant calls it, never the browser. A page opened over https cannot call a plain http address, and the key must not reach the browser. The rules:
- **Mirror commands answer in two ways.** A request that cannot be done (no such display, no mirror set up, a value outside its range, a measurement not confirmed) is an error with a reason. A mirror that cannot be reached, or says no, is a normal websocket result with `ok: false` and a plain-language `error` (the services raise an error with the same text instead). Nothing raises into the websocket.
- **Fixed paths only**: `/status`, `/presence/on`, `/presence/off`, `/presence/tune`, `/brightness/<n>`, `/screen/on`, `/screen/off`, on the address you typed. Redirects are never followed (a mirror that answers with one is refused). Timeouts are 6 seconds, answers over 64 KB are ignored, and only the status fields documented above are passed on.
- **What a kiosk can do** comes from its `/status` (the [kiosk API contract](mirror-app/api.md#0-the-kiosk-api-contract-kiosk-api-1)): `platform`, `board`, `kiosk_api` and `capabilities`. The mirror status (`glass_panes/mirror/status`) passes them on as `kiosk`, and a control whose call the kiosk does not list is unavailable (for example the Screen switch). A kiosk that sends no list (the Android app before 0.13.0) is taken to be the Android app of its version.
- **The key** is sent to the mirror in the `X-Glass-Panes-Key` header (pairing sends the login in `X-Glass-Panes-Token`), so it is never part of an address. Mirrors that don't list `key_header` (app 1.3.2, Linux kiosk 0.1.6 and older) get `?key=` instead. Either way it crosses the home network as plain http: anyone who can watch that traffic can read it. It is stored in `config/.storage/glass_panes.displays`, written readable by the Home Assistant user only. It is never returned by a websocket command, service or web endpoint, never logged, and scrubbed from any text coming back from the mirror. It can only be set with `glass_panes/mirror/connect` (the builder), not through any service, so automations and agents never handle it. Deleting the display deletes it.
- **One waiting call per mirror.** A mirror that lists `events` gets one `/events` request that it answers when presence, the speaker, the Screen or the page changes (or after 25 seconds). Its entities then read the mirror at once, and their own timers ask once a minute instead of every 3 and 10 seconds. Older mirrors are asked on the timers as before.
- The display endpoints and `displays/list` (readable by any logged-in user) show only `has_mirror` and `key_set`, not the address.
- **Memory numbers are measured**: they come from the mirror's `/status` at the time shown in `measured_at`. Nothing is estimated.

## Uploaded pictures and videos
Uploads go to Home Assistant's own `/api/file_upload` first (any logged-in user can reach it; 100 MB limit), then an administrator's `glass_panes/media/add` moves the file into `config/glass_panes/media/` and records it. Files are never served as plain static files. `GET /api/glass_panes/media/<id>` needs a login or a signed link (`authSig`). The link is made with Home Assistant's `async_sign_path` for its read-only content user, is valid for 7 days, and is regenerated each time the list is read. `GET /api/glass_panes/media` lists them with those links. A widget uses a file with `options.media: "<id>"` (image and video widgets).

## The player
`/glass_panes/player/index.html?display=<id>` follows a display: it looks the display up, uses its select entity, its timezone and its current pane, and switches panes live when the select changes. A pane saved from the builder is loaded from the API before the shipped file. The select's `pane_revision` attribute (a 12-character fingerprint of the pane on screen and its bindings) changes when that pane or its bindings are saved; the player and the mirror app's native renderer load the pane again when it does, without a switch. See `docs/player.md` for every address option.

## After an update
- **Player files** (`player/`) are served straight from disk. A HACS update is enough; then refresh the page (Ctrl+F5 if it looks old).
- **Pane files** (`panes/`) are read from disk each time the integration sets up, and the player loads panes through the API. So after an update, **reload the integration** (Settings > Devices & services > Lemon Glass Panes > the three dots > Reload) to serve the new panes.
- **Python code** (anything in `custom_components/glass_panes/*.py`, `services.yaml`, `translations/`, `manifest.json`) needs a Home Assistant restart, as for any integration.
- Saved panes, displays and bindings are never touched by an update or a reload.

## Where things are stored
Home Assistant's own storage, in `config/.storage/`: `glass_panes.bindings`, `glass_panes.panes` (saved panes only), `glass_panes.displays`, `glass_panes.screen` (screen mode and quiet hours per display). A stored file that fails its checks when read back is ignored with a warning. It is never half-trusted.
