# How Lemon Glass Panes works

This page describes the parts of Lemon Glass Panes and how they connect.

## The big picture

```
 builder (sidebar)  ──saves──▶  Home Assistant  ◀──reads──  player (a web page)
 you design panes             stores panes, entity            draws one pane,
 and bind entities            bindings and displays           live, on one display
                                    │
                         one `select` entity per display
                       (your automations choose the pane)
```

- **The builder** is a full-screen panel in your Home Assistant sidebar (administrators only). You design panes there.
- **Home Assistant** keeps everything: your panes, which entities feed which widgets, your displays, and the pictures and videos you uploaded.
- **The player** draws one pane on a display. It is a web page that any browser can open. On a mirror, the Mirror Kiosk app (Android) or the Linux kiosk (Mirror 1.1) shows the pane full screen.

## Panes and widgets

A **pane** is a fixed 1080 x 1920 portrait canvas holding positioned **widgets**: for example a clock, a weather line, a calendar agenda, now playing, lights or a video. Positions are in plain pixels. The builder snaps to a 40 px grid. The outer 40 px is a safe zone, because a mirror's frame can hide the edge.

Widgets can size themselves to their content and flow below each other, so a section that grows pushes the next one down instead of overlapping it. A widget with nothing to show takes no space, or holds its place if you ask it to.

A **theme** restyles a whole pane at once. Black is see-through on a two-way mirror, so use a dark theme (such as Cream Night) on a mirror.

## Panes carry no entities

A pane describes layout only. Which Home Assistant entity feeds a widget is stored separately as a **binding**. Because of this, an exported pane contains nothing about your house, and the example panes work with nothing bound.

## Displays and switching panes

A **display** is a screen, usually a mirror. Each display gets one **`select` entity** whose options are your panes, plus a button per pane. Choosing an option switches what the display shows, so every normal Home Assistant trigger works: a time, a door, a presence sensor, a media player starting, a scene.

**Show when** rules switch individual widgets on and off (another widget is empty, an entity is in a state, someone is at the mirror, a time of day, certain days).

## Signing a display in

A display signs in once with its own limited login. Pairing with the code on the mirror's screen creates the login and sends it to the mirror. For a browser or an older app, **Set up a sign-in link…** shows the link and token once, and Lemon Glass Panes does not store the token. The login is a separate read-only Home Assistant user, allowed only from your home network: it can read, not control. The one change it may make is which pane its own display shows, after a swipe.

## The mirror app and the Linux kiosk

The Mirror Kiosk app runs on the Android Lululemon Studio mirror. It shows the pane full screen, plays video with Android's own player, and runs a small control server on your home network (brightness, reload, presence on and off) that Home Assistant and the mirror's **Settings** page use. From app 1.0.0 it draws most widgets with Android's own views; a widget it cannot draw runs in a small browser box in its place. The Linux kiosk does the same job on a Mirror 1.1 and uses the same Lemon Glass Panes entities. Camera presence looks for changes in light and sends a few numbers to Home Assistant. It never stores or sends a picture. [The mirror's camera](camera.md) says exactly what happens to its pictures.

## Agents

An AI agent can design a pane for you through Home Assistant's MCP Server, working in a private **draft**: one checked step at a time, never touching a live pane. When it finishes, the draft becomes a normal pane that you can edit by hand. See [Agents and automations](agents.md).

## Where your data lives

Lemon Glass Panes stores its data in Home Assistant's storage (`config/.storage/glass_panes.*`) and its uploads in a media folder. It sends nothing about your house to anyone else. A normal Home Assistant backup includes all of it. Some widgets download public data (radar, the moon photo, news feeds) when a pane uses them.

## Updates

The integration and the mirror app have separate version numbers. The player's pages come from Home Assistant, so most integration updates need no change on the mirror. [`compatibility.md`](compatibility.md) says when an app update is needed.

## How it's checked

[How Lemon Glass Panes is tested](testing.md) lists the checks each release goes through.
