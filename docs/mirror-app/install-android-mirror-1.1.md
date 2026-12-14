# Install the Android app on a Mirror 1.1 (experimental)

> [!WARNING]
> **Experimental.** This route has not been run on a real Mirror 1.1 yet. Only try it if you can wire a serial adapter, can afford to
> have the mirror out of action for a while, and keep the backup it makes. For a tested route on this board, use the
> [Linux kiosk (lemon glass VPY)](../mirror-linux/install.md).

This keeps the Mirror 1.1's own Android 10 and adds the Lemon Glass Panes Mirror app as its home screen, using Magisk. It is for the
**Mirror 1.1** only (NXP board, FCC ID `VPYLBEE5HY1MW`). A Lululemon Studio mirror with FCC ID `2AOSD-RLSYM1R0` uses the
[2AO guide](install-android-lululemon-studio.md).

The method comes from Glassworks' Mirror 1.1 research ([GlassworksHQ/glassworks](https://github.com/GlassworksHQ/glassworks)).

## What you need

| Item | Detail |
|---|---|
| Serial adapter | A USB serial adapter that does **1.8 V** (for example one with a 1.8 V jumper). A 3.3 V-only adapter can damage the board |
| Wires | 3 female-to-female jumper wires |
| Cable | A micro-USB **data** cable from the computer to the mirror |
| Computer | Windows, Mac or Linux with internet and about **17 GB free** for the backup. Mac and Linux need Python 3 |
| Wi-Fi | Network name and password |
| Home Assistant | Lemon Glass Panes **1.3.0 or newer** |

## 1. Wire the serial adapter

1. Unplug the mirror at the wall. With a second person, lay it face down on a blanket and remove the back panel.
2. Find the 3-pin header labelled **`A53_UART`** on the main board. Find its GND pin with a multimeter: which end is pin 1 isn't confirmed.
3. Set the adapter to **1.8 V**, then connect: adapter GND to header GND, adapter TX to the mirror's RX, adapter RX to the mirror's TX.
   Leave the adapter's VCC unconnected.
4. Plug the adapter and the micro-USB cable into the computer.

## 2. Get the installer

1. On [git-nimrod/glass-panes](https://github.com/git-nimrod/glass-panes), click **Code > Download ZIP** and extract it.
2. Open the folder `tools/mirror11-installer`.

## 3. Run it

- **Windows:** double-click `Install Lemon Glass Panes Mirror 1.1.cmd` and allow administrator rights (writing a whole disk needs them).
- **Mac or Linux:** open a terminal in that folder and run `sh install-mirror11.sh`.

Follow what it says. In order, it:

1. Asks you to plug the mirror's power in, stops it at U-Boot over the serial console, and checks that it is the Mirror 1.1 it knows.
   It stops if anything differs.
2. Makes the mirror's storage show up on the computer as a USB disk and **backs up all of it** (about 15 minutes), then checks the backup.
3. **RAM test:** starts Android with the app from memory only. Nothing is written. Look at the mirror: it should show the Lemon Glass
   Panes pairing screen.
4. Asks you to type **`INSTALL`**. Only then does it write: the patched boot image to the unused `boot_b`, a start command in U-Boot's
   settings, and a fresh userdata. **The mirror's Lululemon account and downloaded classes are erased.**
5. Restarts the mirror, puts the app on as a system app, turns the stock Mirror apps off and joins Wi-Fi. The first start takes about 5 minutes.

On Windows, the first time, the mirror's fastboot may need a driver: the installer shows the clicks (Device Manager > **USB download
gadget** > Update driver > Browse > Let me pick > Android Device > **Android Bootloader Interface**). If Windows offers to format a disk, click **Cancel**.

## 4. Pair it

In Home Assistant: **Lemon Glass Panes > Mirrors > Add mirror > Pair with a code**, and enter the code and address the mirror shows.

## Undo

This puts the mirror back exactly as it was, from the backup. Keep the backup folder: without it there is no undo.

- **Windows:** `powershell -ExecutionPolicy Bypass -File install-mirror11.ps1 -Undo "<backup folder>\mirror11-emmc.img"`
- **Mac or Linux:** `sh install-mirror11.sh undo --backup "<backup folder>/mirror11-emmc.img"`

Replace `<backup folder>` with the folder the installer printed.

## What it never touches

`boot0`/`boot1` (the signed U-Boot), `boot_a`, `dtbo_a`, `vbmeta_a` and `super`. Every write is read back.

## Warnings

- Never put 3.3 V or 5 V on the `A53_UART` pins, and never connect the adapter's VCC.
- Don't type `saveenv`, `mmc write` or `fastboot flash` at the U-Boot prompt yourself.
- Garbled text or no `u-boot=>` prompt: swap TX and RX, and check that the adapter is set to 1.8 V.
- Known gaps on this board: the microphone, the power key and GPU speed haven't been checked. Report what you see in an
  [issue](https://github.com/git-nimrod/glass-panes/issues/new/choose).
