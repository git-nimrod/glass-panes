# Lemon Glass Panes: player

The player is a static web page that draws one pane on its canvas: 1080x1920, or 1920x1080 for a wide pane. It scales the canvas to fit its window (1:1 on a display of the same shape); a pane of the other shape shows as a strip down, or a band across, the middle. The code is in `custom_components/glass_panes/player/`: plain ES modules, with no build step and no dependencies.

On an Android mirror with Mirror app 1.0.0, the app's native renderer draws most panes instead of this page; see [How Lemon Glass Panes works](how-it-works.md#the-mirror-app-and-the-linux-kiosk). The page still handles browsers, the Linux kiosk, the builder preview and widgets the native renderer cannot draw.

## Served by Home Assistant
The integration registers three folders as static web paths: `/glass_panes/player/`, `/glass_panes/panes/` and `/glass_panes/schema/`. It uses `hass.http.async_register_static_paths` with `StaticPathConfig` (checked in the 2026.10.4 source) and `cache_headers=False`, so browsers do not cache old files. Nothing else in the integration is served.

**Those paths are public.** The HA auth code never blocks a request, and the static handlers do not check it. Anyone who can reach Home Assistant can read these files without logging in. (This is read from the Home Assistant source; its documentation does not state it.) For that reason the folders hold only the player code, pane layouts (with no entities) and schemas.

**Entity bindings, tokens and anything personal must never be put in those folders.** Bindings are served from a login-protected endpoint instead (see below).

The player loads a pane from `GET /api/glass_panes/panes/<id>` first, so a pane saved from the builder takes priority over the shipped one. If that is not available, it uses the shipped files.

## Bindings from Home Assistant
With a real Home Assistant, the player fetches `GET /api/glass_panes/bindings` using the same token it uses for everything else. It fetches them again whenever the pane changes, so a change to the bindings shows up the next time the pane switches.

`?bindings=<url>` still overrides this with a file. If the endpoint is missing (an older integration), the widgets show their empty state. See `docs/pane-schema.md` for the endpoint and services.

## Try it with no Home Assistant
From the repo root:
```bash
python -m http.server 8765 --directory custom_components/glass_panes
```
Then open `http://127.0.0.1:8765/player/index.html?pane=house&mock=1&debug=1`. Swap `house` for `mirror` or `video` to see the others. `mock=1` invents data for every widget. In a browser window that is not portrait, the pane is scaled down to fit.

## First-time sign-in
A display signs in once and keeps the login on itself, in that browser's own storage.
- **Pairing (mirror app 0.12.0 and later, the Linux kiosk):** pair the mirror with the code on its screen (**Mirrors > Add mirror**). Home Assistant creates the login and sends it to the mirror.
- **Sign-in link (a browser, or an older app):** in the sidebar open **Lemon Glass Panes > Mirrors**, then press **Set up a sign-in link…** on the display.
  - Home Assistant makes a separate read-only user for that display ("Lemon Glass Panes: <name>"). It can only sign in from your home network. It gets one long-lived token, which the builder shows once.
  - Open the link it gives you on the display. The link carries the token in the part after `#`, which is never sent to any server. The player saves the token and removes it from the address.
  - **Replace** makes a new token (the old one stops working). **Revoke** removes the user and with it the token. Removing the display also removes its login.
- **By hand:** in Home Assistant click your name at the bottom of the sidebar, open **Security**, then **Long-lived access tokens**, then **Create token**. Paste it on the display's sign-in screen.
- Limits: the display's login can read every entity (Home Assistant cannot restrict a user to certain entities), but it can't control any device or change any setting. The one change it may make is which pane its own display shows (a swipe on the mirror). A login made before Lemon Glass Panes 1.0 is an ordinary user, which can also control devices: press **Replace** to make it read-only. Keep the display's link private, and use **Replace** if a device with it is lost. Services never hand out tokens, so an agent calling services never handles one.

## Address options
| Option | Meaning |
|---|---|
| `pane=<id>` | Pane to show (default `mirror`). |
| `display=<id>` | A display set up in Home Assistant (see `docs/api.md`): the player looks it up and uses its select entity, its timezone and its current pane. It switches panes live when the select changes. An explicit `pane=`, `follow=` or `tz=` still wins. |
| `follow=<entity>` | Follow an entity whose state is a pane id (normally the display's `select`) and switch panes when it changes. An unknown pane id is ignored and the current pane stays. |
| `mock=1` | Made-up data, no Home Assistant. |
| `bindings=<url>` | A bindings file (see `docs/pane-schema.md`). Without one, widgets show their empty state. |
| `tz=<zone>` | Timezone for every time shown, e.g. `America/Chicago`. Default is the device's own zone. A Lululemon Studio mirror's clock is stuck on UTC, so it needs this. |
| `ha=<origin>` | Home Assistant address if the player is not served by Home Assistant itself. |
| `panes=<url/>`, `assets=<url/>` | Where pane files and images/video live. |
| `kiosk=1` | Inside the Mirror Kiosk app only: lets the page set backlight brightness and play video natively through the app on the device itself. Off by default, so a normal browser never sends anything to a local port. |
| `tokenkey=<name>` | Look for the saved access token under this name in the browser's own storage (default `glass_panes_token`). This lets a device reuse a token saved by an older page, which helps on a display with no keyboard. Only the *name* goes in the address, never the token. The player never deletes a token saved under a borrowed name, even if it is rejected. |
| `force=a:hide,b:show` | Preview only: switch those widgets off or on regardless of their "show when" rules, to check both layouts of a pane. |
| `debug=1` | Show errors on screen. |

## Layout and the overflow check
Widgets can be `auto_height` and can `flow` below one another (see `docs/pane-schema.md`). Sections push each other down as they grow and collapse when empty. Nothing is clipped.

`window.glassPanesCheck()` measures every widget. It lists any widget whose content is bigger than its box, plus anything that would run off the bottom of the canvas. With `?debug=1`, those get a red dashed outline and are listed on screen.

Examples:
- Long team names make a sports section taller, and the widgets below it move down without overlapping.
- An empty sports section hides its title and one divider, and the widgets below move up.

## Empty sections
Nothing is drawn for an empty section.
- The shipped panes set `hide_when_empty` on their calendar lists, so there is no "nothing on the calendar" message.
- The now-playing widget draws nothing when idle.
- `auto_height` plus `flow` close the gap.
- A divider only shows between two things that have content. It does not show after nothing, right after another divider, or when nothing with content comes after it.
- A section title can use `show_if` to appear only while its list has something to show.

## Now playing
When nothing is playing (or a player has been paused longer than `paused_timeout_minutes`), the widget draws nothing. In the `house` example it is `auto_height`, and its title only shows while it has something (`show_if`). The whole section disappears and everything below moves up.

### Layout: side by side or stacked
The option `layout` places the art: `side` (the default) puts it beside the words, and `stacked` puts it on top, as wide as the box allows, with the title, the artist, the album and the player name centred on lines under it. It works with every look. A stacked widget needs a tall box: the art gets what is left after about 4.6 lines of words. In the builder, select the widget, then choose **Layout**.

### Looks: card, vinyl, CD
The option `style` picks the look: `card` (the default: album art with a glow, then the words), `vinyl` or `cd`. In the builder, select the widget, then choose **Look**.
- **vinyl**: a black record with grooves and a light streak. The album art is the round centre label (a plain coloured label when there is no art or `show_art` is off). While playing, the record turns slowly (one turn in 8 seconds) and a tonearm swings onto it. When paused, the record stops and the arm swings back to rest beside it.
- **cd**: a disc printed with the album art across its whole face, with a clear plastic ring round the centre hole. It is a plain silver disc when there is no art or `show_art` is off. With art, the cover is also drawn as a CD case on the left with the disc sliding out of its right side (option `cd_case`, on by default; in the builder, **CD case beside the disc (CD look)**). The case stays still and only the disc turns. The case is as tall as the widget and the whole picture is about 1.4 times as wide as it is tall, so give the widget enough width. It turns once in 6 seconds while playing and is still when paused. No tonearm.
- **Burn-in saver** (option `burn_in_saver`, off by default; in the builder, **Burn-in saver (very slow drift)**): the whole Now playing block drifts about 6 pixels around a small square, one lap every 40 minutes.
  - The movement is too slow to notice, and a screen left on for hours does not hold the same pixels.
  - It works with every look and animates `transform` only.
  - It stays on with the reduced-motion setting, because the movement is not visible.
- Idle is unchanged for every look. Nothing playing (or paused longer than `paused_timeout_minutes`) draws nothing, or `idle_text`.
- The record is as tall as the widget (the same square the card look uses for the art). The vinyl look adds about a third of that width on the right for the tonearm.
- **Performance on a low-power display:**
  - It is drawn with CSS only. There are no picture files, and the only image loaded is the album art.
  - The only animated property is `transform` (`rotate`). The disc spins, and the tonearm swings once when play starts or stops, each on its own layer.
  - There is no blur, shadow, filter, size or position animation, and no JavaScript timers or loops.
  - The spin exists only while a song is playing. Paused or idle, nothing moves.
  - With the system setting "reduce motion" (`prefers-reduced-motion`), the disc does not spin and the arm jumps into place.
  - The turn times (8 s for the record, 6 s for the CD) may change after testing on more mirrors.
- The builder's Demo data switch and a widget's "Preview with sample data" box play a made-up track with made-up art (a small inline drawing, nothing from the internet).

## Sports
Live games show the period ("3rd") or the break ("End of 2nd"), never a running game clock.
- During a break, the clock text wins: it shows "End of 2nd", "Halftime" or "Intermission". Team Tracker keeps the period number through a break, so the number alone would read "2nd".
- Otherwise the period comes from the sensor's `quarter` (or `period`) attribute when it is a number. Without one it is pulled out of the clock text ("3rd", "OT"). If neither gives one, it shows "Live". In the `box` layout the red dot comes before it ("● 3rd").
- The period is read from the sensor's attributes as described above. This has not been checked against every Team Tracker version. If a live game shows the wrong period, open an issue.
- Upcoming games still show their start time.
- In the `rows` layout, each game shows only its status beside the logos and score ("3rd", "Lions win · Final", "Spurs play at 7"). The matchup text and the TV network are left out, because the logos and score show who is playing.
- The "Next:" lines for games further out do name the teams, since there are no logos for those.
- Team and opponent logos come from the sensor's `team_logo` / `opponent_logo` URLs. The display must be able to reach those addresses.
- Previews with mock data use small lettered badges instead.
