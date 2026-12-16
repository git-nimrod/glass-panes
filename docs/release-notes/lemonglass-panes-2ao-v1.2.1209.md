## lemon glass panes 2AO v1.2.1209 (for the Lululemon Studio mirror)

The ready-made Android image for the Lululemon Studio mirror (FCC ID `2AOSD-RLSYM1R0`, board `MIR63A0-00-P1`), with Mirror app 1.2.1 built in. It replaces v1.0.1226. If your mirror already runs Lemon Glass Panes you don't need it: the app updates from Home Assistant. This one is for new installs and anyone who got stuck on the last image.

> [!CAUTION]
> **This permanently replaces the lululemon software and can't be undone.** Flashing ends Lululemon Studio on that mirror and almost certainly voids any warranty. Lemon Glass Panes isn't made by, affiliated with or endorsed by lululemon, and this image doesn't include lululemon's apps or the Studio service.

> [!IMPORTANT]
> This image is for the 2AO board only. It doesn't work on the Mirror 1.1 (FCC ID `VPYLBEE5HY1MW`). Check yours with [Which board do I have?](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-app/hardware.md#which-board-do-i-have)

### What changed

- **No more "Select a home app".** Every image since mirror-android-3 still had Android's stock launcher hiding in it under another name. The installer hid it after the first boot, but only over USB, so a mirror that never showed up on USB once Android started sat on that screen with no way to answer it. It's gone from the image now, and the build refuses any second home app.
- **Wi-Fi from the first boot.** Give the installer your network with `-WifiSsid` (it also asks when you double-click it) and it goes into your copy of the image before flashing, so the mirror joins Wi-Fi by itself without the USB step. The copy with your password in it is deleted after flashing.
- **Mirror app 1.2.1** is built in, with the voice fix for Home Assistant 2026.12 and the rest of [its release notes](https://github.com/git-nimrod/glass-panes/blob/main/docs/release-notes/app-v1.2.1.md).

### Check your download first

> [!WARNING]
> Both fingerprints have to match before you flash anything. In PowerShell: `Get-FileHash .\system.img -Algorithm SHA256`

```
e8e83770f6a640eedc0ffee891e02fe45c2fdfb9e10cae55a0c9a6be5915aa0f  system.img
6040c517bb98ff6d7d8f10c23374dbe5b7bba3a3ce200a76518689730fe496f4  userdata.sparse
```

The same lines are in `SHA256SUMS` below, and the installer checks both for you.

> [!NOTE]
> `userdata.sparse` was replaced on Dec 15, 2026. The first upload (`71752702...`) made the mirror write about 5 GB of zeros, so "Writing 'userdata'" sat there for a long time. The new one skips the empty space like v1.0.1226 did, so that step should take seconds again. What ends up on the mirror is the same. If you already flashed the old one, there's nothing to redo.

### Install

Follow [part 1 of the install guide](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-app/install-android-lululemon-studio.md). Short version: download `Glass-Panes-Mirror-Installer.zip` below, extract it, put the mirror in fastboot with the USB cable in, and double-click the launcher. It downloads this image, checks it and asks you to type **FLASH**. Then pair it in Home Assistant: Lemon Glass Panes > Mirrors > Add mirror > Pair with a code.

> [!NOTE]
> This is a fresh install. It erases the mirror's data, so a mirror that was already paired has to be paired again.

### Known limits

- I haven't flashed this exact build on my own mirror yet. It's the same recipe as v1.0.1226 with the launcher taken out and the Wi-Fi slot added, and every check in the build passed. If anything goes wrong, open an issue and I'll help.
- Video plays in software on the 2AO mirror right now. If your video is slow or stuttery, [open an issue](https://github.com/git-nimrod/glass-panes/issues/new/choose) and I'll personally reach out.
- Wi-Fi from the image hasn't been confirmed on every unit. If the mirror doesn't join, the installer's USB step still sets it up.
- Image updates still go through fastboot. Home Assistant can update the app but not the image.

### Licenses and credit

The Android and kernel source keep their own licenses, and the vendor binaries (Qualcomm, Quectel) belong to their owners. Big thanks to Onemoremichael, lrinQVQ, TimStewartJ, repairman29, porcuswine, vgab7 and everyone else in the mirror-repurposing community. If you own any of this and want it changed or removed, please open an issue.
