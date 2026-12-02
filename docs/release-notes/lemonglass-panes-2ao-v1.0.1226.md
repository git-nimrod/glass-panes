## lemon glass panes 2AO v1.0.1226 (for the Lululemon Studio mirror)

This is the ready-made Android image for the Lululemon Studio mirror (FCC ID `2AOSD-RLSYM1R0`, board `MIR63A0-00-P1`), under the **lemon glass** name the mirror community uses for its images. It carries on from `mirror-android-1` to `mirror-android-3`. Lemon Glass Panes Mirror app 1.0.0 is built in, so a freshly flashed mirror starts straight into Lemon Glass Panes and shows its pairing code.

> [!CAUTION]
> **This permanently replaces the lululemon software and can't be undone.** There's no way to back up the original first. Don't flash a mirror you still want to use as a Lululemon mirror.

> [!IMPORTANT]
> This image is for the 2AO board only. It doesn't work on the Mirror 1.1 (FCC ID `VPYLBEE5HY1MW`); that mirror uses the lemon glass VPY image instead. Check yours with [Which board do I have?](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-app/hardware.md#which-board-do-i-have)

### What's in it

- The Lemon Glass Panes Mirror app, built into the system and signed with the project's release key, so later app releases install from Home Assistant's update entity with no cable.
- The app is the only home screen, and Android keeps it running.
- Camera, microphone and location are allowed from the first boot, for presence, voice and Bluetooth scanning.
- The installer writes **your** computer's adb key into the image before flashing, can give the mirror your Wi-Fi, and can turn on adb over the network (`-NetworkAdb`, off unless you ask for it).
- Android's first-run screens are skipped, the screen stays on and the picture is portrait.
- While it boots, the mirror shows the lemon glass panes logo, a lemon tree whose leaves rustle, with its name underneath, on black so the glass stays a mirror around it.

### Check your download first

> [!WARNING]
> Both fingerprints have to match before you flash anything. In PowerShell: `Get-FileHash .\system.img -Algorithm SHA256`

```
7f5fcb462c90a0aba0a94756996e739e8774ae9dce1572aa9acae2ee16aabd65  system.img
81eb5648ec0b5ed13d520e90c597c9ff50f3ea57524e9d9554c2a71dc94c521d  userdata.sparse
```

The same lines are in the `SHA256SUMS` file attached below. The installer checks both for you before it flashes.

### Install

Follow [part 1 of the install guide](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-app/install-android-lululemon-studio.md) (also on [lemon.glass](https://lemon.glass/guides/#doc/2ao/install)). The short version: download `Glass-Panes-Mirror-Installer.zip` below, put the mirror in fastboot with the USB cable in, and run the launcher. It downloads this image, checks it and asks you to type **FLASH**. Then pair the mirror in Home Assistant: Lemon Glass Panes > Mirrors > Add mirror > Pair with a code.

> [!NOTE]
> **Coming from image 1 or 2?** This is a fresh install. It erases the mirror's data, so you'll need to pair it again afterwards.

### Security

- Only **your** adb key is trusted over USB, so anyone on a different computer gets refused.
- adb over the network is off unless you choose `-NetworkAdb`. If you turn it on, anyone on your home network who has your key's computer can reach it.
- Until it's paired, the app only answers pairing and status requests from the network.

### Known limits

- **Recovery:** image updates still go through fastboot. The mirror's recovery is lululemon's and it's signed, and the bootloader is locked, so Home Assistant can update the **app** but not the **image**.
- Other units and revisions have had less testing than the RevP21. Please tell us how yours goes with the "Report your mirror" issue form, and don't post your mirror's serial number.

### Licenses and credit

The Android and kernel source keep their own licenses, and the vendor binaries (Qualcomm, Quectel) belong to their owners. This build stands on the work of the Lululemon-mirror community, so a big thank you to Onemoremichael, lrinQVQ, TimStewartJ, repairman29, porcuswine, vgab7 and everyone else in the mirror-repurposing community. If you own any of this and want it changed or removed, please open an issue.
