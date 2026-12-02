## Mirror app 1.0.0

Mirror app 1.0.0 is a big step for the mirror itself: a screen that follows presence on the mirror, swiping between panes, live cameras on a pane, presence that works in a dim room, voice timers and follow-up questions, drawing at the screen's full resolution, and a native renderer that uses a lot less memory. It goes with **Lemon Glass Panes v1.0.0**.

### Screen follows presence

- With **Screen follows presence** switched on in Home Assistant, the mirror lights its own screen when the camera sees someone, without a trip through Home Assistant and without a polling delay.
- After "Presence stays on for" with nobody there, it dims to **Away brightness**. When someone walks up, the backlight rises over the mirror's **Fade in** time.
- It's **off until you switch it on**, and presence still only uses numbers.

### Swipes, cameras and presence in a dim room

- **Swipe between panes:** a quick sideways movement of your hand shows the next pane or the previous one. It only uses camera motion, as numbers, and it's off until you switch it on. Compared with the first test builds, it now handles a blurry frame mid-swipe, standing close to the mirror, a slower sweep and a dim room. Home Assistant can tune it: arm and hand swipes separately, sensitivity, and the camera's rotation (`/gesture/tune`).
- **Swipes and people walking by:** in testing, people just moving around the room were flipping panes, so a swipe now only counts when the room was still for a moment before it started. On Low sensitivity only quick arm sweeps count, and switching hand swipes off no longer blocks arm sweeps.
- **Gesture setup:** Home Assistant's **Set up gestures** button hands over to the mirror's own screen, which walks you through standing still, ten arm swipes each way and ten hand flicks each way, counting each one as you go. From those it works out how the camera is turned and how far and fast your swipes are, and tunes swipes to you. Every setup adds to what the mirror knows, so other people in the house can run it too. It keeps movement numbers only, never a picture (`/gesture/setup`).
- **Pairing screen:** a mirror that isn't paired yet shows a rustling lemon tree above its six-digit code.
- **Memory after a browser box:** when the last browser box on a pane closes (a WebRTC camera or a dashboard card the mirror can't draw itself), the browser engine's page process now ends and its memory comes back, about 70 MB on the tested mirror, instead of staying alive in case another box opens. The next box takes a little longer to appear. To keep the old behaviour: `glass_panes.tune_mirror_engine` with `keep_process: true`.
- **Cameras:** the app plays a camera's HLS stream live in the Camera widget's box (most local cameras, like Reolink), in both renderers. A camera with only WebRTC plays over WebRTC in a small browser box over the widget. The camera now starts as soon as the mirror itself sees you or you've just swiped, instead of waiting for Home Assistant's Someone there sensor, which could be up to a minute behind. Its "Camera off" card is an outline instead of a box that glowed grey behind the glass.
- **Dim rooms:** presence now compares changes against how bright the picture is and lets the camera use a longer exposure in the dark, so it picks people up in a dim room and from across the room. A fully dark room is still too dark, so Home Assistant can give the app another presence sensor.

### Voice

- **Timers:** "set a timer for 5 minutes" works, and the mirror tells you when it's done (#13).
- **Continued conversation:** when the assistant asks a follow-up question, the mirror listens for your answer (#14).
- Thanks to @finnaGIT for both.

### Full-resolution drawing

The player is drawn at one CSS pixel per screen pixel now. Before, the browser engine laid out the page at 720x1280 and the player scaled its 1080x1920 canvas down to fit, so lines and letter edges fell between real pixels. This only applies to the Lemon Glass Panes page; other pages keep Android's normal scale.

### Reliability

- **Updates:** after an update, the app checks that the new code is actually the code running. If it isn't, the app says so, and Home Assistant tells you to turn the mirror off and on. The app never restarts the mirror itself, because a soft restart on this board causes striped text.
- **Bluetooth proxy:** scans less often. Wi-Fi and Bluetooth share one radio on this board, and owners saw Wi-Fi slow down under heavy Bluetooth use. Home Assistant still gets your sensors, because they repeat their broadcasts.
- **Memory:** while Android reports low memory, the app reminds the browser engine every 2 minutes instead of once. New engine settings (`/engine/tune`) and `/engine/minimize`; they all keep Firefox's defaults until you change them.
- **Videos:** a wide video on the tall screen is rotated to fill it. The diary now notes when a video opens and how smoothly it plays.
- **Frame timing:** for 20 seconds after each pane shows up, the diary notes how many frames a second it drew and how many were slow, so a laggy pane can be found and fixed.
- The app's own downloads trust the Let's Encrypt root certificate.

### Casting to the mirror

- **A Screen media player** in Home Assistant, next to the Speaker. A video, picture or song played on it (from Home Assistant's media browser or any web address) goes full screen over the pane, and the pane comes back when playback ends or is stopped.
- **What it plays:** video files, HLS, DASH and RTSP, so the Screen media player can also show a camera's own `rtsp://` stream full screen.

### Rolling back a failed update

Once a new version has run for 3 minutes, the app keeps a copy of it. If a later version fails to start three times, the app goes back to the last version that ran correctly (or the version built into the mirror's image, if it doesn't have a copy yet). You can also roll back from Home Assistant with `glass_panes.rollback_mirror_app`. Going back to the version built into the image erases the app's settings and pairing (Android does that when an app goes back to an older built-in copy), so pair the mirror again afterwards. Going back to a kept copy keeps everything.

### For Home Assistant

- `/screen/capture`: a picture of what the screen shows, never the camera, and not stored. Home Assistant uses it for `glass_panes/mirror/screen_capture`.
- Home Assistant can read the app's diary (`glass_panes/mirror/log`).
- `/status` now reports the values Screen follows presence needs (`brightness_now`, the away level) and which code is running.

### Native renderer on by default

The app can draw panes with Android's own views instead of the browser engine. The renderer is built on Vitro from the Glassworks project, shared by @aguilaair. On the tested mirror, a simple clock, date and text pane used about 69 MB this way, compared with about 312 MB in the browser.

It's **on by default**. A widget it can't draw (a Wyze camera over WebRTC, a dashboard card only Home Assistant's frontend can draw, or any widget that isn't ported yet) gets a small browser box in its place, and the rest of the pane stays native. If a whole pane can't be shown this way, or drawing fails, the app hands **just that pane** to the normal player and takes the screen back on the next pane it can draw, closing the browser page so its memory is freed. If the app stops twice in native mode before it's been running a while, that version uses the web player until the next update. `glass_panes.set_mirror_renderer` with `web` draws everything in the browser.

The native renderer also draws **Home Assistant dashboards**, card by card with Vitro, instead of loading Home Assistant's whole frontend. A view with a card it can't draw goes to the normal player. Each dashboard's fitted zoom is remembered, so it starts at the right size next time.

What came out of stress-testing it on the mirror:

- **Swiping back is instant:** the last 3 panes stay built in the background, and they're the first thing let go when memory gets tight.
- **Smoother motion:** sparkles and petals redraw at most 30 times a second (20 when they cover the whole screen). The busiest test pane went from 35 to 55 frames a second, with far fewer slow frames.
- **The burn-in saver** drifts natively now.
- **Fonts:** weight 600 is drawn natively, and the app fetches the weights a pane might use ahead of time, so lighter or bolder text no longer sends a pane to the browser.

### Install

> [!NOTE]
> **On the lemon glass panes 2AO image (or mirror-android-3):** press **Install** on the mirror's **Mirror app** update entity in Home Assistant. No cable needed.

On image 1 or 2: `adb install -r mirror-kiosk-v1.0.0.apk` installs it over a signed 0.10.3 or newer and keeps your settings. The [update guide](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-app/update-app.md) has every step.

### Known limits

- Android doesn't turn the backlight fully off, so an Away brightness of 0 is very dim, not off. Use the Screen switch to turn the screen fully off.
- If Home Assistant tells you to turn the mirror off and on after the update, do it: the update is installed, but the old code is still running.
- The native renderer doesn't draw every widget yet. Those go in a browser box, which uses more memory while that pane is on screen, and once the browser engine has started it stays loaded until the app restarts.
- Rolling back to an earlier version hasn't been tested on a mirror yet, and neither has DASH. The Screen doesn't open YouTube pages, and RTSP over TLS (`rtsps://`) isn't supported.
- **Under investigation:** an `rtsp://` camera address whose password has special characters (such as `?`) can be refused by the camera, even when the characters are encoded. Use the **Camera** widget for that camera (it uses Home Assistant's own stream and login), or give the camera a separate user with a letters-and-numbers password.
- Casting straight from a phone isn't in this release. It's on the roadmap.
- This release was tested on one mirror (a RevP21).
