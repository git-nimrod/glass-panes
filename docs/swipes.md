# Swipe between panes

Sweep an arm sideways in front of the mirror and it shows the next pane, or the one before. The mirror's camera sees only movement, counted as numbers, never a picture.

## What you need

- **2AO mirror (Android):** Mirror app 1.0.0 or newer. Everything marked *(app 1.1)* below needs Mirror app 1.1.0.
- **Mirror 1.1, VPY board (Linux):** the Linux kiosk. It has sideways swipes, tuning and, from kiosk 0.1.4, gesture setup (one sweep at a time, with no stick figure), without the other app 1.1 features.

With an older app, the **Swipe between panes** switch shows as unavailable and the mirror's page says it needs a newer app.

## Switch it on

1. Open **Lemon Glass Panes** in the sidebar and open the mirror's page (the gear on its chip in the top bar).
2. Under **Gestures**, switch on **Swipe between panes**.
3. Optional: under **Pane order**, add the panes you want, in the order you want. With none chosen, a swipe steps through every pane in the order of the pane list. The same list is used by the Gen 2 bottom button and the mirror's **Next pane** and **Previous pane** buttons, and you can set it with swipes off.

The same switch is `switch.glass_panes_<display>_swipe_between_panes` on the mirror's device in Home Assistant. Its `panes` attribute lists the chosen panes.

## How to swipe

1. Stand still in front of the mirror for a moment.
2. Sweep an arm sideways across your body, and stop:
   - **towards your left** shows the next pane;
   - **towards your right** shows the one before.
3. An arrow shows on the mirror for a moment when a swipe counts, and the pane slides in *(app 1.1)*.

With Mirror app 1.1 a swipe has to start from stillness, end, and come from someone standing in front of the mirror, so walking through the room does not change the pane. The arm coming back does not count. With Mirror app 1.0 and the Linux kiosk, swipes count once presence has noticed you.

Swipes work best with the room light on. See [Presence and gestures](getting-started.md) for how they hold up in low light.

## Teach the mirror your swipes (2AO mirror)

**Set up gestures** tunes swipes to the way you move. With Mirror app 1.1 you teach one sweep at a time:

1. Stand in front of the mirror.
2. On the mirror's page, under **Gestures**, press **Set up gestures…**. The mirror shows the same steps on its own screen, with a stick figure of what it sees.
3. Follow the steps for where to stand and for the edges of your swipe area.
4. Press **Teach** next to a gesture and make one sweep. Press **Keep** or **Redo**, or raise a hand to your head to keep it. Swipes to your left and to your right are needed; up and down are optional.
5. Press **Finish and save** when you have enough of each.

Only sweeps you kept are learned from. The mirror keeps movement numbers only, never a picture. **Forget setup** puts swipes back to the built-in settings.

With Mirror app 1.0 the setup is timed: the mirror's screen leads you through standing still and a set of swipes each way.

On the Linux kiosk, gesture setup needs kiosk 0.1.4 or newer. An older kiosk's Gestures section says "Needs a newer kiosk".

## Swipes up and down *(app 1.1)*

Up and down are off until you turn them on under **Gestures** > **Fine-tune**. They can tell Home Assistant only, move through a second list of panes, or both.

Every counted swipe fires the mirror's **Gesture** event entity (`swipe_left`, `swipe_right`, `swipe_up`, `swipe_down`), so an automation can react to it.

## Tuning

**Fine-tune** under **Gestures** changes how swipes are counted:

| Setting | What it does |
|---|---|
| **Sensitivity** | Low, Normal or High. High counts shorter, slower sweeps. Turn it up if your swipes are missed, down if panes change when nobody meant them to |
| **Gesture zone** *(app 1.1)* | Swipes count only in a centre band of the picture, and only close to the mirror |
| **Check someone is standing there** *(app 1.1)* | In a lit room, a swipe counts only when a person is standing in front of the mirror. Switch it off if your swipes are often missed |
| **Pane change** *(app 1.1)* | Slide, fade or none |
| **Camera turned** | How far the camera's picture is turned from upright: 0°, 90°, 180° or 270°. 270° is right for the tested 2AO mirror. Change it only if swipes never come, or up-and-down moves count as sideways swipes |
| **Camera picture is mirrored** | Switch this if every swipe goes the wrong way |

Mirror app 1.1 does not count quick hand flicks, which caused most unintended swipes.

Below the settings, **Not counted** lists why recent sweeps didn't count: too short, too slow, still moving, the arm coming back, the same sweep twice, nobody standing there, or a whole body walking by.

## Troubleshooting

- **Nothing happens.** Check that **Swipe between panes** is on, that you stood still for a moment first, and that the room is lit.
- **Swipes stop working at one end of the list.** A pane in **Pane order** was deleted. From integration 1.1.1 a deleted pane is taken out of the list, and from Mirror app 1.1.1 (Linux kiosk 0.1.2) a swipe skips it. On older versions, remove it from the list by hand.
- **Swipes are often missed** *(app 1.1)*. Run **Set up gestures…** again where you normally stand. Stand still for a moment before each sweep. On app 1.1.0, if you stand close, widen **Gesture zone**: a sweep that starts at the side of the camera's view was turned away (fixed in 1.1.1 when **Check someone is standing there** is on).
- **Panes change when nobody meant them to.** Lower **Sensitivity**. On Mirror app 1.0, update to 1.1.
- **Every swipe goes the wrong way.** Switch **Camera picture is mirrored**.
- **Swipes never count, or up-and-down moves count as sideways.** Try another **Camera turned** value, one at a time.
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

- `glass_panes.set_mirror_swipes` switches swipes on or off and sets the panes and the tuning.
- `glass_panes.set_up_mirror_gestures` starts, stops or forgets gesture setup. Someone has to stand at the mirror and swipe, so start it only when a person asks.

Details: [Agents and automations](agents.md). How the camera is used: [The mirror's camera](camera.md).
