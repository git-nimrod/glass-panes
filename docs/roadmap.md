# Roadmap

This page lists planned work. It has no dates, the order can change, and an item can be dropped if the mirror hardware cannot do it. Last updated for v1.1.1 (December 2026).

## Done in earlier releases

These items were on earlier versions of this page and have shipped:

| Item | Shipped in | Where to read about it |
|---|---|---|
| Bluetooth proxy | Mirror app 0.13.0 | [Voice assistant, wake word and Bluetooth proxy](voice-and-bluetooth.md) |
| Voice assistant with an on-mirror wake word | Mirror app 0.13.0 | Same guide |
| Swipe between panes and gesture setup | Mirror app 1.0.0, Linux kiosk 0.1.0 | [Swipe between panes](swipes.md) |
| Dependable swipes: no swipe from someone walking past, gesture setup one sweep at a time | v1.1.0, Mirror app 1.1.0 | [Swipe between panes](swipes.md) |
| Swipes up and down, and a Gesture event in Home Assistant | v1.1.0, Mirror app 1.1.0 | [Swipe between panes](swipes.md) |
| Presence that ignores part of the room | Mirror app 1.1.0 | [v1.1.0 release notes](release-notes/v1.1.0.md) |
| One page per mirror in the builder | v1.1.0 | [v1.1.0 release notes](release-notes/v1.1.0.md) |
| Live cameras on a pane | Mirror app 1.0.0 | [Live cameras on a pane](cameras.md) |
| Home Assistant dashboards on a pane, drawn natively on the 2AO | v1.0.0, Mirror app 1.0.0 | [Show a Home Assistant dashboard on the mirror](dashboards.md) |
| Videos and pictures full screen from Home Assistant | Mirror app 1.0.0, Linux kiosk 0.1.0 | [Show videos and pictures on the mirror](screen-player.md) |
| Screen on/off switch and quiet hours | v0.13.0, Mirror app 0.13.0 | [Getting started: Quiet hours](getting-started.md#quiet-hours-screen-off-at-night) |
| Brightness that follows a light sensor | v0.13.0 (blueprint) | [Getting started: Recipe](getting-started.md#recipe-show-the-pane-when-someone-walks-up) |
| Lemon Glass Panes on the Mirror 1.1 (NXP board) | v1.0.0, Linux kiosk 0.1.0 | [Installing Lemon Glass Panes on a Mirror 1.1](mirror-linux/install.md) |
| Fastboot on Linux | Guide | [fastboot-linux.md](mirror-app/fastboot-linux.md) |

The full lists are in the [release notes](release-notes/).

## Planned

Each item has a status:
- **Not started:** an idea, nothing built.
- **In progress:** someone is working on it.

| Item | Status | Notes |
|---|---|---|
| Weather particles: rain, snow and wind drawn over a pane, following the weather | In progress | Requested in issue #24. |
| Custom widgets, and a shared place to find widgets other people make | Not started | |
| A widget catalogue inside the edit area: every widget type with a preview and what to bind to it | Not started | A first version shipped in v0.12.0 as a separate screen and was removed in v0.12.1 until it is rebuilt. |
| A direct music player in the app (DLNA or Sendspin), so Music Assistant reaches the mirror without Home Assistant in between | Not started | |
| A page per board revision: what works, with the exact files and commands | Not started | |
| Casting from phones and computers, iPhones included | Not started | The mirror app already has an FCast receiver (the open protocol Grayjay uses), switched off: FCast works only from Android and desktop apps, so it waits until iPhones can cast too (AirPlay or Google Cast). |
| Lower memory use on the mirror | In progress | The mirror has under 1 GB of memory. App 1.0.0 draws most widgets with Android's own views to save memory. What you can do today: [Keep the mirror running smoothly](performance.md). |

## Mirror 1.1 (NXP board)

The two kinds of mirror run different software and answer the same control calls, so Home Assistant, the builder and the player work the same with both. The Android mirror (FCC ID `2AOSD-RLSYM1R0`) runs the Mirror Kiosk app. The Mirror 1.1 (FCC ID `VPYLBEE5HY1MW`) runs the community LemonadeMirror Linux port with the Lemon Glass Panes kiosk on top. The projects it builds on are listed on the [compatibility page](compatibility.md#other-boards-and-write-ups).

If you have a Mirror 1.1:
- Try the kiosk and report what worked, what did not, and how long the first page took to show.
- If you publish your own write-up or repository for this board, open an issue and it can be linked.

This project does not publish instructions for building or modifying system images. It links to the people who have done that work.

## Requests

Open a [GitHub issue](https://github.com/git-nimrod/glass-panes/issues/new/choose) with a feature request or with findings from your own mirror. Do not paste tokens or webhook addresses.
