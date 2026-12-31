<p align="center">
  <img src="brand/lemon-glass-panes-logo.png" alt="Lemon Glass Panes logo: a lemon tree in a house-shaped window" width="180">
</p>

# Lemon Glass Panes

[![CI](https://github.com/git-nimrod/glass-panes/actions/workflows/ci.yml/badge.svg)](https://github.com/git-nimrod/glass-panes/actions/workflows/ci.yml)
[![Version](https://img.shields.io/github/v/release/git-nimrod/glass-panes?label=version&color=a3df90)](https://github.com/git-nimrod/glass-panes/releases/latest)
[![Discord](https://img.shields.io/badge/Discord-join-5865F2?logo=discord&logoColor=white)](https://lemon.glass/discord)

Lemon Glass Panes is a Home Assistant integration that turns a Lululemon Studio mirror into a display whose screens you design yourself. Each screen is a **pane**: you build it in a drag-and-drop builder in the Home Assistant sidebar, and your automations decide which pane the mirror shows and when.

For the mirror itself (which board you have, what's inside, other projects, and going back to stock), see [lemon.glass](https://lemon.glass), the community guide to the Lululemon Studio mirror.

<p align="center">
  <img src="docs/images/builder-cover.png" alt="The Lemon Glass Panes builder: the pane list on the left and a quiet garden pane in the middle, with the time in words, the date, the weather, a quote, the moon and Monet's water lilies along the bottom" width="900">
</p>

## What you need

Lemon Glass Panes runs in Home Assistant, and each mirror gets an image with the Lemon Glass Panes software already on it. The two mirror boards take different images, so check yours first:

| You have | FCC ID (sticker near the power input) | What you install |
|---|---|---|
| Home Assistant | Not needed | The Lemon Glass Panes integration from HACS or the Marketplace: the builder and your panes. Install it first. ([`custom_components/glass_panes/`](custom_components/glass_panes)) |
| Lululemon Studio mirror, board `MIR63A0-00-P1` (2AO) | `2AOSD-RLSYM1R0` | The lemon glass panes 2AO image: Android with the Lemon Glass Panes mirror app built in ([`mirror-app/`](mirror-app)). Tested on RevP21; RevP18, RevP19 and RevP20 are reported working. |
| Mirror 1.1, NXP board (VPY) | `VPYLBEE5HY1MW` | The lemon glass VPY image: the community's [LemonadeMirror](https://github.com/ikiiftekhar2/lemonademirror) Linux with the Lemon Glass Panes kiosk built in ([`mirror-linux/`](mirror-linux)). See [Installing Lemon Glass Panes on a Mirror 1.1](docs/mirror-linux/install.md). |
| A tablet, wall panel or any web browser | Not needed | Nothing. It opens a sign-in link from the builder: [Use a tablet, wall panel or browser](docs/getting-started.md#use-a-tablet-wall-panel-or-browser). Tested less than the mirrors. |

The Android image (lemon glass panes 2AO) doesn't work on the `VPYLBEE5HY1MW` mirror. Before you buy or flash a mirror, check its FCC ID with [Which board do I have?](docs/mirror-app/hardware.md#which-board-do-i-have) or [Identify a Mirror](https://lemon.glass/docs/mirror/identify/) on lemon.glass. Reported results are in [Which mirrors work](docs/compatibility.md#which-mirrors-work).

[lemon.glass](https://lemon.glass) calls the two boards Gen 1 and Gen 2: Gen 1 is the Lululemon Studio mirror (2AO), Gen 2 is the Mirror 1.1 (VPY).

## Install the integration (HACS or the Marketplace)

[![Open your Home Assistant instance and open this repository in HACS.](https://my.home-assistant.io/badges/hacs_repository.svg)](https://my.home-assistant.io/redirect/hacs_repository/?owner=git-nimrod&repository=glass-panes&category=integration)

The button above does steps 1 and 2 for you.

On Home Assistant 2026.11 or newer, HACS is built in and called the **Marketplace**:

1. Go to **Settings > Marketplace** and select **Add from link** (top right).
2. Paste `https://github.com/git-nimrod/glass-panes` and select **Add**. If it asks you to connect GitHub, do that first.
3. Open **Lemon Glass Panes**, select **Install**, then restart Home Assistant.

On Home Assistant 2026.10, with HACS:

1. Open the three-dot menu (top right) and choose **Custom repositories**.
2. Paste `https://github.com/git-nimrod/glass-panes`, set the type to **Integration**, and click **Add**.
3. Find **Lemon Glass Panes** in HACS, click **Download**, then restart Home Assistant.

Then, on either version:

4. Go to **Settings > Devices & services > Add integration**, search for "Lemon Glass Panes", and click **Submit**.
5. Open **Lemon Glass Panes** in the sidebar. Only administrators see it.

If you'd rather install by hand, copy `custom_components/glass_panes/` into your `config/custom_components/` folder, restart Home Assistant, and do step 4.

## Set up a mirror

Flashing an image replaces Lululemon's software. The original Mirror goes back by messaging the maintainer privately on the lemon.glass Discord, and a Mirror 1.1 from the backup its flasher makes. Read [Going back to stock](https://lemon.glass/docs/mirror/back-to-stock/) on lemon.glass before you flash a mirror you might still want for Lululemon Studio.

Flashing also ends Lululemon Studio on that mirror. Lululemon's terms don't allow other software on it, so they can close your Studio account, and it almost certainly voids any warranty you have left. You're changing hardware you own, at your own risk.

1. Install the mirror software:
   - Lululemon Studio mirror (2AO): follow [part 1 of the mirror guide](docs/mirror-app/install-android-lululemon-studio.md). The Windows installer flashes the **lemon glass panes 2AO** image, which already has the mirror app on it. (Earlier versions of this image were called `mirror-android-1` to `mirror-android-3`.)
   - Mirror 1.1 (VPY): follow [Installing Lemon Glass Panes on a Mirror 1.1](docs/mirror-linux/install.md). Its flasher writes the **lemon glass VPY** image, which already has the Lemon Glass Panes kiosk on it. If your mirror already runs LemonadeMirror, one command over SSH adds Lemon Glass Panes instead.

   When it's done, the mirror shows a six-digit code and its address.
2. In Home Assistant, open **Lemon Glass Panes > Mirrors > Add mirror**. Type the code and the address, give it a name (like "Hall mirror"), and press **Add and pair**. Home Assistant makes the mirror's login and sends it over, so you never copy a token around.
3. Pick a pane for the mirror in the builder, or set the mirror's `select` entity from an automation.

To use a browser as a display, add a display and open the sign-in link under **No code on the mirror?** The builder only shows that link once.

Each mirror signs in as its own read-only Home Assistant user, and that login only works from your home network. It can read what your panes show, but it can't control anything in the house. The one thing it's allowed to change is which pane its own mirror shows, so that swiping works. A login made before 1.0 is a normal user until you press **Replace** or pair again, and **Revoke** on the mirror's card deletes the login.

The full walkthrough is in [Getting started](docs/getting-started.md).

## What the integration does

**Builder and panes**
- A drag-and-drop builder on a portrait (1080 x 1920) or wide (1920 x 1080) canvas, on a computer or a phone: pick entities, place and resize widgets on a 40 px grid, line them up, undo, and save.
- Named looks for each widget, 6 colour themes (one made for two-way mirror glass) and 68 fonts under open licences. You can edit text right on the canvas.
- Pictures and looping videos uploaded from your computer or phone, and photo slideshows from a Home Assistant media folder.
- Home Assistant dashboard views and live cameras inside a pane.
- Rules that change a widget's colour, size or icon when a value goes above, below or between numbers.
- Rules that show or hide a widget, so a warning only shows while a door is open, or you get a different layout at night.
- Saved sets of widgets you can drop into any pane, share as a file, or pick from the **Shared sets** other people made.
- Single Lovelace cards (built-in or HACS) as widgets, and your own widgets from `config/glass_panes/widgets/` ([custom widgets](docs/custom-widgets.md)).
- Pane export to a file. The file only has the layout, never your entities or uploads.
- Heads-ups while you build: the builder tells you when a pane has a lot of moving parts that might lag on the mirror, and when a dashboard is too tall for its box.

**Home Assistant entities and services**
- One `select` entity per display, plus one button per pane, so your automations decide what each screen shows.
- For each mirror: a **Screen orientation** select, a **Brightness** number, a **Presence detection** switch, a **Screen** switch with quiet hours (the panel goes fully dark), a **Someone there** sensor, and blueprints that brighten the screen when someone walks up or follow a light sensor.
- A **Mirror app** update entity. On the lemon glass panes 2AO image (and `mirror-android-3`) it installs new app versions with no cable, and a Mirror 1.1 updates its kiosk the same way.
- Services for AI agents and automations. An agent connected through Home Assistant's MCP Server can build a pane in a private draft with the same checks as the builder ([docs/agents.md](docs/agents.md)).

**On the mirror** (each of these stays off until you switch it on)
- A Home Assistant voice assistant with a wake word ("Okay Nabu", "Hey Jarvis", "Hey Mycroft" or one you trained yourself), and a chime when the Mirror 1.1 hears it.
- A Bluetooth proxy for nearby sensors and trackers.
- Camera presence, which only ever sends numbers, never pictures. See [The mirror's camera](docs/camera.md).
- Swipe between panes with a sideways wave of your hand (Mirror app 1.0.0), and on a Mirror 1.1, the bottom button as tap, double press and hold.
- The mirror's speaker as a media player that Music Assistant can play to.

## Documentation

**Start**

| I want to... | Read |
|---|---|
| Install Lemon Glass Panes and make my first pane | [Getting started](docs/getting-started.md) |
| Use a tablet, wall panel or browser instead of a mirror | [Use a tablet, wall panel or browser](docs/getting-started.md#use-a-tablet-wall-panel-or-browser) |
| Check whether my mirror works | [Which mirrors work](docs/compatibility.md#which-mirrors-work), [Mirror hardware and what works](docs/mirror-app/hardware.md) |
| Understand how it all fits together | [How Lemon Glass Panes works](docs/how-it-works.md) |

**Lululemon Studio mirror (2AO, Gen 1)**

| I want to... | Read |
|---|---|
| Install from Windows | [Part 1: install Android and the Lemon Glass Panes app](docs/mirror-app/install-android-lululemon-studio.md) |
| Install from Linux | [Flash from Linux](docs/mirror-app/fastboot-linux.md) |
| Look up values for the tested board | [RevP21 board notes](docs/mirror-app/board-revp21.md), [board revisions](docs/mirror-app/board-revisions.md) |
| Update the app | [Update the mirror app](docs/mirror-app/update-app.md) |
| Install the app by hand (images 1 and 2 only) | [Install the app by hand](docs/mirror-app/install-app-lululemon-studio.md) |
| Run commands on the mirror | [adb command glossary](docs/mirror-app/adb-commands.md) |
| Play music on the mirror | [Play music through the mirror](docs/mirror-app/audio.md) |

**Mirror 1.1 (VPY, Gen 2)**

| I want to... | Read |
|---|---|
| Install from Windows | [Installing Lemon Glass Panes on a Mirror 1.1](docs/mirror-linux/install.md) |
| Install from Linux or macOS | [Install lemon glass VPY from Linux or macOS](docs/mirror-linux/install-from-linux-or-mac.md) |
| Look up values for the tested board | [Notes for the EVT A08 board](docs/mirror-linux/board-a08.md) |
| Update the kiosk | [Update the kiosk](docs/mirror-linux/update-kiosk.md) |
| Add the kiosk to a running LemonadeMirror | [Install the kiosk by hand](docs/mirror-linux/install-kiosk-by-hand.md) |
| Run commands on the mirror | [Shell commands for the mirror](docs/mirror-linux/shell-commands.md) |
| Play music on the mirror | [Sound on the mirror's speakers](docs/mirror-linux/audio.md) |
| See what it can already do | [What your Mirror 1.1 can already do](docs/mirror-linux/what-it-can-do.md) |
| Keep stock Android instead (experimental) | [Install on stock Android on a Mirror 1.1](docs/mirror-app/install-android-mirror-1.1.md) |

**Use the mirror's features**

| I want to... | Read |
|---|---|
| Light the screen when someone walks up, or tune presence | [Presence and gestures](docs/presence.md) |
| Change panes with a wave of the hand | [Swipe between panes](docs/swipes.md) |
| Talk to the mirror, or use it as a Bluetooth proxy | [Voice assistant, wake word and Bluetooth proxy](docs/voice-and-bluetooth.md) |
| Show a video or picture full screen | [Show videos and pictures on the mirror](docs/screen-player.md) |
| Put a live camera on a pane | [Live cameras on a pane](docs/cameras.md) |
| Show a Home Assistant dashboard on the mirror | [Show a Home Assistant dashboard on the mirror](docs/dashboards.md) |
| Know what the camera does, and what the mirror sees, hears and sends | [The mirror's camera](docs/camera.md), [Privacy](docs/privacy.md) |

**Fix and update**

| I want to... | Read |
|---|---|
| Fix something that isn't working | [Troubleshooting and FAQ](docs/troubleshooting.md) |
| Know which app or kiosk version a feature needs | [Compatibility](docs/compatibility.md) |
| See what changed in a release | [Release notes](docs/release-notes/README.md) |
| Keep the mirror fast, or fix slow panes | [Keep the mirror running smoothly](docs/performance.md) |

**Automate and build**

| I want to... | Read |
|---|---|
| Call a service, or look up a mirror's entities | [Services, entities, web and websocket API](docs/api.md) |
| Have an AI agent build panes | [Agents and automations](docs/agents.md) |
| Write panes or widgets by hand | [Pane format](docs/pane-schema.md), [Custom widgets](docs/custom-widgets.md) |
| Write a kiosk, or call the mirror app directly | [Mirror app API and presence webhook](docs/mirror-app/api.md), [Player and sign-in](docs/player.md) |

**The mirror itself, and the project**

| I want to... | Read |
|---|---|
| Learn about boards, hardware, firmware, safety, going back to stock | The [lemon.glass guides](https://lemon.glass/docs/) |
| Look up an image's name, release and checksums | [Image names and releases](https://lemon.glass/docs/images/) on lemon.glass |
| See what else people have done with their mirrors | [Projects](https://lemon.glass/projects/) on lemon.glass |
| See how it's tested, or help out | [How Lemon Glass Panes is tested](docs/testing.md), [CONTRIBUTING](.github/CONTRIBUTING.md) |

## Widgets

None of the widgets need setup before you place them. The ones that show your data start empty until you pick an entity, and panes never ship with entities from anyone's house.

**Everyday**

| Widget | What it shows |
|---|---|
| **Clock** | Digital, thin, stacked, sideways, clock face, alarm clock, bars (no numbers), flip cards, words ("It's twenty past ten") or Galactic (an alphabet made for this project). Any clock can add a second time zone underneath. |
| **Date** | Today or another day in 19 formats (US, day-first, numeric, ISO), with an optional week number, or on flip cards that turn over at midnight |
| **Countdown** | Days until a date (yearly or once), or until the next matching event on a calendar |
| **Weather** | Current conditions and the forecast: one line, stacked, chibi, chibi line |
| **Calendar agenda** | Upcoming events from one or more calendars, as a list or a month, two-week or week grid |
| **To-do list** | The open items of a list, as a list or as sticky notes |
| **Now playing** | Cover, title and artist as a card, a vinyl record or a CD |
| **People** | Who's home, with their pictures |
| **Lights summary** | How many lights are on |
| **Status summary** | A warning line when a check fails, like an open door |
| **Progress ring** | A number as a ring, like a battery level or humidity |
| **Entity value** | Any entity as text, a tile or a chip, with colours that follow the value |
| **Table** | Rows of entities with their states and attributes, with times, durations and numbers formatted |
| **Message** | A rotating line of text: plain, speech bubble, thought bubble, Galactic bubble |
| **News** and **web feeds** | Headlines from news integrations or any RSS / Atom address |
| **Home Assistant dashboard** | A whole dashboard view with its cards |
| **Camera** | A camera's live stream while it's on screen. It never shows still snapshots. |
| **Weather radar** | A live radar map (US) or a radar picture: rounded, round window, edge to edge |
| **Sports** | Today's games for your teams (needs Team Tracker from HACS): scores, big score, compact, one line |

**Decorative**

| Widget | Looks |
|---|---|
| **Lily pond** | Cut-outs from Claude Monet's *Water Lilies* (public domain), arranged into a new pond each day. Monet lilies, Monet flat, or your own cut-outs |
| **Falling petals** | Sakura, white blossom, autumn leaves, still petals |
| **Sparkles** | Pastel twinkles, starry, gold, frost, kira glints, or across the whole screen. A new scatter each day |
| **ASCII art** | Text art from a built-in library, your own text, or an ASCII clock. Green terminal, amber terminal, plain |
| **Moon phase** | Tonight's moon with its shadow and the next full moon. Moon photo, realistic, moon and words, line drawing, glowing moon |
| **Planes overhead** | The nearest plane, a radar, or an airport departures board (needs FlightRadar24 or another flights integration) |

**Pictures and layout:** image (an upload or a camera entity), photo slideshow, looping video, icon (7,400+ Material Design Icons), text and divider lines.

A widget that needs data you don't have yet links to an integration that gives it, built in or from HACS. The whole list: [Integrations that work with Lemon Glass Panes](docs/works-with.md).

<table>
  <tr>
    <td align="center"><img src="docs/images/pane-showcase.png" alt="Showcase pane: a clock face, an alarm clock and a sci-fi clock, a US radar map, a photo of the moon, temperature and humidity tiles, progress rings, a football score, ASCII weather and a line in an alien alphabet" width="200"><br><sub>Lots of widget types</sub></td>
    <td align="center"><img src="docs/images/pane-fun.png" alt="Decorative pane: a big clock, a sleepy chibi moon for the weather, the moon phase, an ASCII cat and clock, sparkles and Monet's water lilies along the bottom" width="200"><br><sub>Decorative widgets</sub></td>
    <td align="center"><img src="docs/images/pane-house.png" alt="House pane: the time, a warning that a camera is offline, what's playing, a football score, who's home, how many lights are on, internet speed, the car's fuel and range, and the litter box levels" width="200"><br><sub>House status</sub></td>
    <td align="center"><img src="docs/images/pane-paper.png" alt="A morning newspaper pane with a blackletter masthead, the time and weather in boxes either side, and a narrow column of alerts, chores, headlines and box scores" width="200"><br><sub>Newspaper layout</sub></td>
  </tr>
</table>

<sub>Panes from a real Home Assistant. Names, headlines and other personal details were changed or blurred.</sub>

<p align="center">
  <img src="docs/images/builder-looks.gif" alt="Picking a different look for a clock: stacked, clock face, alarm clock, sci-fi, sideways and thin, one click each" width="440">
  <img src="docs/images/builder-drag.gif" alt="Dragging the moon widget across the canvas and back while its toolbar follows it" width="440">
</p>

<sub>Left: changing a clock's look. Right: dragging a widget, which snaps to the grid.</sub>

## Updates

Update the integration under **Settings > Updates**, or in HACS on Home Assistant 2026.10. Updating keeps your panes, uploads and logins. The mirror app (`app-v...`) and the Linux kiosk (`kiosk-linux-v...`) have their own releases, and Home Assistant shows an update for each mirror when a new one comes out. [Compatibility](docs/compatibility.md) lists which app version each feature needs, and what's coming next is in the [roadmap](docs/roadmap.md). What changed in each release: [release notes](docs/release-notes/README.md).

## Help and feedback

- Found a problem? Press **Report an issue** in the builder's top bar. It opens [GitHub Issues](https://github.com/git-nimrod/glass-panes/issues/new/choose), and the form asks for your version numbers.
- Please don't paste tokens, webhook addresses or other private details into an issue.
- Questions and ideas go to the [lemon.glass Discord](https://lemon.glass/discord). Lenny, the help bot there, answers Mirror and Lemon Glass Panes questions from these docs and the lemon.glass guides: mention @Lenny or use `/ask` in the help channel. If Lenny can't sort it out, it tags a maintainer.

## Privacy

Your setup stays in Home Assistant. Panes, which entities feed which widgets, your mirrors and your uploads are stored in Home Assistant and in its backups. Nothing gets sent to me. There's no account and no analytics.

The camera gives numbers, never pictures. Details are in [How the camera is used](docs/camera.md), and everything else the mirror sees, hears and sends is in [Privacy](docs/privacy.md).

The mirror only fetches things from outside when a pane uses them: radar and map pictures (NOAA radar and Esri map tiles), moon pictures (NASA), and team logos (from the address your sports integration gives). Home Assistant itself fetches any news feed you add and checks GitHub for app updates. Those services see your home's internet address, like any website you open. The radar map also asks for the map area around Home Assistant's home location, so those two can see roughly where you live. No entity states, names or logins are sent to any of them.

To remove your data, delete the integration (its mirror logins go with it), then delete the `glass_panes` folder and the `glass_panes.*` files in `.storage` in your Home Assistant configuration folder.

## Credits and resources

Lemon Glass Panes is here because of the help and research of others. The documentation for the mirrors themselves is on [lemon.glass](https://lemon.glass), with deep dives, cited sources and links to every other mirror project ([credits](https://lemon.glass/about/#thanks)). Thank you to:

- The Lululemon-mirror community, who worked out how to run Android on the Studio mirror: Onemoremichael, lrinQVQ, TimStewartJ, repairman29, porcuswine, vgab7 and everyone else in the mirror-repurposing community.
- gouda-percha, for [Making Lululemonade](https://failedattempts.neocities.org/), the write-up of taking the Mirror 1.1 apart and getting into it.
- ikiiftekhar2, for [LemonadeMirror](https://github.com/ikiiftekhar2/lemonademirror), the Debian Linux for the Mirror 1.1. Without it, Lemon Glass Panes would be limited to the 2AO mirror.
- jmurzy, for [jmurzy/mirror1.1](https://github.com/jmurzy/mirror1.1), the notes on booting, backing up, the camera and running a kiosk on the Mirror 1.1.
- @aguilaair, for Vitro, the renderer behind native panes on the Android mirror, from the [Glassworks](https://github.com/GlassworksHQ/glassworks) project.
- @finnaGIT, for issues #13 to #16, which brought voice timers and follow-up questions to the mirror.
- @zarif98, for the phone-friendly builder, calendar grid fixes, the custom widgets folder idea and your own wake word.
- @tonyvan222, for screen orientation, wide panes, the OV5645 camera fix and the Mirror 1.1 field reports.
- @wlai-lp, for the wake chime and the wake word loop test on the Mirror 1.1.
- Everyone on the [Discord](https://lemon.glass/discord) who tested on their own mirrors, including the first Mirror 1.1 tester, and the community contributor who sent the gapless video change (#8, #9).

Built in:

- Cut-outs from Claude Monet's *Water Lilies* (public domain) for the lily pond.
- [Material Design Icons](https://pictogrammers.com/library/mdi/) by Pictogrammers (Apache 2.0).
- 68 fonts under open licences. Each font's licence ships next to it in `custom_components/glass_panes/player/fonts/`.

## Not affiliated with lululemon

Lemon Glass Panes is a community project. It isn't made by, affiliated with or endorsed by lululemon athletica. Lululemon, Lululemon Studio and Mirror are their trademarks, and they're used here only to say which hardware this runs on. The images and the installer don't include lululemon's apps or the Studio service.

## License

Lemon Glass Panes is [MIT](LICENSE). The mirror images include other projects that keep their own licences: Android and its kernel on the 2AO image, and LemonadeMirror (GPL-2.0 kernel patches, MIT scripts) on the VPY image. The vendor files on the 2AO image belong to their owners.
