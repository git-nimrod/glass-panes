# Swipe between panes

Sweep a hand sideways in front of the mirror and it shows the next pane, or the one before. The mirror's camera sees only movement, counted as numbers, never a picture.

## What you need

- **2AO mirror (Android):** Mirror app 1.0.0 or newer.
- **Mirror 1.1, VPY board (Linux):** the Linux kiosk.
- **Presence detection** switched on for the mirror. Swipes use the same camera, and they count only once the mirror has noticed someone in front of it.

With an older app, the **Swipe between panes** switch shows as unavailable and the Settings page says it needs a newer app.

## Switch it on

1. Open **Lemon Glass Panes** in the sidebar, press **Settings** and pick the mirror.
2. In the **Gestures** section, switch on **Swipe between panes**.
3. Optional: under **Panes to swipe through**, add the panes you want, in the order you want. With none chosen, a swipe steps through every pane in the order of the pane list.

The same switch is `switch.glass_panes_<display>_swipe_between_panes` on the mirror's device in Home Assistant. Its `panes` attribute lists the chosen panes.

## How to swipe

1. Stand in front of the mirror for a moment, so it notices you.
2. Sweep a hand sideways across your chest:
   - **towards your left** shows the next pane;
   - **towards your right** shows the one before.
3. A large arrow shows on the mirror for a moment when a swipe counts.

Swipes work best with the room light on.

## Teach the mirror your swipes (2AO mirror)

**Set up gestures** has the mirror's own screen lead you through a short practice, and tunes swipes to the way you move.

1. Stand in front of the mirror.
2. On the mirror's Settings page, in **Gestures**, press **Start on the mirror**.
3. Follow the steps on the mirror's screen: stand still, ten arm swipes to each side, then ten hand flicks to each side. It takes about two minutes.

The mirror keeps movement numbers only, never a picture. Each setup adds to what it already knows, so someone else in the house can run it too. **Forget setup** puts swipes back to the built-in settings.

Gesture setup is not on the Linux kiosk yet. Its Gestures section says "Needs a newer kiosk".

## Tuning

The **Tuning** part of the **Gestures** section changes how swipes are counted:

| Setting | What it does |
|---|---|
| **Arm swipes** | Count a sweep of the whole arm across your body |
| **Hand swipes** | Count a small, quick flick of the hand at chest height. Never down by the floor, where a pet walks by |
| **Sensitivity** | Low, Normal or High. High counts shorter, slower sweeps. Turn it up if your swipes are missed, down if panes change when nobody meant them to |
| **Camera turned** | How far the camera's picture is turned from upright: 0°, 90°, 180° or 270°. 270° is right for the tested 2AO mirror. Change it only if swipes never come, or up-and-down moves count as swipes |
| **Camera picture is mirrored** | Switch this if every swipe goes the wrong way |

Below the settings, **Not counted** lists why recent sweeps didn't count: too short, too slow, too quick to see, the arm coming back, the same sweep twice, or a whole body walking by. Use it to decide which way to move **Sensitivity**.

## Troubleshooting

- **Nothing happens.** Check that **Presence detection** and **Swipe between panes** are both on, that the mirror has noticed you (stand still for a moment first), and that the room is lit.
- **Panes change when nobody meant them to.** Lower **Sensitivity**, or switch **Hand swipes** off.
- **Every swipe goes the wrong way.** Switch **Camera picture is mirrored**.
- **Swipes never count, or up-and-down moves count.** Try another **Camera turned** value, one at a time.
- **VPY mirror:** you can also set the camera's turn and mirroring over SSH on the mirror, then restart the agent:

  ```bash
  sudo glass-panes set gesture_rot 90
  ```

  ```bash
  sudo glass-panes set gesture_mirror on
  ```

  ```bash
  sudo systemctl restart gp-agent
  ```

  The rotation values are `0`, `90`, `180` and `270`.

## Automations and agents

- `glass_panes.set_mirror_swipes` switches swipes on or off and sets the panes and the tuning (`arms`, `hands`, `sensitivity`, `rotation`, `mirrored`).
- `glass_panes.set_up_mirror_gestures` starts, stops or forgets gesture setup. Someone has to stand at the mirror and swipe, so start it only when a person asks.

Details: [Agents and automations](agents.md). How the camera is used: [The mirror's camera](camera.md).
