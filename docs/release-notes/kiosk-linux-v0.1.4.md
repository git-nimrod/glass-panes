## Linux kiosk 0.1.4

The Mirror 1.1 catches up with the 2AO app. You get the bottom button, Music Assistant, screen orientation and a wake chime, plus fixes for the wake word and pairing again. Use it with Lemon Glass Panes 1.3.0.

### New

- **The bottom button.** Tap, double press and hold can each show the next or previous pane, switch the screen or reload. You set them from the mirror's device page, and every press fires the **Gesture** event.
- **Music Assistant player.** The mirror shows up as one of Music Assistant's own speakers (Sendspin). Off until you switch it on.
- **Screen orientation and wide panes.** Turn the picture to landscape or flip it from Home Assistant, and show 1920 x 1080 panes. Thanks to tonyvan222 ([#44](https://github.com/git-nimrod/glass-panes/issues/44), [#45](https://github.com/git-nimrod/glass-panes/issues/45)).
- **Wake chime.** A short sound when the mirror hears the wake word. Turn it off with the **Wake chime** switch. Thanks to wlai-lp ([#49](https://github.com/git-nimrod/glass-panes/issues/49)).
- **Gesture setup** on the mirror's own screen, one sweep at a time, and the newer swipe detector from the 2AO app.
- **Start-up screen** with the **Start-up logo** switch, and an even fade-in between panes.
- **Camera that never starts?** Some Mirror 1.1 units have an OV5645 camera. `sudo sh tools/fix-ov5645-camera.sh --check` says which one you have, and without `--check` it fixes an OV5645 (keeps the originals, `--undo` puts them back). Worked out by tonyvan222 ([#46](https://github.com/git-nimrod/glass-panes/issues/46)), building on jmurzy's camera notes. Only one mirror has tested it so far.

### Fixes

- **One "Okay Nabu" is one conversation again** ([#40](https://github.com/git-nimrod/glass-panes/issues/40)). After the wake word fired once, every conversation that ended started a new one within the same second, with nobody talking, until you turned the **Wake word** switch off. The wake word detector still remembered hearing the phrase from before the conversation, so the first bit of sound afterwards set it off again. The kiosk now clears that memory when a conversation ends, when the microphone opens, and right after the phrase is heard. Thanks to wlai-lp, who found the cause, tested the fix on their own mirror and sent the same fix with a test ([#47](https://github.com/git-nimrod/glass-panes/pull/47)); their test ships in this release.
- **Pairing again shows the code again.** `sudo glass-panes set pairing on` let a new Home Assistant pair, but the mirror kept opening the old page, so the code never came back on screen. That left a mirror stuck after its Home Assistant was lost or reinstalled. The mirror now shows the pairing code until it is paired again.
- **Home Assistant over local HTTPS works again** ([#51](https://github.com/git-nimrod/glass-panes/issues/51)). Newer Chromium blocks pages on your network until a policy allows them, and the kiosk now sets the current policy names for the paired Home Assistant. Home Assistant also stops telling a Mirror 1.1 it needs "app 1.2.0".
- **Setup note for the wake word library.** Debian 13 doesn't come with `pip`, so the wake word setup in [Voice and Bluetooth](https://github.com/git-nimrod/glass-panes/blob/main/docs/voice-and-bluetooth.md#vpy-mirror-mirror-11-linux) now starts with `sudo apt install -y python3-pip`.

### Install

Press **Install** on the mirror's update entity in Home Assistant, or run the one-line install from [Installing Lemon Glass Panes on a Mirror 1.1](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-linux/install.md) again.

### Known limits

- I haven't run this build on a Mirror 1.1 myself. The tests feed the detector a phrase, a conversation and the silence after it, and check that only one conversation starts, and they pair a mirror, turn pairing on and pair it again.
- Everything listed under Linux kiosk 0.1.0's known limits still applies.
