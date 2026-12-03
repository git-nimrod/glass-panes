## Mirror app 1.1.0

Mirror app 1.1.0 makes swipes dependable: a swipe no longer fires when someone walks past, gesture setup teaches one sweep at a time, and swipes up and down are new. It goes with integration 1.1.0; the full notes are in [v1.1.0](v1.1.0.md).

### Gestures

- **Still, sweep, stop.** The view has to be calm before the sweep (about 0.7 s, or 0.25 s right after a swipe that counted), and the sweep has to end. An arm that keeps going, or a person who walks out of view, is not a swipe.
- **The arm coming back does not count.** Holding an arm out and then bringing it home no longer slides the pane the wrong way.
- **Gesture zone.** Swipes count only in a centre band of the picture and only close to the mirror. Presence still watches the whole view.
- **Standing check.** In a lit room the mirror checks that a person is standing in front of it, at about the distance you taught, before it counts a swipe. It uses a small on-device pose model. Nothing leaves the mirror, and no pictures are kept.
- **Gesture setup, one sweep at a time.** The mirror tells you where to stand, shows a stick figure of what it sees, lets you mark the edges of your swipe area, and learns only from the sweeps you keep. Press **Keep** or **Redo**, or raise a hand to your head to keep a sweep. The pose model uses more CPU only while setup is open.
- **Swipes up and down.** Off until you turn them on. They can tell Home Assistant, move through a second list of panes, or both.
- **Every counted swipe is reported to Home Assistant**, which shows it as the mirror's Gesture event.
- **Hand flicks are removed.** Small wrist flicks are no longer taught or looked for. They were the main source of false swipes.

### Presence

- **Leave out part of the view.** Four margins (floor, top, left, right) tell presence which edges to ignore.
- **Only notice something tall.** Movement has to reach up to about head height before it counts as someone arriving.
- **Swipes without presence.** The camera runs for swipes even when camera presence is turned off.

The camera stays numbers-only: the mirror compares frames and sends counts, never pictures.

### On the mirror

- **Pane changes slide or fade.** A swipe left brings the next pane in from the right, and a swipe right brings it in from the left.
- **Swipe arrow and Listening pill** are redrawn.
- **Stuck videos reopen.** A video pane that stops is opened again by itself.

### Install

Update the integration to 1.1.0 first. Then, on the mirror's page in the builder, update the Mirror app to 1.1.0 and run **Set up gestures…** once.

### Known limits

- **Low light.** The mirror has no infrared light. Swipes need enough light to see an arm move, and the standing check is skipped in the dark.
- **The standing check can miss you.** On the tested mirror it failed to see a standing person on about 1 in 5 real swipes. Swipe again, or turn the check off under Fine-tune.
- **Some panes do not slide.** Dashboard, video and camera panes change without the slide or fade.
- **Tested on one mirror.** Timings may need another run of gesture setup in a different room or light.
