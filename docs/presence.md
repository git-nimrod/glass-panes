# Presence and gestures: what each one watches

Both use the mirror's camera, and both work from changes in light only. No picture is kept or sent, and nothing recognises a face.

| | Presence | Gestures (swipes) |
|---|---|---|
| Question it answers | Is anyone in the room in front of the mirror? | Did someone at the mirror sweep a hand? |
| Where it looks | The camera's whole view, as far as **How close** allows | The **Gesture zone**: the middle of the view, and with **Close to the mirror only** on, near the mirror. With **Check someone is standing there** on, only with a person standing about where you stood in **Set up gestures** |
| What counts | Any movement | A sweep that starts from stillness, travels far enough, and then stops or comes back |
| What does not count | Nothing moving for **Stays on after they leave** | Walking through the room, coming into view, walking out of view, small movements far away |
| Settings | **Presence** on the mirror's page | **Gestures** on the mirror's page |

The two do not affect each other. Raising **How close** so presence notices someone across the room does not make swipes more sensitive, and on a 2AO mirror a swipe does not need presence to be on (Mirror app 1.1.0 or newer). On a Mirror 1.1 it does.

A swipe to your left shows the next pane and a swipe to your right the one before. The pane changes about a fifth of a second after your hand stops, because the mirror waits to see that the movement ended. Swipes up and down are off until you choose what they do under **Swipes up and down** (Mirror app 1.1): tell Home Assistant, change pane, or both.

## Leaving out part of the view (pets, a television, a doorway)

Under **Presence** on the mirror's page, **Ignore part of the view** leaves a strip of the camera's view out of both presence and swipes:

- **Floor** is for a pet that walks near the mirror. Start with a quarter and raise it if the pet still counts.
- **Top**, **Left** and **Right** are for things that move but are not people: a television, a curtain, a fan, a window, a doorway to a busy hallway.

A floor strip only covers pets near the mirror. A pet further away appears higher in the camera's view, above the strip. For that, switch on **Only notice something tall**. The camera sits at about head height, so a standing person's head is near the same line of the view however far away they are, and a pet stays well below it until it is several metres away. With this on, the mirror counts someone as there only when movement reaches that line, or is big enough to be someone right at the glass. Once someone is there, any movement keeps it on.

**Only notice something tall** needs **Set up gestures** to have run once, because that is where the mirror measures the line (your head, while you stand still). It can miss a small child, or someone who comes in sitting down. A pet cannot wake the mirror, but it can keep it awake for a while after you leave.

## Teaching the mirror your swipes

**Gestures** > **Set up gestures…** on the mirror's page opens a setup screen, and the mirror shows the same steps. You teach it one sweep at a time (Mirror app 1.1):

1. Stand where you usually stand. The mirror draws you as a stick figure when it can see you, and tells you how to stand (step back, step closer, to your left or right) until it says this is a good spot. Press **Next**, or raise a hand to your head. Only the body points are used; the camera's picture is never shown, kept or sent.
2. Press **Teach** next to a gesture. Swipes to your left and to your right are needed; swipes up and down are optional.
3. Stand still until the mirror says **Go**, then make one sweep and let your arm come back.
4. The mirror shows what it caught, as an arrow over the figure and as a distance and time. Press **Keep** or **Redo**. To keep it without touching anything, raise a hand to your head.
5. Repeat. Ten of each gesture is best; six of each arm swipe is the least. After ten the mirror moves to the next gesture.
6. Press **Finish and save**.

To choose where it works, use **Where it should work** on the same screen. **Mark swipe area** asks you to stand at the left edge, the right edge and the back of where swipes should count; **Mark presence area** asks for the left and right edges of where the mirror should notice you. At each one press **Mark here**, or raise a hand to your head. A mark is saved straight away. Marked swipe sides replace the **Gesture zone** width until you pick a width again, and the presence marks set **Ignore part of the view** for the left and right.

Only sweeps you kept are learned from, so the arm coming back, or anything else that moved, does not count. The camera runs at its quickest frame rate while the setup is open and returns to normal afterwards. Teaching swipes up and down saves their numbers; choose what they do under **Swipes up and down**.

## The standing check

**Set up gestures** also measures where you stand. While you stand still between sweeps the mirror looks at your outline and keeps one number: how wide your shoulders are in the camera's view. A setup that got that number switches **Check someone is standing there** on.

After that, a movement that looks like a swipe is taken only when the mirror finds a person:

- facing the mirror, with shoulders at least 60 % as wide as it measured (so up to about two thirds further back than where you stood),
- in the middle of the view, inside the **Gesture zone** (or the swipe area you marked),
- who was standing still there for about a second before the swipe, and whose shoulders did not move during it.

Someone walking past is side-on, so their shoulders look narrow however close they are, and someone across the room looks small. Neither changes the pane.

The check uses a body-outline model (17 body points, no face, numbers only). It looks about once a second while something is moving in view, every two seconds while someone stands there, and not at all in an empty, still room; one more look is taken when a swipe is about to count. It takes a little over a tenth of a second on the tested unit and starts while the mirror waits for your hand to stop, so a swipe is not slower. Run **Set up gestures** again if you move the mirror or stand somewhere else. **Forget setup** switches the check off.

In a dim room (picture brightness under 35) the model is not reliable, so the check steps aside and the movement rules decide alone.

## In low light

The camera has no infrared light of its own, so it needs some light in the room. These are measurements from the tested unit; **Diagnostics** on the mirror's page shows the camera's picture brightness (0 to 255) for your room.

| Room | Picture brightness | Presence | Gestures |
|---|---|---|---|
| Lit (daylight or a lamp) | 35 and up | Works | Work, and the standing check runs |
| Dim (light through an open door) | About 6 to 9 | Works. Someone walking in is noticed in about a second | Not reliable. The camera slows to about 7 pictures a second to gather light, so a quick sweep is seen in too few pictures. Use a slower, wider arm sweep, or add light. The standing check is skipped |
| Dark (door closed, no lamp) | About 3 | Does not work. The camera sees no change at all | Do not work |

In a dim room the mirror lowers how much change it needs and asks the camera for longer exposures by itself. For a room that is dark when people walk in, choose another presence sensor (a radar sensor, for example) under **Presence** > **Also use a sensor**. That sensor only helps presence: gestures always need the camera, so they need light.

## Screen follows presence (Mirror app 1.0.0, the Linux kiosk)

The mirror can light its own screen the moment its camera sees someone, and dim it again after they leave. It needs presence detection on.

1. Open **Lemon Glass Panes** in the sidebar and open the mirror's page (the gear on its chip in the top bar).
2. Under **Screen**, switch on **Light up when someone walks up**.
3. Set **Brightness while nobody is there** (0 is as dark as the panel goes; on the tested 2AO mirror Android keeps about 4 %).
4. Under **Presence**, **Stays on after they leave** sets how long it waits before dimming. **Fade in when the light comes on** under **Screen** sets the fade: from a dark screen the light comes on at once and the pane fades in over that time; from a lit away level the light rises over it.

In Home Assistant these are `switch.glass_panes_<display>_screen_follows_presence` and `number.glass_panes_<display>_away_brightness`. The **Brightness** number stays at the level you asked for; the **Brightness now** sensor shows what the screen really shows. If you use the presence brightness blueprint above for this mirror, switch that automation off.

## See also

- [Swipe between panes](swipes.md)
- [The mirror's camera: what Lemon Glass Panes does with it](camera.md)
- [Entities for a mirror](api.md#entities-for-a-mirror)
