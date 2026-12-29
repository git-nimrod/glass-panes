# Lemon Glass Panes: pane schema (version 1)

## The idea in one paragraph
A **pane** is a **1080x1920 portrait canvas** (or a **1920x1080 wide** one, for a mirror hung on its side) holding positioned **widgets**.

A pane file is *layout only*: widget types, pixel positions, styling and options. It names **no entities**. The link between a Home Assistant entity and a widget lives in a separate **bindings** file, keyed by pane id and widget id.

That has two benefits:
- A pane can be shared, shipped as an example or exported without leaking anyone's house.
- A new user can drop panes in first and bind entities "at their own leisure".

## Files (all under `custom_components/glass_panes/`)
| File | What it is |
|---|---|
| `schema/pane.schema.json` | JSON Schema for a pane (canvas, style, every widget's options). |
| `schema/bindings.schema.json` | JSON Schema for the bindings file. |
| `schema/widgets.json` | Registry: each widget type and the entity **slots** it accepts (kind, allowed domains, required or not). |
| `panes/*.json` | The three shipped example panes: `mirror`, `house` and `video`. (Earlier versions also shipped `morning`, `night` and `off`. They were removed in 0.10.6, and you can make your own.) |


## Pane
```json
{
  "schema_version": 1,
  "id": "mirror",
  "name": "Mirror",
  "canvas": { "width": 1080, "height": 1920 },
  "background": "#000000",
  "brightness": 35,
  "widgets": []
}
```

`canvas` is `{ "width": 1080, "height": 1920 }` (tall, the default) or `{ "width": 1920, "height": 1080 }` (wide). Nothing else is accepted, and every widget must stay inside it. A pane keeps the shape it was made with; the builder's **Shape** setting turns it, keeping each widget's size and moving it to the same part of the screen.
- `id`: lowercase letters, digits, `_`. Must match the file name. It is what a display's `select` entity will list.
- `background`: `#000000` is see-through on a two-way mirror, so only widgets "float".
- `own_background`: only with a theme. `true` keeps the pane's own `background` (true black `#000000` when it has none) behind the theme's text colours instead of the theme's background. On a two-way mirror only pure black is see-through, so a theme's lit background, even a dark one, shows as a visible rectangle; this is how a themed pane stays black. In the builder it is the **Theme background** box beside Theme: a dark theme starts with it unticked (true black), and ticking it brings the theme's own background. A light theme (`cream`, `paper`) has dark text and needs its own light background, so it can't drop it. Absent or `false`: the theme's background, exactly as before. Agents set it with `save_pane`.
- `theme`: optional colour theme, one of `moss cream creamnight midnight paper slate`. A theme sets the pane's background and the named colours (see Themes below) in one go. When set, it replaces `background`, unless the pane also sets `own_background: true` (next item). Leave it out for the original look.
- `photo_background`: optional photos behind every widget, from a Home Assistant media folder (the same folders the Photo slideshow widget uses). `{"folder": "photos/family"}` is a slideshow of the whole folder; add `"photo": "lake.jpg"` (one file name in that folder) for just that photo. Slideshow extras: `interval_s` (5 to 86400 seconds, default 300), `shuffle` (default on), `fade` (crossfade, default on). `dim` (0 to 0.8, default 0) lays a dark veil over the photo so text on top stays readable. Home Assistant shrinks each photo to the screen size before the display gets it, so full-size originals are fine, and a display holds at most two photos at a time. A photo is not see-through on a two-way mirror (only black is). In the builder: **This pane > Background photo**. Leave it out for none: then nothing is loaded.
- `brightness`: optional backlight percent to request while the pane shows.
- `burn_in_saver`: optional, `true` to let the whole pane drift a few pixels over about 40 minutes, so a screen that is on for hours never holds the same pixels. Too slow to notice. (Now playing has its own `burn_in_saver` option for just that widget.)
- `motion`: optional. `{"widgets": "fade"}` makes widgets that "show when" rules switch on and off fade in and out instead of popping, over `fade_s` seconds (0.6 to 2, 0.6 when left out; **Fade length** in the builder). Panes made from Lemon Glass Panes 0.10.10 on start with it; older panes stay as they were until you tick **Fade** in the builder. A display that asks for reduced motion never fades.
- At most 128 widgets per pane, and at most 64 of them always built (a Lululemon Studio mirror has about 950 MB of RAM). A widget that can wait for its "show when" rule (see [Widgets that share a spot](#widgets-that-share-a-spot)) doesn't count toward the 64.

## Widget (common fields)
`id`, `type`, `x`, `y`, `w`, `h` are required. Everything is in canvas pixels. A widget must stay inside the canvas.
- `style`: `font`, `size` (px), `weight`, `color`, `opacity`, `align`, `italic`, `uppercase`, `letter_spacing` (px), `line_height`.
- `align` (`left`, `center`, `right`) works on every widget that holds text or a list. That includes sports rows, people, now playing and the light dots.
  - A list of rows (sports, people) moves as one block. A centered list keeps its columns lined up with each other instead of centering each row on its own.
  - `progress_ring` fills its box, so move or resize the box instead.
  - The `house` example centers its sports section and the section title above it.
- `color` is a token (`fg dim faint accent warn good bad`) or `#rrggbb`.
- `font` is one of the bundled open-licence fonts (the main ten: `inter outfit jost space-grotesk jetbrains-mono`, and the formal set `cormorant-garamond playfair-display montserrat lora dm-serif-display`) or a system stack (`system-sans system-serif system-mono`). `galactic` is an alien alphabet for decorative text (a fan-made font under the SIL Open Font License); it can't be read as English, so a clock in it can add `plain_line`. There are also 57 lookalike fonts (free fonts with the feel of famous paid ones and screen looks, such as `cinzel`, `gfs-didot`, `antonio`, `press-start-2p`); `schema/fonts.json` lists each id, its group and what it looks like. A font file only downloads when a pane uses it.
- `auto_height`: the widget's height follows its content instead of staying `h`. With nothing to show it takes no space.
- `flow`: `{ "after": <widget id or several>, "gap": <px>, "show_if": <widget id> }` places the widget below whatever it follows, wherever that ends up. A section that grows pushes the next one down instead of landing on it.
  - Empty things above are skipped over.
  - In the builder, dragging a widget that is placed below another keeps the link: up and down change `gap`, sideways changes `x`. The Unlink button (or choosing "Nothing") removes it.
  - A `divider` line only shows when something other than a divider is above it. A divider with `look: box` frames a group, so it is always shown (give it its own show-when rule to hide it).
  - `show_if` shows a widget (such as a section title) only while another widget has content.
  - `y` and `h` still hold the starting position for the builder.
- `show_when`: a rule that switches the widget on and off (see "Show when" below).
- `style_rules`: conditional formatting for a widget with an `entity` slot (entity value, progress ring, message, image). Up to 8 rules, checked in order; the first that holds changes the look, and the widget's own `style` applies when none does.
  - A rule is `{ "test", "value", "to", "attribute", "style" }`. `test` is `above`, `below`, `between` (both ends count, `to` is the high end), `is` or `is_not` (`value` is a state as text, or a list of texts).
  - `attribute` tests one attribute of the entity instead of its state. A state that is not a number never matches a number test, and nothing matches before the entity has loaded.
  - `style` may change only `color`, `size`, `weight`, `opacity` and `icon` (the icon of an `icon` widget, or the one beside an `entity_value`). The entity itself is bound as usual in the bindings file, so a rule never holds an entity id.
- A column's `style_rules` (on a `table`) work the same way, but look at each cell's own value, so one column can turn amber when a drive is long. Their `attribute` is ignored there.
- `when_hidden`: `collapse` (default) or `keep`. It sets what an off or empty widget does to the layout (below).
- Nothing is ever clipped or cut off with an ellipsis. Text wraps. If a fixed-size widget's content outgrows its box, the player's overflow check (below) reports it instead of hiding the extra.
- `options`: depends on `type` (below). Unknown options are rejected, so typos fail loudly.
- `z`, `name`: stacking order and a label for the builder.

## Themes
`theme` restyles a whole pane. The player puts the theme's colours on CSS variables on the pane's stage: `--gp-fg`, `--gp-dim`, `--gp-faint`, `--gp-accent`, and for the light themes `--gp-warn`, `--gp-good` and `--gp-bad`. Every widget that uses a named colour follows the theme. A colour written as `#rrggbb` stays exactly as written. The list lives in `player/themes.js`.

| Theme | Background | fg | dim | faint | accent | Look |
|---|---|---|---|---|---|---|
| (none) | `background` (default `#000000`) | `#f2f2f2` | `#8a8a8a` | `#5f5f5f` | `#6fb4ff` | The original look |
| `moss` | `#1f2a1c` | `#e6ecd8` | `#a3b08f` | `#7f8d6c` | `#b5c96a` | Deep olive green, soft sage text, lime-leaf accent |
| `cream` | `#f3efe0` | `#2b2a24` | `#625e50` | `#8a8678` | `#3f6b3a` | Warm cream paper, dark ink, forest-green accent (darker warn/good/bad) |
| `creamnight` | `#0d0b08` | `#efe8d2` | `#b9b093` | `#8c8570` | `#c9b36a` | The cream palette on a very dark warm background, for mirror glass (only dark is see-through) |
| `midnight` | `#0b1220` | `#e8edf7` | `#93a0b8` | `#66728a` | `#7aa8ff` | Near-black navy, cool white text, bright blue accent |
| `paper` | `#faf8f3` | `#141414` | `#55524b` | `#85817a` | `#8b1e1e` | Off-white newsprint, black ink, oxblood red accent (darker warn/good/bad) |
| `slate` | `#2b3138` | `#eceff2` | `#a0a9b3` | `#7b8590` | `#5fb3b3` | Blue-grey charcoal, light text, teal accent |

In the builder, while editing, the **Theme** menu above the preview switches the theme with an instant preview ("Original" removes it). The readability warning in the Text section checks against the theme's own background and colours. Big opaque pictures and videos are not recoloured.

## Show when (widgets that switch on and off)
Several widgets can share one area of the pane. Each carries a rule, and only the ones whose rule holds are shown. For example, the sports widget shows while a team plays today, and a photo fills the same spot when it does not.
```json
{ "id": "sports", "type": "sports", "x": 40, "y": 800, "w": 1000, "h": 300, "auto_height": true },
{ "id": "photo",  "type": "image",  "x": 40, "y": 800, "w": 1000, "h": 300,
  "options": { "media": "m_..." },
  "show_when": { "conditions": [ { "kind": "empty", "widget": "sports" } ] } }
```
With the sports option "Only on game day" on, `sports` has nothing to show on other days. It counts as "empty", so `photo` takes its place.

`show_when` is `{ "match": "all" | "any", "conditions": [ ... ] }`. `match` defaults to `all`, and you can have up to 8 conditions. The widget is shown while the rule holds. A widget with no `show_when` is always on. Condition kinds:

| `kind` | Fields | Holds when |
|---|---|---|
| `has_content` | `widget` | that widget is showing something (it is on and, if `auto_height`, not empty) |
| `empty` | `widget` | that widget is showing nothing. This is what makes a fallback: "show me when the other one is empty" |
| `entity` | `slot`, `test`, `value` | the entity bound to that slot meets the test. `test`: `is` / `is_not` (`value` is one text or a list, any of them; case does not matter), `above` / `below` (`value` is a number), `unavailable` (no value; holds when the state is `unavailable` or `unknown`, or the entity does not exist) |
| `time` | `from`, `to` (`"HH:MM"`) | the time is in the window, in the display's timezone. The start counts, the end does not. `from` later than `to` runs through midnight (`22:00` to `06:00` is the night). Equal times are refused |
| `days` | `days` (`mon` ... `sun`) | today is one of those days |

- **Entities never go in the pane.** An `entity` condition names a **slot**: `when_` plus a name, such as `when_door`. The entity id is kept in the bindings, next to the widget's other entities: `{ "<pane>": { "<widget id>": { "when_door": "binary_sensor.xyz" } } }`.
  - Exports, imports and shipped panes stay free of entity ids, and `set_pane_bindings` works as before.
  - A slot with no entity bound (or an entity not loaded yet) never holds, so the widget stays off. A shipped or imported pane behaves this way until someone binds it.
  - A `when_` slot takes exactly one entity id.
- **Conditions can look at other widgets**, so widgets can depend on each other. They cannot depend on each other in a circle. "A shows while B has content, B shows while A has content" is refused by the checks (builder and `save_pane`). So is naming a widget that is not in the pane, or the widget itself. A looping video (`video`) cannot take a rule, because the display app plays it by itself.
- **`flow.show_if: <id>` still works.** It is exactly a `has_content` condition on that widget, combined with `show_when` (both must allow it). The builder shows it as that condition and moves it into `show_when` the first time you edit the rule.
- **Day and time are separate conditions.** A window through midnight is judged on the clock alone. "Friday, 22:00 to 02:00" cannot be written as one condition, because Saturday 01:00 would fail the Friday test.

### Widgets that share a spot

Two or more widgets can take turns in one spot: a rain radar when rain is coming, a commute map on dry work mornings. Give each one a rule. A widget is only built while its rule holds, and taken down again when it stops, when all of this is true:

- its rule uses only `entity`, `time` and `days` conditions (a `presence` rule fades the widget in and out, so it stays built);
- it has a fixed height (no `auto_height`) and no `flow`;
- no other widget looks at it through `has_content`, `empty`, `flow.after` or `flow.show_if`;
- it isn't a whole-screen decoration (`options.whole_screen`), and the pane doesn't fade widgets (`motion.widgets: "fade"`).

Such a widget fetches nothing and uses no memory while it's off, and it doesn't count toward the 64 widgets a pane may have built at once (a pane holds up to 128). Every other widget is built when the pane loads, as before. The player page does this with integration 1.4.2, the Android app's own renderer from Mirror app 1.4.2; an older app builds every widget, so keep a pane at 64 widgets or fewer while a mirror runs one. The builder always builds every widget, so you can edit the ones that are off.

### When it is off or empty: close the gap, or keep the space
`when_hidden` is set per widget.
- `collapse` (the default): an off widget, or an `auto_height` widget with nothing to show, takes no space. Whatever `flow`s below it moves up.
- `keep`: the widget holds its box height `h`, so the widgets below stay where they are. If it is shown with more content than `h`, it takes the taller height.

Use `keep` where a jumping layout would bother you, for example a warning slot in the middle of a column.

### Preview only
The builder can force a widget on or off so you can see both layouts. Use the eye on its box, "Preview on/off" in the toolbar, or the inspector. This is never saved, and the pane does not know about it. The player takes `?force=sports:hide,photo:show` for the same purpose.

### How the player evaluates it
`player/conditions.js` is a pure module (no page, no Home Assistant). The unit tests run it in Node with a frozen clock.

The engine re-evaluates the rules:
- when a watched entity changes
- when a widget's size changes
- on the minute boundary, but only if some rule uses time or days (it lays out again only if a time rule actually flipped)

Nothing runs per frame.

## Widget types
Besides the built-in types below, a type can be `custom:<name>`: a widget someone added in `config/glass_panes/widgets/<name>/` ([Custom widgets](custom-widgets.md)). Its options are described by its own `widget.json` and are not checked when a pane is saved, so a pane that uses one stays valid if the folder is renamed or removed.

| Type | Shows | Entity slots | Notable options |
|---|---|---|---|
| `clock` | Time | none | `style` (`digital` the default, `analog` a traditional round face, or `alarm` a bedside alarm clock, `words` (the time in words to the nearest five minutes: It's twenty past ten), `flip` (hour and minute cards that turn over when they change; `card_colors` `mixed`/`light` or `dark`), or `bars`: no dial or numbers, twelve bold bars and block hands in the text colour, to match the poster calendar), `face` (`light` or `dark`, for the two round looks), `timezone` (a name such as `America/Chicago`; empty = the display's own), `orientation` (digital only: `horizontal` one line, `stacked` hours over minutes with seconds and AM/PM in a small row below, `sideways` reading top to bottom along a narrow strip; stacked and sideways size their digits to the box), `format` 12h/24h, `hide_meridiem`, `show_seconds` (digital: the seconds; round looks: a red second hand; bars: a thin dim one), `plain_line` (one-line digital: a small second line with the time in ordinary digits, for a clock in the `galactic` font; the Galactic look sets it), `second_timezone` + `second_label` (a small line under any clock look with a second zone's time and, when it differs, its weekday) |
| `date` | Date | none | `format` (19 formats: month first like `weekday_full_month_day` Tuesday, November 24 or `mdy` 11/24/26; day first like `weekday_day_month` Tuesday 24 November, `dmy` 24/11/26, `dmy_dots` 24.11.2026; and `iso` 2026-11-24; the schema lists them all), the date always stays on one line and shrinks if the box is too narrow, `day_offset` (1 = tomorrow), `prefix`, `timezone` (as on the clock), `cards` (`none`, or flip cards that fill the box: `stack`, `big`, `row`; they turn over at midnight), `card_colors` (`mixed`, `dark`, `light`), `show_week` (`none`, `iso`, `us`: adds Week 48) |
| `countdown` | Days until a date | `calendar` (optional) | `target` (`MM-DD` every year or `YYYY-MM-DD` once), `label`, `match` (with a calendar: the next event whose name contains it), `style` (`big` or `line`), `hide_when_done`, `done_text` |
| `text` | Fixed text | none | `text`, `fit` (`shrink` keeps one line and shrinks to fit) |
| `image` | An uploaded image, or the picture of an `image` or `camera` entity | `entity` (optional: an image or camera entity) | `media` (a picture from the media library; set by Upload in the builder), `fit`, `refresh_s` (how often an entity's picture is asked for again: default 10 s for a camera, 300 s for an image entity, which also updates the moment its state changes). `asset` (a plain file name) is the older way and still works. With an entity bound and no `media`, the entity's picture is shown, shrunk to the widget's size by Home Assistant first |
| `slideshow` | Photos from a Home Assistant media folder, one after another | none | `folder` (a folder inside a media folder, such as `photos/family` or `local/photos/family`), `interval_s` (5 to 86400, default 60), `shuffle` (default on: every photo once before any repeats), `fit` contain/cover, `fade` (crossfade, default on). Photos are shrunk to the widget's size by Home Assistant before the display gets them |
| `video` | Full-screen loop (played natively by the display app) | none | `media` (a video from the media library), or `sources` (older: file names, tried in order) |
| `divider` | A rule line (add one wherever you want a break; none are on `house` by default), or a rounded box that frames a group | none | `thickness`, `style` (`solid`, `dashed`, `dotted`, `double`, `fade`), `look` (`line` or `box`), `radius`, `fill`, `fill_opacity` |
| `icon` | A symbol from the bundled Material Design Icons library (7,400+ icons) | `entity` (optional: with no `icon` option it shows the entity's own icon, and style rules can swap it) | `icon` (a name such as `thermometer` or `door-open`, or `auto`) |
| `table` | Rows and columns: each bound entity is a row; each column shows its name, state, one attribute or fixed words | `rows` (several entities) | `columns` (up to 8: `header`, `source` = `name`/`state`/`attribute`/`text`, `attribute`, `text`, `format` = `auto`/`time`/`date`/`datetime`/`relative`/`duration`/`number`/`raw`, `decimals`, `unit`, `duration_unit`, `align`, `style_rules`), `show_header`, `max_rows` |
| `message` | A rotating line, or an entity's text | `entity` (optional) | `lines`, `rotate_minutes`, `prefix`, `suffix`, `look` (`plain`, `bubble`: a manga-style speech bubble, `thought`: a thought bubble), `tail` (`left`, `right`, `none`), `bubble_color` (`#rrggbb`, default white with dark ink) |
| `entity_value` | Any entity's value, or one of its attributes | `entity` | `label`, `look` (`plain`, `tile` or `chip`: a rounded card with the icon in a tinted circle, or a small pill), `show_icon`, `radius`, `icon` (an icon before the value: a name, or `auto` for the entity's own), `unit`, `decimals`, `attribute` (show an attribute such as a thermostat's `temperature` instead of the state), `format` (`auto`, `relative`, `time`, `date`, `datetime`, `raw`: how dates and times read), `raw_state` (keep `on` instead of Home Assistant's word, like "Open"), `keep_line_breaks` (plain look: each line break in the value starts a new line; off by default, so a value shows on one line. Pair it with `auto_height` so the box grows) |
| `weather` | Temperature, condition, high/low | `weather` | `layout` line/stacked, `show`, `day_offset` (tomorrow shows its high, then "low N°"), `icon` (`none` or `chibi`: a small round drawn icon with a little face, for every weather condition) |
| `calendar_agenda` | Upcoming events | `calendars` | `max_items`, `skip` (leave out the first N, e.g. what a "next up" line already shows), `day_offset`, `days`, `time_style`, `hide_when_empty`; `view` (`list`, or a grid: `month`, `two_weeks`, `week`), `cell` (`dots` or `titles`), `cell_items`, `week_start` (`sun`/`mon`, or `today`/`yesterday`/`two_days_ago` for a week or two-week grid that starts there and rolls with the date), `color_mode` (`single` or `per_calendar`), `calendar_colors` (#rrggbb per calendar, in order), `face` (`plain` or `poster`: bold numbers that fill the box), `grid_lines`, `week_numbers` (an ISO week column), `agenda_side` (`none`/`left`/`right`: today's events beside the grid, then tomorrow's), `agenda_width` (25-60 %; it gives width back, down to 25 %, when the days need it for event names). A grid always fills its box exactly. |
| `todo_list` | Open to-do items, as a list or as sticky notes | `list` | `max_items`, `bullets`, `hide_when_empty`, `look` (`list`, `sticky`: each item a paper sticky note, all the same size, soonest due first, with a Late / Today / weekday chip; an empty list shows nothing), `note_color` (`mixed`, `yellow`, `pink`, `blue`, `green`, `orange`) |
| `now_playing` | What is playing | `players` | `show_art`, `style` (`card` the default, `vinyl` or `cd`; see docs/player.md), `layout` (`side` the default, or `stacked`: the art on top as wide as the box allows, with the title, artist, album and player centred under it; give it a tall box), `cd_case` (cd look only, default on: the cover as a CD case with the disc sliding out of it), `paused_timeout_minutes`, `idle_text` (empty by default: nothing playing means nothing is drawn, so an `auto_height` widget takes no space) |
| `people` | Who is home | `people` | `avatar_size` |
| `lights_summary` | "N of M on" with a dot per light | `lights` | `show_dots` |
| `status_summary` | Calm "all good", or only what is wrong | `checks` | `ok_text`, `hide_when_ok`, `stale_days` |
| `progress_ring` | A percentage ring | `entity` | `warn_below`, `crit_below`, `warn_above`, `crit_above` |
| `sports` | Scores and next games | `teams` | `layout` line/rows/box, `max_games`, `show_next`, `game_day_only` (live games, tonight's game and a final only until midnight; never announces a later game. Off, a final stays until noon the next day, or 18 hours after the start if that's later), `show_logos`, `verbose_text`, `head_top` (rows layout: headline above the logos, for narrow columns), `show_series` (on by default: in the playoffs, the series status from Team Tracker's `series_summary`, such as "Series tied 2-2"). |
| `news` | Headlines | `feeds` | `max_stories`, `keywords`, `max_age_hours`, `rotate_minutes` (0 = always the newest; otherwise the next group of `max_stories` every that many minutes, round and round up to 12 stories), `same_size` (every headline at the widget's size) |
| `radar` | Weather radar in a frame made for glass: NOAA's live radar over a street map round your home, a radar camera or image entity, or any radar picture on the web | `entity` (optional: a `camera` or `image` entity; when bound it wins) | `source` (`entity`, `url`, or `live_map`), `zoom` (live_map: 3 to 10, default 7), `map` (live_map: `dark` or `light`), `show_home`, `show_scale`, `animate` (live_map: `presence` loops the last hour only while someone is at the mirror, the default; `on`; `off`), `url` (an https radar picture address), `grayscale`, `anchor` (`center`, `top`, `bottom`), `frame` (`rounded`, `square`, `circle`, `none`), `radius`, `border`, `dim` (percent darker, default 20), `fit` (`cover` or `contain`), `show_updated` and `updated_text` ("Updated 7:42 pm": an image entity's own time, a camera's fetch time), `label`, `refresh_s` (0 = every 2 minutes for a camera, 10 for an image entity). Unbound, it shows an empty frame that says what to bind |
| `ascii_art` | Decoration: text art in a monospace font (JetBrains Mono, SIL Open Font License) | `weather` (optional: a weather entity, for `show: weather`) | `show` (`art`, `clock`: the time in big `#` digits, `weather`: an ASCII weather picture and the temperature), `art` (`coffee`, `cat`, `mountains`, `rocket`, `sun`, `moon`, `plant`, `waves`, `heart`, `house`: all drawn for Lemon Glass Panes; or `custom`), `text` (your own art when `art` is `custom`), `look` (`green` or `amber` terminal, or `plain` in the widget's colour), `scanlines`, `cursor`, `fit` (size the characters to the box; default on), `format` (clock 12h/24h) |
| `sparkles` | Decoration: little twinkles and optional five-point stars scattered through the box, a new scatter each day | none | `count` (0-60), `min_size`, `max_size`, `palette` (`pastel`, `rainbow`, `gold`, `silver`, `ice`, `custom` with `colors`: a list of `#rrggbb`), `stars` (0-60), `star_min_size`, `star_max_size`, `star_palette`, `star_colors`, `change` (`daily` or `never`), `twinkle` (a slow fade; off = perfectly still), `whole_screen` (scatter over the whole pane, behind every widget), `keep_middle` (leave the middle, where your face is, clear), `shape` (`twinkle` or `kira`: thin four-ray glints in the anime style) |
| `art_pond` | Decoration ("Lily pond"): cut-outs from Claude Monet's *Water Lilies* paintings (public domain, built in), or your own cut-outs, arranged like a pond strip, a new arrangement each day | none | `set` (`monet_lilies`, the default, or `own`), `pieces` (with `set: own`: (up to 40 `{media, role}`: an uploaded picture's id and `base` (groups, like lily pads), `accent` (on top of a group, like flowers) or `edge` (along the bottom, like grass)), `clusters`, `per_cluster`, `accents`, `edge`, `size` (a near group's width), `depth` (far groups smaller, higher and faded), `change` (`daily` or `never`). An exported pane leaves your own pieces out |
| `weather_particles` | Decoration ("Weather particles"): rain, a downpour, a storm with soft lightning flashes, lightning alone, snow, sleet, hail, fog or wind through the box. Snow piles up and puddles form along the bottom, wind blows leaves across and sways the pane's other widgets. Give it the whole pane (1080 x 1920 at 0, 0) and put it behind everything | `weather` (optional: a weather entity, to follow the weather), `snow_depth` (optional: a snow depth sensor, for the real depth of the pile) | `effect` (`auto`, the default: follows the bound entity, nothing in clear or cloudy weather, or while no entity is bound; or always `rain`, `downpour`, `storm`, `lightning`, `snow`, `sleet`, `hail`, `fog`, `wind`), `amount` (`light`, `medium`, `heavy`), `speed` (`slow`, `medium`, `fast`), `slant` (-30 to 30 degrees; not set: from the entity's wind with `auto`, else straight down), `lightning` (flashes in a storm, on by default), `color` (one `#rrggbb` for every drop), `opacity` (10-100, default 80), `ground` (snow piles and puddles, on by default), `blowing` (`seasonal`, the default, `leaves`, `petals`, `snow`, `off`: what wind of 13 mph / 21 km/h or more blows across), `hemisphere` (`north`, `south`, for the seasons), `sway` (the other widgets rock gently in wind, on by default), `frost` (frost in the corners when it is freezing and damp, on by default) |
| `moon` | Sky: tonight's moon with its real shadow, worked out from the date with standard astronomy formulas (no entity needed) | `entity` (optional: the Moon integration's sensor for its phase names, or Lunar Phase's from HACS, which also gives how much is lit, the next full and new moons and rise and set times) | `look` (`realistic`, `photo` NASA's picture of the real moon for this hour, public domain, loaded from NASA, `line` in the widget's text colour, `glow`), `layout` (`stacked`, `side`, `moon` only), `show_name`, `show_percent`, `show_next` (the next full moon, or the next new moon on a full-moon night), `show_rise` (moonrise and moonset, when the bound sensor gives them, as Lunar Phase from HACS does), `hemisphere` (`north`, `south`: seen from the south the lit side swaps) |
| `flights` | Sky: the planes over your home, from a flight-tracking integration installed from HACS | `entities` (FlightRadar24's `Current in area` sensor, or Flights Above's `Flights overhead` sensor plus its `Flight 1..n` sensors) | `look` (`overhead` the nearest plane as a card, `radar` a round scope with home in the middle, `board` an airport-style list), `units` km/mi, `max_flights` (board), `labels` (radar), `radius_km` (radar), `empty_text` |
| `ha_dashboard` | A Home Assistant (Lovelace) dashboard view (guide: [Show a Home Assistant dashboard on the mirror](dashboards.md)), every card it holds, inside the pane. Size it to the whole pane for a dashboard-only pane (**New pane > A dashboard** does that, with fit on). On the Android mirror the app draws the cards itself, sharp at the glass's resolution; a card it can't draw shows Home Assistant's own frontend in that spot. Elsewhere it loads Home Assistant's frontend (more memory) and needs the player opened from Home Assistant itself | none (the display's own login must be allowed to see the dashboard) | `path` (`lovelace/0`, `dashboard-mirror/kitchen`), `fit` (the biggest size at which the whole view fits the box, re-checked every 10 minutes), `zoom` 0.5-2 (with `fit`, the biggest it may get), `hide_header`, `transparent`, `dark` |
| `ha_card` | One Lovelace card from your dashboards (built-in or HACS), drawn by Home Assistant itself (guide: [Show one card](dashboards.md#show-one-card)) | none | `card` (the card as JSON, exactly as in a dashboard), `templates` (`button_card_templates` / `decluttering_templates` it uses), `theme`, `source` (where it was picked from, for the builder), `fit` (default on), `zoom`, `transparent`, `dark` |
| `camera` | A camera live (WebRTC, video only; guide: [Live cameras on a pane](cameras.md)), only while the widget is on screen and, by default, while someone is at the mirror; nothing otherwise, never stills. On the Android mirror the app plays the camera's HLS stream natively (app 1.0.0), one camera at a time; a camera with only WebRTC (Wyze through wyzeapi), and every camera elsewhere, plays in the page over WebRTC | `entity` (a `camera.*` entity) | `look` (`plain`, `rounded`), `fit` (`cover`, `contain`), `live` (`presence`, `always`), `when_off` (`card`, `hide`), `label`, `radius` |
| `petals` | Decoration: cherry-blossom petals drifting down through the box (CSS animation, stopped when the device asks for reduced motion), or scattered and still | none | `count` (0-40), `min_size`, `max_size`, `palette` (`sakura`, `plum`, `white`, `autumn`, `custom` with `colors`), `motion` (`fall` or `still`: a new still scatter each day), `speed` (`slow`, `medium`, `fast`), `opacity` (percent) |
| `rss` | Headlines from any RSS or Atom feed address | none | `url` (the feed's address), `max_stories` (1 to 10, default 3), `refresh_minutes` (10 to 1440, default 30), `skip_teasers` (default on: questions, "here's why" and WATCH: items are left out), `max_headline_chars`, `show_source`, `show_summary` (a line or two of each story, at 78% of its headline), `show_time`. Home Assistant fetches the feed and keeps a copy; the display only asks Home Assistant and redraws only when the stories change. A feed nobody shows is never fetched |


`sports` expects Team Tracker style sensors. Team Tracker is a HACS integration that you install separately. `news` expects Home Assistant `event` entities from the Feedreader integration. Both are optional extras. A pane without those widgets needs neither. (Checked Dec 16, 2026 against the [Team Tracker README](https://github.com/vasqued2/ha-teamtracker) for `team_logo`, `opponent_logo`, `quarter` and `clock`, and Home Assistant's [feedreader event entity](https://github.com/home-assistant/core/blob/dev/homeassistant/components/feedreader/event.py) for `title`, `link`, `description` and `content`.)

## Bindings
```json
{
  "schema_version": 1,
  "bindings": {
    "<pane id>": {
      "<widget id>": { "<slot name>": "<entity id>" }
    }
  }
}
```
A slot value is one entity id, a list of entity ids, or (for `status_summary` and `news`) a list of rules: `{ "entity", "name", "text", "bad", "ok", "below", "above", "filter", "from", "to" }`. On a `status_summary` check, `from` and `to` (`HH:MM`, the display's time zone, both or neither, two different times) make it warn only in that part of the day; a `from` later than `to` runs through midnight.

Slot names, kinds and usual domains come from `widgets.json`. The exception is slots named `when_...`. They hold the one entity of a "show when" condition (see above) and are not in the registry.

Nothing has to be bound. An unbound widget draws nothing (or its empty text), so every shipped pane renders with no bindings at all.

### Where bindings are kept
Bindings live in Home Assistant's own storage (`config/.storage/glass_panes.bindings`). They sit behind a login and never go in the folders that are served publicly.

There are two ways in or out over HTTP and services, plus the builder's own websocket commands (`glass_panes/bindings/get` and `glass_panes/bindings/set`). All are checked against the same rules (`custom_components/glass_panes/bindings.py`, which agrees with `schema/bindings.schema.json`):
- **Web:** `GET /api/glass_panes/bindings` returns the document to any logged-in user (so a display can run as a plain non-admin user). `PUT /api/glass_panes/bindings` replaces it and needs an administrator. A bad document is refused with a list of what is wrong and nothing is saved.
- **Services:** `glass_panes.get_bindings` returns the document. `glass_panes.set_bindings` with `bindings: { <pane id>: { <widget id>: { <slot>: ... } } }` replaces it. Only administrators can use it, the same rule Home Assistant's own admin services follow.
- Setting bindings replaces everything, so send the whole document.

## Icons
Icons are Material Design Icons (Pictogrammers, Apache 2.0; the licence text ships in `player/icons/LICENSE-mdi.txt`). A display never downloads the library: it asks Home Assistant for the icons its pane draws (`/glass_panes/icons?names=home,thermometer`) and gets back just those paths, a few hundred bytes each, so the mirror holds nothing it does not draw. Icon names are written without the `mdi:` prefix. Icons from other sets (such as `hue:`) are not included and show nothing.

## Decorations and anime-inspired looks

The decorations (`sparkles`, `petals`, `ascii_art`) need no entity. They are drawn by `player/fun.js`, which a display loads only when the pane it shows uses one of them (or a stacked or sideways clock, a radar, or chibi weather icons).

The anime-inspired looks are our own drawings and effects in that style: falling sakura petals, kira glints (`sparkles` with `shape: kira`), manga speech and thought bubbles (`message` with `look: bubble` or `thought`) and chibi weather icons (`weather` with `icon: chibi`). They borrow nothing from any real anime or manga: no characters, logos, names or art.

Anything that moves (petals, `twinkle`, the ASCII cursor) uses only cheap CSS transform and opacity animation and stops when the device asks for reduced motion. On a mirror, the still versions (`motion: still`, `twinkle: false`) cost the least.
