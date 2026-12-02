# Privacy: what Lemon Glass Panes sees and sends

A Lululemon Studio mirror has a camera, a microphone and Bluetooth, and it hangs in a room people live in. This page lists what Lemon Glass Panes does with each one, what stays in your home, and what reaches the internet.

**In short:** everything stays in your Home Assistant and on the mirror. Lemon Glass Panes has no account, no cloud service and no usage tracking. The camera gives numbers, never pictures. The microphone and Bluetooth are off until you switch them on.

## The camera

- The mirror uses its camera for **presence** (someone is at the mirror) and **swipes**, from changes in light only.
- Each picture shrinks to a coarse grid of light and dark squares, is compared with the one before, and is thrown away. No picture is saved, sent or shown, to anyone, including you.
- Only numbers leave the mirror, and only to your Home Assistant: whether someone is there, how much moved, and which way a swipe went.
- **Presence detection** off closes the camera. Covering the lens works too.

Details: [The mirror's camera](camera.md).

## The microphone

- Used only while **Voice** is on. Voice is off by default.
- With **Wake word** on, the mirror listens for the phrase on the mirror itself. Nothing leaves the mirror until it hears the phrase.
- During a conversation, what you say goes only to your Home Assistant, over an encrypted link. Nothing is recorded or logged.
- A sign shows on the mirror's screen whenever the microphone is open.

Details: [Voice assistant, wake word and Bluetooth proxy](voice-and-bluetooth.md#privacy).

## Bluetooth

- Used only while **Bluetooth proxy** is on. It is off by default.
- The mirror passes the Bluetooth signals it hears to your Home Assistant, which is what a Bluetooth proxy does. Nearby device addresses go nowhere else and are not logged.

## Pictures of the screen

Home Assistant administrators can ask for a picture of what the mirror is **showing** (`glass_panes/mirror/screen_capture`), like a screenshot. It never includes the camera, is made only when asked, and is kept nowhere.

## Your panes, pictures and logins

- Panes, settings and uploaded pictures and videos are stored in your Home Assistant. Uploads are in protected storage, not a public folder.
- Each mirror signs in with its own Home Assistant login. That login is read-only: it can read entities to show them, but it can't control devices or change settings. It works only from your home network.
- The mirror's sign-in token and its control key are shown once at most, and services never return them, so an AI agent using Lemon Glass Panes never sees one.
- A mirror loads only your Home Assistant's page. An unpaired mirror answers only pairing and status requests.

## What reaches the internet

Lemon Glass Panes sends nothing about your home to anyone. A few things fetch public data:

| What | From where | When |
|---|---|---|
| The live radar map widget | NOAA's radar mosaic and an Esri street map | While a pane shows the widget |
| The moon photo widget | NASA | While a pane shows the widget |
| News feed widgets | The feed's own site | While a pane shows the widget |
| Mirror app and Linux kiosk updates | This project's GitHub releases | Home Assistant checks for new releases, and downloads one only when you press **Install**. The mirror itself never goes to the internet for an update |

Widgets that show your own data (weather, calendars, sports scores, media) read it from your Home Assistant entities, so they reach the internet only as far as the Home Assistant integrations behind those entities do.

## The mirror's diary

The mirror keeps a short diary of what it did (`/log`), such as the app starting, presence starting, a swipe, or a voice conversation starting and ending. It never holds a picture, what was said, a Bluetooth address or a timer's name. The diary stays on the mirror. If you set up a "still running" webhook, its most important lines also go to that Home Assistant automation. Nothing else is sent, unless you copy the diary into a bug report yourself.

## Switching it all off

| To stop | Do this |
|---|---|
| The camera | Switch **Presence detection** off (this also stops swipes) |
| The microphone | Switch **Voice** off |
| Bluetooth | Switch **Bluetooth proxy** off |
| Outside data | Leave the radar map, moon photo and news widgets off your panes |
| A lost display's access | On its card in the builder, press **Replace**, or delete the display |

The switches are on the mirror's device in Home Assistant (**Settings > Devices & services > Lemon Glass Panes**, then the mirror) and on the mirror's **Settings** page in Lemon Glass Panes.

Questions about privacy can go to [GitHub Issues](https://github.com/git-nimrod/glass-panes/issues/new/choose).
