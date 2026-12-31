# Getting started

Steps 1 to 6 work with any web browser as the screen; step 7 covers the Lululemon Studio mirror.

- Mirror already installed and paired from a [lemon.glass](https://lemon.glass/docs/) guide? Start at [3. Make a pane](#3-make-a-pane).
- No mirror, only a tablet, wall panel or browser? Do steps 1 to 3, then [Use a tablet, wall panel or browser](#use-a-tablet-wall-panel-or-browser).

You need:
- Home Assistant (the project is tested on 2026.10).
- Home Assistant 2026.11 or newer has the Marketplace built in. On 2026.10 you need HACS.

## 1. Install

On Home Assistant 2026.11 or newer, HACS is built in and called the **Marketplace**:

1. Go to **Settings > Marketplace** and select **Add from link** (top right).
2. Paste `https://github.com/git-nimrod/glass-panes` and select **Add**. If it asks you to connect GitHub, do that first.
3. Open **Lemon Glass Panes**, select **Install**, then restart Home Assistant (**Settings > System > Restart**).

On Home Assistant 2026.10, with HACS:

1. Open the three-dot menu (top right) and choose **Custom repositories**.
2. Paste `https://github.com/git-nimrod/glass-panes`, set the type to **Integration**, and click **Add**.
3. Find **Lemon Glass Panes** in HACS, click **Download**, then restart Home Assistant.

Then, on either version:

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

A new mirror running the Lemon Glass Panes app (0.12.0 or newer) or the Linux kiosk shows a six-digit code and its address. To get the software onto a mirror first, follow the install guide for your board in the [README](../README.md#set-up-a-mirror) or on [lemon.glass](https://lemon.glass/docs/), which also covers the mirror's hardware and other projects.

1. Press **Add mirror** in the top bar (it reads **Add mirror** until you have one; after that it is at the top of each mirror's page).
2. Type the code and the address, and enter a name (for example "Hall mirror"). If the screen shows the code but no address, the mirror wasn't on Wi-Fi yet when it drew the screen. No restart needed: take the address from the installer window or your router's device list. The mirror shows up there as `android-` followed by its serial number (or just the serial number); an IP scanner finds it too. Restarting the mirror while it shows the code is fine as well.
3. Press **Add and pair**. Home Assistant creates the mirror's login and sends it to the mirror. You do not see or copy a token.

The mirror's page opens. Its first line shows the connection: **Connected**, **Signed in with a link**, or **Not connected yet** (pair again under **Connection**). More detail: [installing the app, step 7](mirror-app/install-app-lululemon-studio.md#7-start-the-app-and-point-it-at-your-display).

### Use a tablet, wall panel or browser

A screen that shows no pairing code (any browser, or a Mirror app older than 0.12) opens a sign-in link instead:

1. On the mirror's page, under **Connection**, open **Fine-tune** and press **Make a sign-in link…**.
2. Enter a name and press **Add and make the link**.
3. Copy the sign-in link and token. The builder shows them once, and Lemon Glass Panes does not store the token.
4. Send them to the mirror with `adb`, as in [installing the app, step 7a](mirror-app/install-app-lululemon-studio.md#7a-get-your-player-address-from-lemon-glass-panes), or open the link in the browser.

The display's **id** is its name in lowercase with underscores: "Hall mirror" becomes `hall_mirror`. The card shows it in grey under the name, as part of `select.glass_panes_hall_mirror`. The **Open this mirror’s page in a tab** link on the mirror's page contains the exact id.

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

### Presence, gestures and the mirror's entities

- What presence and gestures watch, leaving part of the view out, the standing check, low light and the screen following presence: [Presence and gestures](presence.md).
- Every entity Home Assistant creates for a mirror, voice and Bluetooth, and quiet hours: [Entities for a mirror](api.md#entities-for-a-mirror).

## 6. Share a pane

**Export** on a pane downloads a file with the layout only. **Import** loads one. Entities and uploaded files are not included, so the person importing binds their own.

## 7. Put it on a Lululemon Studio mirror

Installing the mirror software takes two steps, and the first one **erases the mirror's original software**. Going back to it means messaging the maintainer privately on the [lemon.glass Discord](https://lemon.glass/discord).

### Check the board before you flash

The lemon glass panes 2AO image (and the older `mirror-android` images) fits one board: the Qualcomm **MSM8916** board, `MIR63A0-00-P1`. The tested unit is **RevP21** (printed on a sticker on the main board, near the micro-USB and Ethernet end). Mirrors with the NXP board (FCC ID `VPYLBEE5HY1MW`, "Mirror 1.1") cannot use these images; they use the [Linux kiosk](mirror-linux/install.md) instead.

To check the board:

1. **Read the sticker** on the main board. It should say `MIR63A0-00-P1`. The "FW AD V1.01" sticker is not the board id. If yours says something else, stop and [open a report](https://github.com/git-nimrod/glass-panes/issues/new/choose).
2. **Ask the bootloader.** With the mirror in fastboot (Part 1, step 1), run `fastboot getvar product`. It must say `MSM8916`. Also compare the partition sizes with the [hardware page](mirror-app/hardware.md#what-the-bootloader-reports). If anything differs, stop.

### Overview of the install

You need a Windows computer with Google's `platform-tools` (`adb` and `fastboot`) and a micro-USB cable that carries data.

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

**Brightness:** switching panes leaves the brightness alone, unless a pane sets its own (**Brightness while this pane shows**, in the pane's settings). Whichever happened last wins: switching to that pane, or moving the mirror's Brightness slider. The mirror reloading its page or a save of the same pane doesn't count, so your slider setting stays. The Screen group says how many panes set their own.

**Measure what presence costs…** asks first, then turns presence off for about 20 seconds, compares the mirror's memory before and after, and turns presence back on. It shows the numbers the mirror reported and when they were read.

Home Assistant talks to the mirror, not your browser, so Home Assistant must be able to reach the mirror's address. Lemon Glass Panes saves the key but never shows it again. To change it, press **Change address and key…** and type a new one.

## 8. Agents and automations

Every builder action is also available as a service, with the same checks. An AI agent connected through Home Assistant's MCP Server can build a pane in a private draft and save it as a normal pane that you can then edit in the builder. See [agents.md](agents.md).

## Updating, backups and removing

- **Update:** install new releases from **Settings > Updates**, or in HACS on Home Assistant 2026.10. Restart Home Assistant if the release notes say Python changed. Your panes, uploads and logins are kept. If the builder still shows the old version, reload the page.
- **Backups:** Lemon Glass Panes keeps its data in Home Assistant's storage (`config/.storage/` files named `glass_panes.*`) and its uploads in Lemon Glass Panes' media storage. A normal Home Assistant backup includes both. You can also export individual panes as files.
- **Removing:** go to **Settings > Devices & services > Lemon Glass Panes**, open the three-dot menu, and choose **Delete**. Then you can remove it in the Marketplace (or HACS).
  - Deleting the integration **revokes every display login**. Home Assistant deletes the "Lemon Glass Panes: ..." users, their tokens stop working, and signed-in displays go blank.
  - Home Assistant removes the pane `select` and button entities.
  - Your **panes, display list, bindings and uploaded pictures and videos are kept** (in `config/.storage/` and Lemon Glass Panes' media storage). If you add the integration again, they come back; pair each display again, or press **Make a sign-in link…** on it.
  - To delete everything, stop Home Assistant and delete the `glass_panes.*` files and the uploaded media.
  - If you used **Home Assistant card** widgets, the **Lemon Glass Panes cards** dashboard stays too. Delete it in **Settings > Dashboards** if you don't want it.

### Remove an old or doubled-up mirror

Pairing a reflashed or reset mirror with **Add mirror** leaves two mirrors (often both called "Mirror"), and the new one's entities end in `_2`.

1. Open **Lemon Glass Panes** in the sidebar.
2. Click the gear on the old mirror's chip in the top bar. If both have the same name, the old one is the one you added first: its entities don't end in `_2`, and if the mirror came back on a new address, its **Status** says it isn't connected. Removing the one the mirror is actually using signs the mirror out, so check before you confirm.
3. In the **Connection** card, open **Fine-tune** and press **Remove this mirror**, then confirm.

That removes the mirror, its entities, its device in Home Assistant, its login and its screen schedule. Your panes stay. If your automations used the old mirror's entities, point them at the new one's (or rename the new mirror's entities in Home Assistant to drop the `_2`).

From 1.2.2 you can also do it from Home Assistant: **Settings > Devices & services > Lemon Glass Panes**, open the old mirror's device, then **⋮ > Delete**. It does the same thing. Don't use **Disable** for this: it only hides the device in Home Assistant, and the mirror stays in the builder.

To avoid this, use **Connection > Pair again…** on the existing mirror's page instead of **Add mirror** whenever you reflash or reset it.

For problems, see [troubleshooting.md](troubleshooting.md).
