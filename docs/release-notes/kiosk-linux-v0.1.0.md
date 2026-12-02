Linux kiosk 0.1.0 is the first release of the Lemon Glass Panes kiosk for the Mirror 1.1, the Lululemon Studio mirror with the NXP board
(FCC ID `VPYLBEE5HY1MW`). It comes built into the **lemon glass VPY** image (LemonadeMirror with the kiosk already on it), or
installs on top of the community's LemonadeMirror port with one command over SSH. Then you pair the mirror in Home Assistant like any
other Lemon Glass Panes mirror.

> [!IMPORTANT]
> Getting the image or LemonadeMirror onto the mirror means opening the case. The guide links to
> [jmurzy/mirror1.1](https://github.com/jmurzy/mirror1.1) and the [LemonadeMirror](https://github.com/ikiiftekhar2/lemonademirror)
> docs for that part. You also need the Lemon Glass Panes integration **1.0.0 or newer**.

## Install

**A mirror still on Lululemon's software:** flash the **lemon glass VPY** image with its flasher (Windows, macOS or Linux). It has the kiosk
built in. Get it from the newest **lemon glass VPY** release and follow the guide below.

**A mirror already on LemonadeMirror:** SSH into it and run

```
sudo apt-get install -y curl && curl -fsSL https://raw.githubusercontent.com/git-nimrod/glass-panes/main/mirror-linux/get.sh | sudo sh
```

The full guide, with pairing, updates and how to undo the install, is
[Installing Lemon Glass Panes on a Mirror 1.1](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-linux/install.md).

## Features

- Your panes, full screen and upright, in Chromium.
- Pairing with a code, same as on the Android mirror.
- Brightness and screen on/off from Home Assistant.
- Presence from the camera, including in a dim room. Numbers only; it never keeps or sends a picture.
- **Swipe between panes** with a sideways movement of your hand, like on the Android mirror (switch it on in Home Assistant). People
  walking past don't count: a swipe only counts when the room was still for a moment before it started.
- **Also use a sensor:** another presence sensor (like a radar sensor) can count as someone at the mirror, for a room too dark for the camera.
- The speaker as a media player in Home Assistant, for Music Assistant and announcements.
- **The Screen media player**, like on the Android mirror: a video, picture or song full screen over the pane, played by mpv.
- Bluetooth proxy, voice and wake word, all off until you switch them on in Home Assistant. Voice timers ("set a timer for 5 minutes")
  ring on the mirror, and the mirror listens for your answer when the assistant asks a follow-up question.
- A picture of what the screen shows, for Home Assistant (never the camera), and screen rotation from Home Assistant.
- Updates through Home Assistant. The mirror only installs updates signed by this project, and goes back to the previous version if a
  new one fails to start. You can also roll back with `glass_panes.rollback_mirror_app`.
- Automatic recovery when the page gets stuck, and a diary at `/log` you can attach to an issue.

## Credits

The kiosk builds on the work of the people who got Linux running on this board in the first place: jmurzy for
[jmurzy/mirror1.1](https://github.com/jmurzy/mirror1.1), ikiiftekhar2 for
[LemonadeMirror](https://github.com/ikiiftekhar2/lemonademirror) and gouda-percha for
[Making Lululemonade](https://failedattempts.neocities.org/). Thanks also to @aguilaair from [Glassworks](https://github.com/GlassworksHQ/glassworks), who shared Vitro,
the renderer that native panes on the Android mirror are built on, and Kiln, the Glassworks web installer for the Lemon Glass Panes Android image,
and to the Discord testers who ran this on their mirrors first. None of this would exist without them.

## Known limits

- It has only run on a few mirrors so far.
- On one mirror the first page took several minutes to show up after installing. I'm still looking into it; if it happens to you, open
  an issue with the output of `journalctl -u gp-kiosk -b --no-pager | tail -80`.
- Voice and the wake word are built but still in testing. The wake word needs one extra library (see the guide).
- Video playback isn't smooth on this board yet, and the board has no touch panel.
- Swipes need to know how the camera's picture is rotated. The default matches the Android mirror; if swipes go the wrong way or never
  count, see the guide.
- Panes are drawn in the browser on this board. The Android mirror can draw them natively to save memory; this board has enough memory
  without it.

<details>
<summary>Files on this release</summary>

- `glass-panes-kiosk-linux-v0.1.0-install.tar.gz`: the installer, downloaded by the install command
- `glass-panes-kiosk-linux-v0.1.0.tar`: the signed update that Home Assistant sends to mirrors
- `SHA256SUMS`: checksums for both
</details>
