## Linux kiosk 0.1.8

Bug fixes for the Mirror 1.1. The big one is bass: the woofers have been silent this whole time.

### Fixes

- **The woofers play.** Only the tweeters were getting sound. This one is a script you run once, see Install. Thanks to ril3y for finding it.
- **A frozen screen comes back by itself.** If the screen program locked up completely, the kiosk asked it to stop and then waited forever. Now it ends it after 8 seconds and starts a new one.
- **A restarted screen that never loads gets another try.**
- **The screen dims again after a camera error.** One error used to turn dimming off until the next restart.
- **`sudo reboot` comes back by itself.** The installer adds LemonadeMirror's restart fix if your mirror doesn't have it.
- **Status answers faster** when Home Assistant asks for a lot at once, so its controls shouldn't drop out.

If a page freezes, the log now says what the mirror was doing at the time (`kiosk_facts`). I still don't know why some mirrors freeze, so if yours does, please send me that part of the log.

### Install

Press **Install** on the mirror's update in Home Assistant. That gets you the screen, dimming and status fixes.

For the bass and the restart fix, SSH into the mirror and run:

```
curl -fsSL https://raw.githubusercontent.com/git-nimrod/glass-panes/main/mirror-linux/get.sh | sudo sh
cd /var/lib/glass-panes/installer/mirror-linux/tools
sudo sh fix-woofers.sh
sudo systemctl restart gp-agent gp-kiosk
sudo sh fix-woofers.sh --test
```

The last line plays two quiet low tones and should say PASS.

### Testing

The bass fix ran on one Mirror 1.1. The rest passes its tests but hasn't run on a mirror yet. As always, let me know how it goes on Gen 2.

### Known limits

- A mirror can still hang on a restart for a reason I haven't found. If it isn't back after two minutes, unplug it for ten seconds.

### Problems?

[Open an issue](https://github.com/git-nimrod/glass-panes/issues/new/choose) and I'll personally reach out.
