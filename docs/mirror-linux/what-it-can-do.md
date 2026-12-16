# What your Mirror 1.1 can already do

Once a Mirror 1.1 (the NXP one, FCC ID `VPYLBEE5HY1MW`) runs Lemon Glass Panes and is paired, Home Assistant gets a device for it
with a set of entities. Installing comes first: [Installing Lemon Glass Panes on a Mirror 1.1](install.md).

Find everything on the mirror's device page: **Settings > Devices & services > Lemon Glass Panes**, then your mirror. Entity ids
start with `glass_panes_<mirror>`, for example `number.glass_panes_mirror_brightness` for a mirror named "Mirror".

## The screen

| Entity | What it does |
|---|---|
| The pane selector (`select.glass_panes_<mirror>`) | Which pane shows. Automations switch panes by setting it |
| **Screen** (switch) | The backlight on or off |
| **Brightness** (number) | The backlight level, 0 to 100 |
| **Away brightness** (number) and **Screen follows presence** (switch) | Dim or switch off the screen when nobody is in front of it, decided on the mirror itself |
| **Screen quiet hours start** and **end** (time) | Hours when the screen stays off |
| **Brightness now** (sensor) | The level the mirror is really at |

## Sound

- **Speaker** (`media_player`): the mirror's speakers as a Home Assistant media player, with volume, play, pause and stop. Anything
  that plays to a media player can use it, Music Assistant included: add the mirror's Speaker as a player there.
- **Music Assistant player** (`switch`): the mirror as one of Music Assistant's own speakers (Sendspin), in step with your other
  speakers. Added with `sudo sh install.sh --music`; off until switched on. See [Play music through the mirror](../mirror-app/audio.md#the-music-assistant-player).
- **Screen** (`media_player`): plays a video, song or picture full screen over the pane, then goes back to the pane.
- **Voice** and **Wake word** (switches, off until you switch them on): the mirror as a Home Assistant voice assistant. Built, and
  still being tried on real mirrors. Setup: [Voice assistant, wake word and Bluetooth proxy](../voice-and-bluetooth.md).
- **Bluetooth proxy** (switch): the mirror passes on Bluetooth devices near it to Home Assistant.

## Presence and swipes

- **Someone there** (binary sensor): presence from the camera, as numbers only, never a picture. **Presence detection** switches
  it on and off, **Presence sensitivity** and **Presence stays on for** tune it. More: [Camera](../camera.md).
- **Room light** (sensor): how light the room looks to the camera, 0 to 100 %. A rough level for automations, not lux.
- **Pane when someone walks up** and **Go back after** (selects): show a chosen pane when someone walks up.
- **Swipe between panes** (switch) and **Gesture** (event): wave a hand to change panes, and use each swipe in automations.
  See [Swipe between panes](../swipes.md).

## The bottom button

The button at the bottom of the mirror reads a tap, a double tap and a hold (2 seconds). Each can show the next or previous
pane, switch the screen on or off, or reload the page: pick with **Button tap**, **Button double press** and **Button hold** on the
mirror's device page in Home Assistant. Every press also fires the mirror's **Gesture** event (`button_tap`, `button_double`,
`button_hold`), so an automation can do anything else. This needs Linux kiosk 0.1.4 and Lemon Glass Panes
1.3.0; before that, the actions are set over SSH. Details: [The bottom button](install.md#the-bottom-button). Never hold it
for 5 seconds or more: that is the board's own power-off.

## Apple Home (HomeKit)

Lemon Glass Panes has no HomeKit support of its own, but Home Assistant's [HomeKit Bridge](https://www.home-assistant.io/integrations/homekit/)
can pass the mirror's entities on to Apple Home. Add the ones you want to the bridge's include list. What comes across:

| Entity | In Apple Home |
|---|---|
| **Screen** (switch) | A switch |
| The pane selector | A power strip with one button per pane |
| **Someone there** | An occupancy sensor |
| **Speaker** | Switches for on/off, play/pause and mute |

Number entities such as **Brightness** don't come across by themselves. A Home Assistant script that sets a brightness level does
(scripts show up as switches), so one script per level you use is the simplest way.

## Staying on the network

A small service, `gp-netwatch`, gets the mirror back on Wi-Fi when it drops off (a router restart or upgrade). It does nothing
until the mirror has been on the network once since it started.

- Off the network for 2 minutes: it asks NetworkManager for the Wi-Fi again.
- Still off 5 minutes later, and every 5 minutes after that: it switches Wi-Fi off and on.
- It never restarts the mirror unless you switch that on. To restart after 15 minutes off the network (10 is the least):

```
echo REBOOT_AFTER_MIN=15 | sudo tee /etc/default/glass-panes-netwatch && sudo systemctl restart gp-netwatch
```

`WATCH=0` in the same file stops the reconnecting. What it did: `journalctl -u gp-netwatch`. It is installed by the installer and
by new images, not by a kiosk update, so on a mirror installed earlier run the installer once more.

## Checking on it

**Page loaded** (binary sensor), **Memory available** (sensor) and **Mirror app running for** (sensor) say how the mirror is doing,
and an update entity offers new kiosk releases (see [Updates](install.md#updates)). The mirror's log is in the builder under
**Settings > Diagnostics > Show log…**.
