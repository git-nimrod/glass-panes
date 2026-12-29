# The mirror's camera: what Lemon Glass Panes does with it

Putting a doorbell or other Home Assistant camera on a pane is a different page: [Live cameras on a pane](cameras.md).

A Lululemon Studio mirror has a camera above the glass. Lemon Glass Panes uses it for two things: noticing that someone is at the mirror
(**presence**) and **swiping between panes**. Both work from changes in light only.

**Summary:** Lemon Glass Panes gives no one a view through the mirror's camera, including you, Home Assistant and other devices on
your network. The pictures stay in the mirror's memory, they are never saved, and Lemon Glass Panes has no function that shows or sends one.

## What happens to a picture

1. The camera hands the mirror app a picture, small and at a slow rate (on a Mirror 1.1 the kiosk asks for a tiny grey one).
2. The app shrinks it to a grid of brightness values: 16 x 12 squares for presence, 32 x 24 for swipes. At that size the grid shows
   no face, person or room, only light and dark patches.
3. It compares the grid with the one before and counts how many squares got lighter or darker, and where they sit.
4. The app discards the picture and the grid. The next picture replaces them.

The result is a few numbers: how much changed, roughly where, and whether that matches someone being there or a swipe. A
blurry or frosted cover over the lens does not stop presence or swipes, because they use only rough light and shadow.

## What leaves the mirror

Only numbers, and only to your own Home Assistant:

- **Someone there**: on or off, plus how much movement the camera saw and the presence settings. Home Assistant reads it from the
  mirror every few seconds (and a webhook, if you set one up, gets the same numbers).
- **Swipes**: when one counts, the mirror shows the next pane (or the one before) and tells Home Assistant which one, so the pane
  selector follows. The Gestures card's **Tuning** shows counts only: how many sweeps counted, and how many did not and why.
- **The mirror's diary** (`/log`) notes that presence started or a swipe happened, never a picture.
- **Gesture setup** keeps each practice swipe as seven numbers (arm or hand, which way, how far, how long, how many looks, how many squares changed, how high), on the mirror only. "Forget setup" on the Gestures card deletes them.

No picture, grid, face or recording is ever written to the mirror's storage, sent over the network, or kept for later.

### Research tools (off unless someone asks for them)

The app also carries tools for people researching new gestures. They do nothing until someone with the mirror's key asks for them over the
network, and they stop by themselves after the time asked for (at most 10 minutes).

- **Hand cursor and camera check** (`/probe/cursor`, `/probe/orient`): for as long as they run, the camera works at up to 640 pixels
  wide and a body-pose model (MoveNet, on the mirror itself) finds 17 body points, such as shoulders and wrists, in each picture. It
  does not recognise faces or tell people apart. Only the points' positions come out, as numbers, and while it runs a small stick
  figure in the corner of the screen shows that it is looking.
- **Motion recordings** (`/probe`): a guided recording of the same brightness-grid numbers swipes use, with on-screen prompts.

Pictures stay in memory as above; the numbers are kept only until the app restarts.

## Things that are not the mirror's camera

- **A picture of the screen** (`glass_panes/mirror/screen_capture`, Home Assistant administrators only): this is what the mirror
  is *showing*, drawn from its own screen, the way a screenshot is. It never includes the camera. It is made only when you ask and
  kept nowhere.
- **The Camera widget** on a pane: it shows one of *your Home Assistant cameras* (a doorbell, a garden camera) on the mirror. It has
  nothing to do with the mirror's own camera, and Lemon Glass Panes never offers the mirror's camera as one.

## Switching it off

- Switch **Presence detection** off for a mirror (its switch in Home Assistant, or on the mirror's page in Lemon Glass Panes) and
  **Someone there** stays off.
- **2AO mirror:** the camera stays on while **Swipe between panes** is on, because swipes work without presence (Mirror app 1.1.0 or
  newer). Switch both off to close the camera.
- **Mirror 1.1 (Linux kiosk):** switching presence off closes the camera, and swipes stop.
- **Swipe between panes** is off until you switch it on.
- To stop the camera seeing anything, cover it. Lemon Glass Panes works without presence; panes still switch from your
  automations.

## The microphone

The microphone is only used while **Voice** is switched on (off by default), and a sign shows on the mirror whenever it listens. The
mirror's microphone test (`/mic/test`) reports how loud it was, as numbers, and records nothing. More in [Voice assistant, wake word and Bluetooth proxy](voice-and-bluetooth.md#privacy).

More on the microphone, Bluetooth and what reaches the internet: [Privacy](privacy.md).

## Checking it yourself

The code for everything on this page is in these files:

- The Android mirror app: `mirror-app/app/src/main/java/com/nimrod/mirrorkiosk/Presence.kt`, `MotionFeatures.kt` and `Gestures.kt`.
- The Mirror 1.1 kiosk: `mirror-linux/agent/gpagent/presence.py` and `gestures.py`.
- What Home Assistant accepts from a mirror (only the numbers listed above; anything else is dropped):
  `custom_components/glass_panes/mirror_lib.py`.
