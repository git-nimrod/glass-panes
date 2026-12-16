# Live cameras on a pane

For what the mirror's own built-in camera does, see [The mirror's camera](camera.md).

The **camera** widget shows a Home Assistant camera live, inside a pane: a doorbell, the driveway, a baby monitor. It shows live video or nothing. It never shows still pictures or a slideshow, so a camera costs the mirror nothing while it isn't live.

To show a camera full screen instead, play its stream on the mirror's Screen: [Show videos and pictures on the mirror](screen-player.md).

## What you need

- A camera entity in Home Assistant (`camera.…`) that plays **live** in Home Assistant's own camera card. Open the camera entity in Home Assistant: if you see moving video there, the widget can show it.
- **2AO mirror (Android):** Mirror app 1.0.0 or newer.
- **Mirror 1.1, VPY board (Linux):** the Linux kiosk.
- The widget also works in the builder's preview and in a desktop browser.

## Add a camera to a pane

1. Open **Lemon Glass Panes** in the sidebar, pick the pane under **Panes** and press **Edit**.
2. Search for the camera entity. The builder suggests the **camera** widget first. Click it to place it on the canvas.
3. Move and resize it like any widget. A new camera widget starts at 640 x 360.
4. With the widget selected, set its options in the panel on the right.
5. Press **Save**.

| Option | Choices |
|---|---|
| **Picture** | **Fill the box** (crops the edges, the default) or **Whole picture** (shows all of it, with bars if the shapes differ) |
| **Live** | **While someone is at the mirror** (the default) or **Whenever it is on screen** |
| **When the camera is off** | **Say so on a small card** (the default) or **Show nothing** |
| Look | Plain or rounded corners, and a label |

## Pop up a camera when the doorbell rings

The mirror can switch to a camera when something happens, keep it up for a while, then go back to the pane it showed before. Use the blueprint:

1. Make a pane for it: **New pane**, add a **camera** widget (as big as you like), set its **Live** option to **Whenever it is on screen**, and save. Note the pane's id.
2. In Home Assistant, open **Settings > Automations & scenes > Blueprints > Import Blueprint** and paste `https://github.com/git-nimrod/glass-panes/blob/main/blueprints/automation/glass_panes/camera_popup.yaml`.
3. Create an automation from it: pick what starts it (a doorbell, a motion sensor, a button), the display's pane selector (`select.glass_panes_<display>`), the camera pane's id and how long to keep it up.

If someone picks another pane while the camera is up, the mirror keeps that pane. A second ring while the camera is up is ignored.

## Show a camera in a corner, over any pane

Instead of switching panes, the mirror can show the camera live in a corner, over whatever pane is on it, and take it away by itself (picture in picture). There is nothing to make first.

1. In Home Assistant, open **Settings > Automations & scenes > Blueprints > Import Blueprint** and paste `https://github.com/git-nimrod/glass-panes/blob/main/blueprints/automation/glass_panes/camera_corner.yaml`.
2. Create an automation from it: pick what starts it, the display's pane selector (`select.glass_panes_<display>`), the camera, the corner, the size (small, medium or large) and how long to keep it up.

From your own automations or scripts, call `glass_panes.show_camera` (and `glass_panes.hide_camera` to take it away early). A second call while the camera is up replaces it and starts the time again. While the corner camera is up, a camera widget on the pane underneath pauses, because the Android mirror plays one camera at a time. The corner camera plays whether or not someone is at the mirror.


## When the picture is live

The widget plays live video only when both are true:

- The widget is on screen. If it has a **Show when** rule, the rule must be on.
- With **Live: While someone is at the mirror**, the mirror sees someone. A display with no presence detection counts as someone always being there.

The rest of the time the widget draws nothing and the mirror does not fetch the camera.

The camera's sound never plays. The widget shows video only.

## What the small card says

| Card | Meaning |
|---|---|
| **Camera off** | The camera reports it is switched off (a privacy switch, for example). The widget asks again every minute |
| **Offline** | Home Assistant cannot reach the camera |
| **Not available** | Home Assistant refused the stream for another reason |
| **Choose a camera** | The widget has no camera yet: pick one in the builder |

After a failure the widget tries again after 5, 15, 30 and then 60 seconds. A stream that shows no picture within 20 seconds counts as a failure.

## How each mirror plays it

- **2AO mirror:** the app plays the camera's HLS stream itself, on top of the page, in the widget's box. It plays one camera at a time this way, so put one camera on a pane. A camera that offers only WebRTC (a Wyze camera through the wyzeapi integration, for example) plays in the page over WebRTC instead.
- **VPY mirror, the builder and desktop browsers:** the page plays the camera over WebRTC, the way Home Assistant's own camera card does.

## Troubleshooting

- **The card says Not available, but the camera works in Home Assistant.** Check that it plays live in Home Assistant's camera card, not only as a still picture that refreshes. A camera that only gives stills can't show here.
- **Nothing shows at all.** With **Live: While someone is at the mirror**, the widget waits until the mirror sees someone. Stand in front of it, or switch **Live** to **Whenever it is on screen**. Also check the widget's **Show when** rule.

The camera widget shows Home Assistant's cameras. The mirror's own camera is used only for presence and swipes, as numbers, never as a picture: [The mirror's camera](camera.md).
