# Getting started

This guide installs Lemon Glass Panes, builds a first pane and puts it on a screen. Steps 1 to 6 work with any web browser as the screen; step 7 covers the Lululemon Studio mirror.

You need:
- Home Assistant (the project is tested on 2026.10).
- HACS.

## 1. Install

1. In HACS, open the three-dot menu (top right) and choose **Custom repositories**.
2. Paste `https://github.com/git-nimrod/glass-panes`, set the type to **Integration**, and click **Add**.
3. Find **Lemon Glass Panes** in HACS and click **Download**. Then restart Home Assistant (**Settings > System > Restart**).
4. Go to **Settings > Devices & services > Add integration**, search for "Lemon Glass Panes", and click **Submit**. You can add it only once.
5. Open **Lemon Glass Panes** in the sidebar. Only administrators see it. If it is missing, reload the browser page and check that you are signed in as an administrator.

## 2. The builder's layout

- **Panes** lists your screens. The built-in example panes have no entities bound, so they show empty states until you pick your own entities.
- The top bar has one chip per mirror: **‹Mirror› shows ‹Pane›**. Each mirror shows one pane at a time, and the gear on its chip opens that mirror's page.
- The light / dark button in the top bar changes the builder's own colours only.
- **Mirror view** draws the pane as it looks behind glass, marks the edges of the real screen, and warns you when a widget sits outside the safe zone.

![The builder: your panes on the left, and a preview of the selected pane (big clock, sports scores, headlines and a radar map) in the middle](images/builder-panes.png)

## 3. Make a pane

1. Go to **Panes > +** and enter a name. Lemon Glass Panes makes the pane's id from the name. The id never changes, so you can rename the pane later.
2. Press **Edit**. The editor opens next to the canvas.
3. Search for one of your entities (for example a weather entity, a calendar or a sensor). Lemon Glass Panes suggests a widget for it. Click the widget to place it on the canvas.
4. For widgets that need no entity (clock, date, text, picture, video, divider, message), press **Add** and look under **Widgets**.

   ![Edit mode: the moon widget selected on the canvas, with its looks and settings on the right](images/builder-edit.png)
5. Drag a widget to move it. Drag a corner to resize it. Widgets snap to a 40 px grid, and also to where they were when you began editing, to the screen's edges and middle, and to the edges of other widgets, so a widget that sits between grid lines (a pane an assistant made, for example) can be put back. Hold **Alt** while dragging to place it on any pixel. The arrow keys move the selected widget one grid step; with **Shift**, one pixel.

   ![Dragging a widget across the canvas and back](images/builder-drag.gif)

   The align and distribute buttons line up a selection. Undo and redo are in the top bar.
6. Press **Save**. The builder warns about widgets that may be hard to read (low contrast, or text too small to read across a room). A warning does not block saving.

**A mirror hung on its side:** set the mirror's **Screen orientation** to **Landscape** (or **Orientation** on the Screen card of its page), then make wide panes: pick **Wide** under **Shape** when you make the pane, or in **This pane** for an existing one. Turning a pane keeps widget sizes, so tidy the layout afterwards. A tall pane on a sideways mirror shows as a strip in the middle. Needs Lemon Glass Panes 1.3.0; on the Android app the web player draws wide panes ([compatibility](compatibility.md)).

**Home Assistant dashboards:** choose **Start from > A dashboard** when you make a pane, or press **Add** and pick **Home Assistant dashboard** on the **Widgets** tab. See [Show a Home Assistant dashboard on the mirror](dashboards.md).

**Live cameras:** search for a camera entity and place the **camera** widget. It plays live only while it is on screen and, by default, while someone is at the mirror. See [Live cameras on a pane](cameras.md).

**Pictures and videos:** select a picture or video widget and choose **Upload** in the panel on the right. You can pick a file from a computer, or a photo or file from a phone. Lemon Glass Panes stores uploads in protected storage, not a public folder. Limits: pictures up to 25 MB, videos up to 100 MB, no SVG files.

**Finding a widget:** press **Add**. The **Widgets** tab shows every widget with a small live preview and what it needs (for example "a weather entity", with links to integrations that make one). Type in the search box (`camera`, `weather`, `calendar`) to look through all of them, or use the chips to browse by kind.

**Saved sets:** select two or more widgets and press **Save as a set** to reuse them on any pane (**Add > Saved sets**). The download button next to a set saves it as a file to share: it holds only the widgets and their looks, never your entities or uploaded pictures. **Import a set…** adds a file someone shared. **Shared sets** lists sets other people made; **Add to my sets** copies one in, then you drop it into a pane and bind your own entities. To share yours there, see [Shared widget sets](../shared-sets/README.md).

### Themes, fonts and looks

- **Theme** (the menu above the preview while you edit) restyles the whole pane: `moss`, `cream`, `creamnight`, `midnight`, `paper` or `slate`. **Original** removes the theme. A two-way mirror only shows dark colours well, so use **Cream Night** (cream text on a dark background) on a mirror. **Cream** and **Paper** are bright and suit a tablet or wall panel.
- **Fonts** are in the Text section of a widget's settings. A font downloads only when a pane uses it.
- **Look** changes a widget's style with one click. For example, a clock can be digital, a clock face or an alarm clock, and Now playing can be a card, a vinyl record or a CD.

  ![Picking a different look for a clock, one click each](images/builder-looks.gif)
- **Time zone** on a clock or date widget shows another place's time, such as `America/Chicago`.
- **Burn-in saver** (on Now playing) moves the block a few pixels over 40 minutes so a screen left on for hours does not hold the same pixels. It is off by default.

## 4. Add a mirror

A new mirror running the Lemon Glass Panes app (0.12.0 or newer) or the Linux kiosk shows a six-digit code and its address. To get the software onto a mirror first, follow the install guide for your board in the [README](../README.md#set-up-a-mirror) or on [lemon.glass](https://lemon.glass/guides/), which also covers the mirror's hardware and other projects.

1. Press **Add mirror** in the top bar (it reads **Add mirror** until you have one; after that it is at the top of each mirror's page).
2. Type the code and the address, and enter a name (for example "Hall mirror"). If the screen shows the code but no address, the mirror wasn't on Wi-Fi yet when it drew the screen. No restart needed: take the address from the installer window or your router's device list. The mirror shows up there as `android-` followed by its serial number (or just the serial number); an IP scanner finds it too. Restarting the mirror while it shows the code is fine as well.
3. Press **Add and pair**. Home Assistant creates the mirror's login and sends it to the mirror. You do not see or copy a token.

The mirror's page opens. Its first line shows the connection: **Connected**, **Signed in with a link**, or **Not connected yet** (pair again under **Connection**). More detail: [installing the app, step 7](mirror-app/install-app-lululemon-studio.md#7-start-the-app-and-point-it-at-your-display).

**Mirror app older than 0.12, or a browser (no code on the screen):**
1. On the mirror's page, under **Connection**, open **Fine-tune** and press **Make a sign-in link…**.
2. Enter a name and press **Add and make the link**.
3. Copy the sign-in link and token. The builder shows them once, and Lemon Glass Panes does not store the token.
4. Send them to the mirror with `adb`, as in [installing the app, step 7a](mirror-app/install-app-lululemon-studio.md#7a-get-your-player-address-from-glass-panes), or open the link in the browser.

The display's **id** is its name in lowercase with underscores: "Hall mirror" becomes `hall_mirror`. The card shows it in grey under the name, as part of `select.glass_panes_hall_mirror`. The **Open this display's player** link on the card contains the exact id.

The login is a separate, read-only Home Assistant user for that one display, and it only works from your home network. It can read whatever a pane might show and can't control anything; it may only change which pane its own display shows. **Revoke** deletes the user. **Replace** makes a new login and stops the old one working.

**What each screen shows:** the strip at the top of the builder has one chip per display, such as "Hall mirror: House". Open a chip to switch that display to another pane. On the Panes tab, a pane that a display is showing has a "Showing on Hall mirror" tag; click it to open that display. Both update when an automation switches a display.

## 5. Switch panes automatically

Each display gets a `select` entity (for example `select.glass_panes_hall_mirror`) whose options are your panes, and one button entity per pane. Use them in automations like any other entity:

```yaml
# Switch to your own "Night" pane after 22:00
automation:
  - alias: Mirror night pane
    trigger:
      - platform: time
        at: "22:00:00"
    action:
      - action: select.select_option
        target:
          entity_id: select.glass_panes_hall_mirror   # use your display's entity
        data:
          option: night                                   # the id of a pane you made, here one named "Night"
```

The `glass_panes.show_pane` action does the same. Any trigger works: presence, a door, a media player starting, a scene.

### Widgets that switch on and off

1. In edit mode, click a widget and find **Show when** in the panel on the right.
2. Leave it on **Always**, or choose **Conditions** and **+ Add a condition**. A condition can be:
   - another widget has something to show, or has nothing to show,
   - an entity is in a state (for example a door sensor is `on`),
   - a time of day,
   - certain days of the week,
   - someone is at the mirror.
3. For an entity condition, press **Choose entity...** and pick the entity. Until you pick one, the widget stays off.

**Example:** place a photo on top of a sports widget and give the photo the condition "Sports has nothing to show". On days without a game, the photo fills that space.

Without a rule, a widget with nothing to show takes no space, and the widgets below it move up.

Related controls:

- **Close the gap / Keep the space** (below the rule) sets what the widgets underneath do when this widget is off or empty: move up, or stay in place.
- **Place below** makes a widget follow another one down the screen, so a shorter or missing widget above leaves no gap.
- The **eye** on a widget's box, **Preview on/off** in the toolbar, and the **Preview** row in the panel force a widget on or off in the preview. They change only the preview and save nothing.
- **Fade** (in the toolbar while editing) fades widgets in and out when their rule switches them. New panes start with it on. The pane's **Fade length** sets the time (0.6 to 2 seconds).

### Recipe: show the pane when someone walks up

With this recipe the mirror shows plain glass until someone stands in front of it, then the widgets fade in. It needs a mirror with presence detection on.

1. Open your pane and press **Edit**. Turn on **Fade** in the toolbar.
2. Click each widget that should appear, then choose **Show when** > **Conditions** > **+ Add a condition** > **Someone is at the mirror**.
3. Leave widgets that should always show (for example a small clock) on **Always**. Pure black is see-through on the mirror, so with every widget off the mirror shows plain glass.
4. To change how long the screen stays lit after someone leaves, open the mirror's page (the gear on its chip in the top bar), set **Screen** to **Lights up when someone walks up**, and set **Stays lit after you leave**.

To switch whole panes instead, open the mirror's page and pick **Pane when someone walks up** under **What it shows**, then **Go back after nobody is there for** (1, 2, 5 or 10 minutes). The mirror goes back to what it showed before, unless someone picked another pane in the meantime. Both are also entities on the mirror's device page (`select.glass_panes_<display>_walk_up_pane` and `select.glass_panes_<display>_walk_up_after`), so automations can change them. A walk-up automation made by an older version shows on the mirror's page with **Move it here**, which moves its panes to these settings and deletes the automation.

To change the backlight with presence, use the blueprint:
1. Open **Settings > Automations & scenes > Blueprints > Import Blueprint** and paste `https://github.com/git-nimrod/glass-panes/blob/main/blueprints/automation/glass_panes/presence_brightness.yaml`.
2. Create an automation from it. Pick the mirror's **Someone there** sensor and its **Brightness** number, the two brightness levels, and how long to wait before dimming. Someone walking back up cancels the wait.

With Mirror app 1.0.0 or the Linux kiosk, **Screen: Lights up when someone walks up** on the mirror's page does the same job on the mirror itself, without a round trip through Home Assistant. Use one or the other, not both.

To make the backlight follow the room's light instead, import `https://github.com/git-nimrod/glass-panes/blob/main/blueprints/automation/glass_panes/light_sensor_brightness.yaml` the same way. Pick a sensor that reports light in lux, the mirror's **Brightness** number, the light levels for a dark and a bright room, and the lowest and highest brightness. It changes the brightness at most once per wait (30 seconds by default) and ignores small changes. Use only one of the two blueprints per display: both set the same number.

### Presence and gestures: what each one watches

Both use the mirror's camera, and both work from changes in light only. No picture is kept or sent, and nothing recognises a face.

| | Presence | Gestures (swipes) |
|---|---|---|
| Question it answers | Is anyone in the room in front of the mirror? | Did someone at the mirror sweep a hand? |
| Where it looks | The camera's whole view, as far as **How close** allows | The **Gesture zone**: the middle of the view, and with **Close to the mirror only** on, near the mirror. With **Check someone is standing there** on, only with a person standing about where you stood in **Set up gestures** |
| What counts | Any movement | A sweep that starts from stillness, travels far enough, and then stops or comes back |
| What does not count | Nothing moving for **Stays on after they leave** | Walking through the room, coming into view, walking out of view, small movements far away |
| Settings | **Presence** on the mirror's page | **Gestures** on the mirror's page |

The two do not affect each other. Raising **How close** so presence notices someone across the room does not make swipes more sensitive, and a swipe does not need presence to be on.

A swipe to your left shows the next pane and a swipe to your right the one before. The pane changes about a fifth of a second after your hand stops, because the mirror waits to see that the movement ended. Swipes up and down are off until you choose what they do under **Swipes up and down** (Mirror app 1.1): tell Home Assistant, change pane, or both.

#### Leaving out part of the view (pets, a television, a doorway)

Under **Presence** on the mirror's page, **Ignore part of the view** leaves a strip of the camera's view out of both presence and swipes:

- **Floor** is for a pet that walks near the mirror. Start with a quarter and raise it if the pet still counts.
- **Top**, **Left** and **Right** are for things that move but are not people: a television, a curtain, a fan, a window, a doorway to a busy hallway.

A floor strip only covers pets near the mirror. A pet further away appears higher in the camera's view, above the strip. For that, switch on **Only notice something tall**. The camera sits at about head height, so a standing person's head is near the same line of the view however far away they are, and a pet stays well below it until it is several metres away. With this on, the mirror counts someone as there only when movement reaches that line, or is big enough to be someone right at the glass. Once someone is there, any movement keeps it on.

**Only notice something tall** needs **Set up gestures** to have run once, because that is where the mirror measures the line (your head, while you stand still). It can miss a small child, or someone who comes in sitting down. A pet cannot wake the mirror, but it can keep it awake for a while after you leave.

#### Teaching the mirror your swipes

**Gestures** > **Set up gestures…** on the mirror's page opens a setup screen, and the mirror shows the same steps. You teach it one sweep at a time (Mirror app 1.1):

1. Stand where you usually stand. The mirror draws you as a stick figure when it can see you, and tells you how to stand (step back, step closer, to your left or right) until it says this is a good spot. Press **Next**, or raise a hand to your head. Only the body points are used; the camera's picture is never shown, kept or sent.
2. Press **Teach** next to a gesture. Swipes to your left and to your right are needed; swipes up and down are optional.
3. Stand still until the mirror says **Go**, then make one sweep and let your arm come back.
4. The mirror shows what it caught, as an arrow over the figure and as a distance and time. Press **Keep** or **Redo**. To keep it without touching anything, raise a hand to your head.
5. Repeat. Ten of each gesture is best; six of each arm swipe is the least. After ten the mirror moves to the next gesture.
6. Press **Finish and save**.

To choose where it works, use **Where it should work** on the same screen. **Mark swipe area** asks you to stand at the left edge, the right edge and the back of where swipes should count; **Mark presence area** asks for the left and right edges of where the mirror should notice you. At each one press **Mark here**, or raise a hand to your head. A mark is saved straight away. Marked swipe sides replace the **Gesture zone** width until you pick a width again, and the presence marks set **Ignore part of the view** for the left and right.

Only sweeps you kept are learned from, so the arm coming back, or anything else that moved, does not count. The camera runs at its quickest frame rate while the setup is open and returns to normal afterwards. Teaching swipes up and down saves their numbers; choose what they do under **Swipes up and down**.

#### The standing check

**Set up gestures** also measures where you stand. While you stand still between sweeps the mirror looks at your outline and keeps one number: how wide your shoulders are in the camera's view. A setup that got that number switches **Check someone is standing there** on.

After that, a movement that looks like a swipe is taken only when the mirror finds a person:

- facing the mirror, with shoulders at least 60 % as wide as it measured (so up to about two thirds further back than where you stood),
- in the middle of the view, inside the **Gesture zone** (or the swipe area you marked),
- who was standing still there for about a second before the swipe, and whose shoulders did not move during it.

Someone walking past is side-on, so their shoulders look narrow however close they are, and someone across the room looks small. Neither changes the pane.

The check uses a body-outline model (17 body points, no face, numbers only). It looks about once a second while something is moving in view, every two seconds while someone stands there, and not at all in an empty, still room; one more look is taken when a swipe is about to count. It takes a little over a tenth of a second on the tested unit and starts while the mirror waits for your hand to stop, so a swipe is not slower. Run **Set up gestures** again if you move the mirror or stand somewhere else. **Forget setup** switches the check off.

In a dim room (picture brightness under 35) the model is not reliable, so the check steps aside and the movement rules decide alone.

#### In low light

The camera has no infrared light of its own, so it needs some light in the room. These are measurements from the tested unit; **Diagnostics** on the mirror's page shows the camera's picture brightness (0 to 255) for your room.

| Room | Picture brightness | Presence | Gestures |
|---|---|---|---|
| Lit (daylight or a lamp) | 35 and up | Works | Work, and the standing check runs |
| Dim (light through an open door) | About 6 to 9 | Works. Someone walking in is noticed in about a second | Not reliable. The camera slows to about 7 pictures a second to gather light, so a quick sweep is seen in too few pictures. Use a slower, wider arm sweep, or add light. The standing check is skipped |
| Dark (door closed, no lamp) | About 3 | Does not work. The camera sees no change at all | Do not work |

In a dim room the mirror lowers how much change it needs and asks the camera for longer exposures by itself. For a room that is dark when people walk in, choose another presence sensor (a radar sensor, for example) under **Presence** > **Also use a sensor**. That sensor only helps presence: gestures always need the camera, so they need light.
With Mirror app 1.0.0 or the Linux kiosk, **Light up when someone walks up** does the same job on the mirror itself, without a round trip through Home Assistant. Use one or the other, not both. See "Screen follows presence" below.

To make the backlight follow the room's light instead, import `https://github.com/git-nimrod/glass-panes/blob/main/blueprints/automation/glass_panes/light_sensor_brightness.yaml` the same way. Pick a sensor that reports light in lux, the mirror's **Brightness** number, the light levels for a dark and a bright room, and the lowest and highest brightness. It changes the brightness at most once per wait (30 seconds by default) and ignores small changes. Use only one of the two blueprints per display: both set the same number.

#### Screen follows presence (Mirror app 1.0.0, the Linux kiosk)

The mirror can light its own screen the moment its camera sees someone, and dim it again after they leave. It needs presence detection on.

1. Open **Lemon Glass Panes** in the sidebar and open the mirror's page (the gear on its chip in the top bar).
2. Under **Screen**, switch on **Light up when someone walks up**.
3. Set **Brightness while nobody is there** (0 is as dark as the panel goes; on the tested 2AO mirror Android keeps about 4 %).
4. Under **Presence**, **Stays on after they leave** sets how long it waits before dimming. **Fade in when the light comes on** under **Screen** sets how gently the light comes up.

In Home Assistant these are `switch.glass_panes_<display>_screen_follows_presence` and `number.glass_panes_<display>_away_brightness`. The **Brightness** number stays at the level you asked for; the **Brightness now** sensor shows what the screen really shows. If you use the presence brightness blueprint above for this mirror, switch that automation off.

### Entities Home Assistant creates for a mirror

After a display is connected to a mirror, Home Assistant adds these entities to the display's device:

| Entity | What it is | Notes |
|---|---|---|
| `number.glass_panes_<display>_brightness` | The backlight, 0 to 100 % | Shows the mirror's setting, read every 10 seconds. Unknown until something sets it. 0 is the panel's lowest light, not off. |
| `switch.glass_panes_<display>_presence_detection` | Camera presence on or off | Follows the mirror, including changes made on the mirror's page. Numbers only, never pictures. |
| `binary_sensor.glass_panes_<display>_someone_there` | On while the mirror sees someone | Home Assistant reads it every 3 seconds. No webhook needed. |
| `event.glass_panes_<display>_gesture` | A swipe was made at the mirror (Mirror app 1.1) | Fires with `swipe_left`, `swipe_right`, `swipe_up` or `swipe_down`. Use it as an automation trigger. Sideways swipes also change the pane by themselves. |
| `switch.glass_panes_<display>_screen` | The screen on or off (mirror app 0.13.0 and later) | Off is fully black on mirror-android-2 and later, and the mirror stays on the network. On images older than mirror-android-3, run `adb shell dpm set-active-admin com.nimrod.mirrorkiosk/.ScreenAdmin` once before the first "off". Unavailable with an older app. |
| `select.glass_panes_<display>_screen_mode` | **Manual**, **Auto (quiet hours)**, **Always on**, **Always off** | Starts on Manual. See "Quiet hours" below. |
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
| `binary_sensor.glass_panes_<display>_page_loaded`, `sensor.glass_panes_<display>_memory_available`, `..._mirror_app_memory`, `..._mirror_app_running_for`, `..._mirror_app_version` | Diagnostic readings: whether the pane page loaded, memory, how long the app has run, its version | Under **Diagnostic** on the device. See [Keep the mirror running smoothly](performance.md). |
| `switch.glass_panes_<display>_swipe_between_panes` | Swipe between panes (mirror app 1.0.0 and later) | Off by default. Needs presence detection on. See [Swipe between panes](swipes.md). |
| `switch.glass_panes_<display>_startup_logo` | Start-up logo (mirror app 1.2.0 and later) | On by default: the lemon tree logo above the loading bar while the mirror starts. Off shows only the bar. Words show only when a step is slow. |
| `select.glass_panes_<display>_screen_orientation` | Which way up the picture is: **Portrait**, **Landscape**, or either one upside down (mirrors whose app or kiosk can turn its picture) | Under **Configuration**. For a mirror hung on its side or upside down. Make the panes wide to fill a sideways screen (step 3). See [compatibility](compatibility.md). |
| `button.glass_panes_<display>_reload_page` | Load the mirror's page again (any mirror app version, the Linux kiosk) | Under **Configuration**. For a page that looks stuck or out of date; the mirror shows its current pane again. Also **Reload page** under **Diagnostics** on the mirror's page in the builder. |
| `button.glass_panes_<display>_forget_esphome_key` | Make the mirror forget its ESPHome encryption key (mirror app 0.13.0 and later) | Under **Configuration**. For when adding the mirror in ESPHome again fails with a key error. See [Voice and Bluetooth](voice-and-bluetooth.md#home-assistant-says-invalid-encryption-key). |

These entities need mirror app 0.10.3 or newer, unless the table says otherwise. They appear when a display has a mirror address and disappear when it is removed. For a few seconds after Home Assistant starts they show an unknown value.

#### Voice and Bluetooth proxy (mirror app 0.13.0)

The mirror can be a voice assistant with its own microphone and speaker, listen for a wake word, and act as a Bluetooth proxy. All three are off until you switch them on. Setup, what the mirror shows while it listens, privacy and troubleshooting are in [Voice assistant, wake word and Bluetooth proxy](voice-and-bluetooth.md).

#### Quiet hours (screen off at night)

1. Open **Settings > Devices & services > Lemon Glass Panes**, then the display's device.
2. Set **Screen quiet hours start** and **Screen quiet hours end** (for example 23:00 and 07:00).
3. Set **Screen mode** to **Off in quiet hours**. On the mirror's page, choose **Screen: Off in quiet hours** and set the two times there.

How each mode behaves:
- **Auto:** the screen turns off when quiet hours start and on when they end. In between, you can turn the **Screen** switch on; Auto changes it again at the next start or end.
- **Always on** and **Always off:** Lemon Glass Panes puts the screen back within 30 seconds if the mirror restarts or something else switches it, and the Screen switch refuses the other state until you pick Manual or Auto.
- **Manual** (default): Lemon Glass Panes does not switch the screen.

To switch the screen on another signal (nobody home, a bedtime scene), leave the mode on Manual and switch **Screen** from your own automation.

## 6. Share a pane

**Export** on a pane downloads a file with the layout only. **Import** loads one. Entities and uploaded files are not included, so the person importing binds their own.

## 7. Put it on a Lululemon Studio mirror

Installing the mirror software takes two steps, and the first one **permanently erases the mirror's original software**.

### Check the board before you flash

The lemon glass panes 2AO image (and the older `mirror-android` images) fits one board: the Qualcomm **MSM8916** board, `MIR63A0-00-P1`. The tested unit is **RevP21** (printed on a sticker on the main board, near the micro-USB and Ethernet end). Mirrors with the NXP board (FCC ID `VPYLBEE5HY1MW`, "Mirror 1.1") cannot use these images; they use the [Linux kiosk](mirror-linux/install.md) instead.

To check the board:

1. **Read the sticker** on the main board. It should say `MIR63A0-00-P1`. The "FW AD V1.01" sticker is not the board id. If yours says something else, stop and [open a report](https://github.com/git-nimrod/glass-panes/issues/new/choose).
2. **Ask the bootloader.** With the mirror in fastboot (Part 1, step 1), run `fastboot getvar product`. It must say `MSM8916`. Also compare the partition sizes with the [hardware page](mirror-app/hardware.md#what-the-bootloader-reports). If anything differs, stop.

### Overview of the install

You need a Windows computer with Google's `platform-tools` (`adb` and `fastboot`) and a micro-USB cable that carries data. The guides explain each step; this is a summary.

**Install Android and the app** ([full guide](mirror-app/install-android-lululemon-studio.md)). Download the `lemonglass-panes-2ao-v1.2.1209` release (lemon glass panes 2AO). Hold **VOL-** while the mirror powers on to enter fastboot. Then, from the folder with the download, run:

```powershell
.\install-mirror.ps1 -ImageDir C:\lemonglass-panes-2ao-v1.2.1209 -WifiSsid "Your network"
```

The installer checks the download, makes the mirror trust your computer's adb key, flashes the mirror, joins your Wi-Fi and shows a six-digit code. The first boot takes about 5 minutes. Then pair the mirror in Lemon Glass Panes: **Add mirror** in the top bar, then **Pair with a code**. The guide also covers the Windows USB driver and installing by hand on Linux.

**Older images only (1 and 2):** follow **Part 2: install the app** ([full guide](mirror-app/install-app-lululemon-studio.md)). Download `mirror-kiosk-v<version>.apk` from a release tagged `app-v...`, then run:

```bash
adb devices
adb install -r mirror-kiosk-v<version>.apk
adb shell pm grant com.nimrod.mirrorkiosk android.permission.CAMERA
adb shell "am start -n com.nimrod.mirrorkiosk/.MainActivity --es url '<HA address>/glass_panes/player/index.html?display=<display id>&kiosk=1&tokenkey=glass_panes_token' --es token '<display login token>'"
```

Part 2 explains where the display id and login token come from. The [command glossary](mirror-app/adb-commands.md) explains every command in both parts.

Other screens with a browser (a tablet, a wall panel) can open the display's sign-in link instead. This works but is tested less.

### The mirror's page

1. Open **Lemon Glass Panes** in the sidebar. Each mirror has a chip in the top bar: **‹Mirror› shows ‹Pane›**. Press the gear and name on the chip to open that mirror's page. With several mirrors, switch between them at the top of the page.
2. A paired mirror is already connected. To connect one by address instead, open **Connection > Fine-tune > Change address and key…** and type the mirror's address: the host, plus the port if it is not 8099 (for example `mirror.local:8099`). Add the mirror's key only if you set one on the mirror. Press **Save**. The field accepts only a host and port (no `user:password@`, no path).

Each group shows the few settings people change most. **Fine-tune** under a group opens the rest. A setting that needs a newer Mirror app says so, and one banner at the top names the version to update to.

| Group | What it holds | Under Fine-tune |
|---|---|---|
| Status | Connected or not, whether someone is there, app version, free memory | |
| **What it shows** | The pane showing now, **Pane when someone walks up**, **Go back after nobody is there for** | |
| **Screen** | One **When it’s on** choice (Always on, Off in quiet hours, Lights up when someone walks up, Always off, You or your automations decide) with its own settings, and **Brightness** | Screen fade-in, Update style, brightness while nobody is there |
| **Presence** | **Notice people** | Presence range, **Also use a sensor**, and with Mirror app 1.1 **Ignore part of the view** and **Only notice something tall** |
| **Gestures** | Swipe between panes, **Set up gestures**, the panes to swipe through | Sensitivity, arm and hand swipes, how the camera is turned, and with Mirror app 1.1 the **Gesture zone** |
| **Speaker and voice** | What the mirror is playing, volume, Pause, Resume and Stop | Voice assistant, Wake word, Bluetooth proxy |
| **Connection** | Pair again, time zone | Address and key, sign-in link, the player page, **Rename…**, **Remove this mirror** |
| Diagnostics (closed) | Memory, app version and update, swipe counts, exact presence numbers, **Measure what presence costs…** | |

**Brightness:** a pane can set its own brightness (**Brightness while this pane shows**, in the pane's settings). Whichever happened last wins: switching to that pane, or moving the mirror's Brightness slider. The mirror reloading its page or a save of the same pane doesn't count, so your slider setting stays. The Screen group says how many panes set their own.
| Section | What it holds |
|---|---|
| Status | Whether the page is loaded, which pane is showing, and whether someone is there |
| **Screen** | Screen on, Screen mode, quiet hours, brightness, fade in, and **Light up when someone walks up** (Mirror app 1.0.0) |
| **Presence** | Notice people, how close, how long it stays on, the walk-up automation, and **Also use a sensor** |
| **Gestures** | Swipe between panes, the panes to swipe through, **Set up gestures** (the mirror's screen leads you through ten swipes each way) and **Tuning** (Mirror app 1.0.0). See [Swipe between panes](swipes.md) |
| **Update style** | Live, Calm or Still (e-ink): how often the pane redraws. See [Keep the mirror running smoothly](performance.md) |
| **Speaker** | What the mirror is playing, volume, Pause, Resume and Stop. See [Play music through the mirror](mirror-app/audio.md) |
| **Voice and Bluetooth** | Voice assistant, Wake word and Bluetooth proxy switches |
| Diagnostics | Memory, app version and how long the app has been running. See [Keep the mirror running smoothly](performance.md) |
| Advanced | Exact presence numbers, **Measure what presence costs…** and the connection |

**Measure what presence costs…** asks first, then turns presence off for about 20 seconds, compares the mirror's memory before and after, and turns presence back on. It shows the numbers the mirror reported and when they were read.

Home Assistant talks to the mirror, not your browser, so Home Assistant must be able to reach the mirror's address. Lemon Glass Panes saves the key but never shows it again. To change it, press **Change connection...** and type a new one.

## 8. Agents and automations

Every builder action is also available as a service, with the same checks. An AI agent connected through Home Assistant's MCP Server can build a pane in a private draft and save it as a normal pane that you can then edit in the builder. See [agents.md](agents.md).

## Updating, backups and removing

- **Update:** when HACS shows a new release, click **Download**. Restart Home Assistant if the release notes say Python changed. Your panes, uploads and logins are kept. If the builder still shows the old version, reload the page.
- **Backups:** Lemon Glass Panes keeps its data in Home Assistant's storage (`config/.storage/` files named `glass_panes.*`) and its uploads in Lemon Glass Panes' media storage. A normal Home Assistant backup includes both. You can also export individual panes as files.
- **Removing:** go to **Settings > Devices & services > Lemon Glass Panes**, open the three-dot menu, and choose **Delete**. Then you can remove it in HACS.
  - Deleting the integration **revokes every display login**. Home Assistant deletes the "Lemon Glass Panes: ..." users, their tokens stop working, and signed-in displays go blank.
  - Home Assistant removes the pane `select` and button entities.
  - Your **panes, display list, bindings and uploaded pictures and videos are kept** (in `config/.storage/` and Lemon Glass Panes' media storage). If you add the integration again, they come back; pair each display again, or press **Set up a sign-in link…** on it.
  - To delete everything, stop Home Assistant and delete the `glass_panes.*` files and the uploaded media.
  - If you used **Home Assistant card** widgets, the **Lemon Glass Panes cards** dashboard stays too. Delete it in **Settings > Dashboards** if you don't want it.

### Remove an old or doubled-up mirror

This usually happens after a mirror gets flashed or set up again and paired with **Add mirror**. You end up with two mirrors (often both called "Mirror"), and the new one's entities get a `_2` on the end.

1. Open **Lemon Glass Panes** in the sidebar.
2. Click the gear on the old mirror's chip in the top bar. If both have the same name, the old one is the one you added first: its entities don't end in `_2`, and if the mirror came back on a new address, its **Status** says it isn't connected. Removing the one the mirror is actually using signs the mirror out, so check before you confirm.
3. In the **Connection** card, open **Fine-tune** and press **Remove this mirror**, then confirm.

That removes the mirror, its entities, its device in Home Assistant, its login and its screen schedule. Your panes stay. If your automations used the old mirror's entities, point them at the new one's (or rename the new mirror's entities in Home Assistant to drop the `_2`).

From 1.2.2 you can also do it from Home Assistant: **Settings > Devices & services > Lemon Glass Panes**, open the old mirror's device, then **⋮ > Delete**. It does the same thing. Don't use **Disable** for this: it only hides the device in Home Assistant, and the mirror stays in the builder.

To skip all this next time, use **Connection > Pair again…** on the existing mirror's page instead of **Add mirror** whenever you reflash or reset it.

For problems, see [troubleshooting.md](troubleshooting.md).
