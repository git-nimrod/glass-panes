# Lululemon Studio mirror, part 2: install the Lemon Glass Panes app

This is the second of two guides for the **Lululemon Studio mirror**. It installs the **Mirror Kiosk** app, which shows your Lemon Glass Panes player full screen, and then connects it to your display. **You only need this guide on a mirror still running image 1 or 2**; the lemon glass panes 2AO image from part 1 (like `mirror-android-3` before it) already includes the app.

You can copy and paste every command. Words in `<angle brackets>` are placeholders: replace them with your own values.

> **Delete the `<` and `>` as well.** `<mirror address>` becomes the address itself (the four numbers your router shows for the mirror), not those numbers inside `<` and `>`. Brackets left in are the most common reason a command fails (a typical message is "hostname contains invalid characters"). The next most common causes are a missing quote and a display id with capital letters; step 7 shows how to avoid both.

1. [Part 1: install Android](install-android-lululemon-studio.md) (do this first).
2. **This guide:** install the app.

To update an app that is already installed, see [Update the app](update-app.md).

## Before you start

You need all of these:

- [ ] **A mirror that already runs the replacement Android** from part 1, with Wi-Fi on and the picture upright.
- [ ] **A computer with `adb`.** It comes in Google's free "SDK Platform-Tools" download. Unzip it, then open a terminal in that folder. On Windows, click the folder's address bar, type `cmd` and press Enter.
- [ ] **A data micro-USB cable** from the mirror to the computer. Wi-Fi `adb` never authorizes on this mirror, so use the cable.
- [ ] **Lemon Glass Panes installed in Home Assistant.** For the older sign-in method (app older than 0.12), also add the mirror with **Add mirror** in the builder's top bar.
- [ ] **The app file**: `mirror-kiosk-v<version>.apk`, from the newest release on this project's [Releases page](https://github.com/git-nimrod/glass-panes/releases) whose tag starts with **`app-v`**. App releases are marked *pre-release* so that HACS ignores them. Releases up to `v0.10.4` also carry an identical copy.

Placeholders used below:

| Placeholder | What it is |
|---|---|
| `<HA address>` | Your Home Assistant address **as the mirror can reach it**, its IP, for example `http://192.168.x.x:8123`. Not `localhost`, and not `homeassistant.local` (Android 6 can't look up `.local` names) |
| `<display id>` | The id of your display: **lowercase** letters, digits and underscores only. In Home Assistant, open **Settings > Devices & services > Lemon Glass Panes** and the mirror's device: its pane select reads `select.glass_panes_hall_mirror`, and the id is what comes after `select.glass_panes_` (here `hall_mirror`). It is **not** the name you typed, and capital letters make the player say it can't find the display. Step 7 shows how to copy it exactly |
| `<mirror address>` | The mirror's IP address on your network (see your router's device list) |

### What can go wrong, and how to undo it

| Step | Risk | What can go wrong | Undo |
|---|---|---|---|
| 1 to 4 | Low | Nothing changes until step 4. If another copy of the app is installed with a different signing key, Android refuses. The only way past that is to uninstall it, which **erases its saved settings** | [Undo it](#undo-it) |
| 5 Camera permission | Low | The app can then use the camera. It only ever produces a few numbers (see [What the camera does](#what-the-camera-does-and-does-not-do)) | `/presence/off`, or uninstall |
| 7 Address and login | Low | The login token is stored in the app on the mirror. It also appears in your computer's command history | **Replace** the login in the builder, which stops the old one working |
| The control port (8099) | **Medium** | Until you set a key, anyone on your home network can change brightness, play video or switch presence. It never exposes camera pictures | Set a key ([optional step](#optional-protect-the-control-port-with-a-key)). Keep the mirror on a network you trust |

## 1. Connect the mirror to your computer

1. Plug the micro-USB cable into the mirror and your computer.
2. In the terminal, run:
   ```bash
   adb devices
   ```
3. **Expected:** one device, listed as `device`.
   - If it says `unauthorized`, look at the mirror's screen for **Allow USB debugging?**. The touch screen doesn't work, so answer it from your keyboard with `scrcpy --otg` ([how](adb-commands.md#approving-allow-usb-debugging-with-no-touch-screen)): tick **Always allow**, choose **OK**, and run `adb devices` again. If it still says `unauthorized`, your computer is not using the key the mirror trusts: see [part 1, Install by hand, step 2](install-android-lululemon-studio.md#install-by-hand).
   - If nothing is listed, try another cable or another USB port. The cable is the most common cause: many micro-USB cables only charge and carry no data.
   - If it worked before and now lists nothing, try a different USB port on the computer, then run `adb kill-server` and `adb devices` again.

## 2. Check what is on the mirror (nothing changes)

```bash
adb shell pm list packages com.nimrod.mirrorkiosk
```

**Expected:** no output on a fresh mirror. If it prints `package:com.nimrod.mirrorkiosk`, the app is already installed and step 4 will update it.

## 3. Check the app file is genuine

Every signed release app is signed with the project's release certificate. If you have the Android build-tools, check yours:

```bash
apksigner verify --print-certs mirror-kiosk-v<version>.apk
```

The SHA-256 digest it prints must be exactly:

```
f01c1695256290f39fb5d552538aed723434157ffd4714ac6a19bf169af58dba
```

If it is different, this project did not sign that file. **Do not install it.** This check is optional for a file downloaded from this project's Releases page, and it is the only way to confirm the file is genuine.

## 4. Install the app

Put the `.apk` in the same folder as `adb`, then run:

```bash
adb install -r mirror-kiosk-v<version>.apk
```

`-r` means "replace it if it is already there, and keep its settings". **Expected:** it prints `Success`.

**If you see `INSTALL_FAILED_UPDATE_INCOMPATIBLE`:** the copy on the mirror was signed with a different key. Uninstall it and install again. This **erases the app's settings**, so write down its page address and login first:

```bash
adb uninstall com.nimrod.mirrorkiosk
adb install mirror-kiosk-v<version>.apk
```

## 5. Allow the camera (for presence detection)

The app has no screen to ask for permission, so on Android 6 you grant the camera permission from your computer. Run this again after any uninstall, because an uninstall removes the permission:

```bash
adb shell pm grant com.nimrod.mirrorkiosk android.permission.CAMERA
```

Skip this step if you do not want presence detection. The rest of the app works without it.

## 6. Make a login for the display (app older than 0.12 only)

With app 0.12.0 or newer, skip this step and pair with a code in step 7.

1. In Home Assistant, open **Lemon Glass Panes** in the sidebar and open the mirror's page (the gear on the mirror's chip in the top bar).
2. Under **Connection**, open **Fine-tune** and press **Make a sign-in link…**.
3. The builder shows a link that contains the display's access token. **It is shown once.** Keep that tab open for the next step. Paste the token only into the command below, never into a chat, a forum post or an issue. If you close the tab before you use it, or the token was pasted somewhere public, press **Set up a sign-in link…** again (or **Replace**); this stops the old token working.

## 7. Start the app and point it at your display

### Pair with a code (app 0.12.0 and newer)

With app 0.12.0 or newer, use this method and skip steps 7a to 7c. You do not make a login or run a long command.

1. Start the app on the mirror (restart the mirror, or run `adb shell am start -n com.nimrod.mirrorkiosk/.MainActivity`). A mirror that is not set up shows **a six-digit code and its own address** on the screen. The address appears once the mirror is on Wi-Fi, which can take a few minutes after the installer or a restart. If it is still missing, you don't need to restart: the installer window prints it ("the mirror is on Wi-Fi at ..."), and your router's device list has it too. App 1.2.2 and older never add it after the screen is drawn, so use one of those.
2. In Home Assistant open **Lemon Glass Panes** and press **Add mirror** in the top bar (the first time, the form is already open). A mirror you already added has **Pair with a code…** under **Connection** on its page instead.
3. Type the six digits and the mirror's address (shown under the code, with or without `:8099`), and give it a name. The Home Assistant address is under **Advanced** and is filled in for you, with Home Assistant's IP when it can be. Change it if it starts with `https` or ends in `.local`: type the local `http` address with Home Assistant's IP instead, such as `http://192.168.x.x:8123` (never `localhost` or `homeassistant.local`). Press **Add and pair**.
4. **Expected:** "Paired. Waiting for it to load its page…", and within a minute the mirror's card says it loaded its page, and your pane is on the mirror. Home Assistant created the display's login and sent it to the mirror. If the card says it has its login but has not loaded its page, the mirror cannot reach the Home Assistant address: fix it under **Advanced** and press **Pair again**.

If the code is refused, check the digits on the screen. After five wrong tries the mirror waits a minute and shows a new code. To pair a mirror that is already set up (for example after moving to a new Home Assistant), run `adb shell "am start -n com.nimrod.mirrorkiosk/.MainActivity --es pair 1"`, which shows a code again.

The code and the login travel over your home network as plain `http`, like everything else between the mirror and Home Assistant. Pair on your own network, not a shared one.

### Sign in with a token (app older than 0.12)

This method uses the login from step 6 and one `adb` command, in three parts. Most problems at this step come from a small typo.

### 7a. Get your player address from Lemon Glass Panes

The address contains your display's id, and the id is **lowercase**. Copy it from Lemon Glass Panes instead of typing it.

1. In Home Assistant, open **Lemon Glass Panes**, open the mirror's page (the gear on the mirror's chip in the top bar), and under **Connection** > **Fine-tune** press **Open this mirror’s page in a tab**.
2. **Expected:** a new tab with a sign-in screen asking for a token (don't enter anything yet), or, if this browser has signed in before, your pane. An error page or a blank page means a problem with the display or with Home Assistant; fix that before you continue on the mirror.
3. Copy the address from the browser's address bar. It looks like `http://192.168.x.x:8123/glass_panes/player/index.html?display=hall_mirror`. That whole address, up to and including `display=hall_mirror`, is your `<player address>` below.
4. It has to be an address **the mirror** can reach, so it must not be `localhost`. If your browser shows a cloud or `https://` address, use your local `http://` address instead (the same address, with `http://`, your Home Assistant's IP, and port `8123`; the mirror can't look up `homeassistant.local`). Android 6 on the mirror does not trust many modern HTTPS certificates.

### 7b. Send it to the mirror

Run this as **one command**. Replace `<player address>` with what you copied, and `<token>` with the part of the login link from step 6 that comes after `#t=`:

```bash
adb shell "am start -n com.nimrod.mirrorkiosk/.MainActivity --es url '<player address>&kiosk=1&tokenkey=glass_panes_token' --es token '<token>'"
```

Both kinds of quotes are needed. The outer double quotes are for the Windows command line. The inner single quotes stop the mirror's shell from treating each `&` as "run in the background", which would cut the address short. Type them exactly as shown, and keep `&kiosk=1&tokenkey=glass_panes_token` on the end of the address.

**If the long command keeps failing,** send it as two shorter ones. The app stores each setting separately and changes only the ones you give it, so this has the same result:

```bash
adb shell "am start -n com.nimrod.mirrorkiosk/.MainActivity --es url '<player address>&kiosk=1&tokenkey=glass_panes_token'"
```

```bash
adb shell "am start -n com.nimrod.mirrorkiosk/.MainActivity --es token '<token>'"
```

What the parts mean:

- `url` is the Lemon Glass Panes player for **your** display. `kiosk=1` lets the page use the app for brightness and video. `tokenkey=glass_panes_token` is the name the player saves its login under (the default).
- `token` is the display's login. The app adds `#t=<token>` when it loads the page. The player saves it and removes it from the address. You only need to give it once.

The app declares itself a home screen so that Android starts it at boot and restarts it if it crashes. Android's stock launcher is a second home screen, so hide it, or the mirror stops on **Select a home app** (with no touch screen to answer it):

```bash
adb shell pm hide com.android.launcher3
```

It should answer `Package com.android.launcher3 new hidden state: true`. Hidden apps stay hidden after a restart, and the mirror has a single home screen from then on.

**If the mirror is showing Android's Settings or its home screen instead,** the app isn't running. Send the command above again, or press the home key from your computer:

```bash
adb shell input keyevent 3
```

If it still asks which home screen to use, run the `pm hide` line above, then the key command again. After this, the app starts automatically when the mirror is switched on (allow about two and a half minutes for Wi-Fi), so rebooting the mirror also restarts the app.

### 7c. What you should see

| What the mirror shows | What it means and what to do |
|---|---|
| The launch animation, then your pane | It works. |
| "Waiting for Wi-Fi or Home Assistant" | The mirror can't reach Home Assistant yet. After a cold power-up, the first Wi-Fi connection can take about two and a half minutes. If it never goes away, open `<HA address>` in a browser on another computer to check it is up, and check the mirror's Wi-Fi. |
| "Not set up yet" | Step 7 wasn't done, or the address was cut short (check the quotes). |
| A plain **white** screen | Open `http://<mirror address>:8099/status` and look at **`seconds_since_heartbeat`**. If it is **`-1`**, the page is not the working player: the address or display id is wrong (check it is lowercase and copied from **Open this mirror’s page in a tab**), the token is wrong or was replaced, or the mirror can't reach Home Assistant. Redo 7a and 7b. If it is a **small number** (a few seconds up to a minute), the player is running and the pane has nothing to draw: in Lemon Glass Panes, on the **Mirrors** tab, set the display to a pane with content (**House** or **Looping video**). |
| Android's Settings app or its home screen | The app isn't running. See the home-key command above. |

**If the picture is sideways**, the screen is still in landscape. Turn it upright (use `1` instead of `3` if it comes out upside down):

```bash
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 3
```

(The app also has its own rotation setting at `http://<mirror address>:8099/rotation/portrait`, but it is **unproven**: on a mirror whose Android rotation was already portrait it changed nothing. Use the `adb` commands above.)

## 8. Check that it works

Open this address in a browser on a computer on the same network:

```
http://<mirror address>:8099/status
```

**Expected:** JSON that includes:

- `"version"` matching the release you installed (for example `0.10.4`),
- `"page_ok": true` once the page has loaded,
- `"seconds_since_heartbeat"`: seconds since the player page last said "I'm alive". A **small number** means the player is running. **`-1`** means it never has (needs app 0.10.6 or newer), which with `page_ok: true` usually means a wrong address or display id,
- `"presence"` with the camera state, and `"memory"` with RAM measurements (every field is explained in [`mirror-app/README.md`](../../mirror-app/README.md)).

In the `presence` part, `"last_report": "no webhook set"` is expected until you do the optional presence step below.

If `page_ok` stays `false`, or the screen is white, see the table in step 7c and [Troubleshooting](#troubleshooting). You can reload the page any time with `http://<mirror address>:8099/reload`.

## 9. Try a looping video

The mirror plays video with Android's own player on top of the page. Check it once on your unit.

1. In Home Assistant, open **Lemon Glass Panes**, then **Panes**, and choose **Looping video**.
2. Press **Edit pane**, click the video in the preview, and in the panel on the right choose **Upload**. Pick a video from your computer or phone (MP4, MOV or WebM, up to 100 MB). Use a short, low-resolution clip for the first test.
3. Press **Save**.
4. On the mirror's chip in the top bar, set the mirror to **Looping video**.

**Expected:** the video fills the mirror and loops. Brightness goes to 100 while that pane shows.

If the screen stays black, open `http://<mirror address>:8099/status` and look at `video` and `memory` (`available_mb`, `low_memory`). Then try presence off (`/presence/off`), a smaller video, or a lower `vscans` setting (see below).

## Optional: protect the control port with a key

```bash
adb shell "am start -n com.nimrod.mirrorkiosk/.MainActivity --es key '<a-long-random-key>'"
```

After this, every call to port 8099 from **another device** needs `?key=<a-long-random-key>` on the end. The player running **on the mirror itself** doesn't need it, so brightness and video from the player keep working. If you give only some extras, the others stay as they were.

## Optional: send presence to Home Assistant

The mirror can tell Home Assistant "someone is there" (numbers only). It posts to a **webhook** that you create, so nothing about your house is built into the app.

1. In Home Assistant, create an automation whose trigger is **Webhook**, set to local-only. Note its webhook id.
2. Give the id to the mirror:
   ```bash
   adb shell "am start -n com.nimrod.mirrorkiosk/.MainActivity --es webhook '<webhook id>'"
   ```
3. The automation receives JSON like `{"present": true, "motion": 0.18, ...}`. Use `trigger.json.present`.

With no webhook set, nothing is sent. `http://<mirror address>:8099/presence` always shows the same numbers.

### Presence settings

These are remembered after restarts. Open the addresses in a browser, adding `&key=...` or `?key=...` if you set a key. The current values show up under `presence.settings` in `/status`.

| Address | What it does |
|---|---|
| `/presence/on`, `/presence/off` | Switch camera presence on or off |
| `/presence/tune?scans=120` | How many times a minute the camera picture is checked (1 to 240, default 120) |
| `/presence/tune?vscans=6` | The same, but while a video plays (default 12). Lower is lighter on the mirror |
| `/presence/tune?hold=30` | Seconds to keep saying "someone is there" after the last movement (5 to 600, default 30) |
| `/presence/tune?thr=10` | How big a change in light counts as movement (2 to 60, default 10; lower is more sensitive) |
| `/presence/tune?fps=0` | Camera frame rate: 0 means the slowest the camera offers (default), otherwise 1 to 30. Applies the next time the camera starts (`/presence/off`, then `/presence/on`) |
| `/presence/tune?report=60` | Seconds between "still here" messages to Home Assistant (10 to 3600, default 60) |
| `/presence/size?w=320` | Camera picture width (160 to 1920, default 320; bigger uses more memory and CPU) |

You can combine several: `/presence/tune?scans=30&vscans=6&hold=60`. You can also change these on the mirror's **Settings** page in the builder (see [Getting started](../getting-started.md#the-mirrors-settings-page)).

### What the camera does and does not do

- It looks for **changes in light**, not faces. It never recognises or identifies anyone.
- Each check shrinks the picture to a grid of 16 by 12 brightness values, compares it with the previous grid and discards both. No picture is saved or sent. Details: [The mirror's camera](../camera.md).
- A frosted or blurry cover over the lens does not stop presence, because it uses only rough light and shadow.
- Presence needs memory and CPU. The mirror is tightest on RAM while a video plays, so the app looks much less often then (`vscans`). You can also switch presence off with `/presence/off`.

## Undo it

- **Stop presence only:** open `http://<mirror address>:8099/presence/off`.
- **Stop the app for now:** `adb shell am force-stop com.nimrod.mirrorkiosk` (Android starts it again if it is the home screen).
- **Remove the app:** `adb uninstall com.nimrod.mirrorkiosk`. This erases its settings. The mirror goes back to whatever home screen the Android build has.
- **Revoke the display's login:** in Lemon Glass Panes, on the mirror's page, under **Connection** > **Fine-tune**, press **Revoke**.

## Troubleshooting

| What you see | What to try |
|---|---|
| `adb` is "not recognized" (Windows) | Your terminal isn't in the platform-tools folder. Open that folder in File Explorer, click its address bar, type `cmd` and press Enter. In PowerShell you can also run `.\adb` from that folder |
| "hostname contains invalid characters", or a command complains about `<` or `>` | A placeholder still has its angle brackets. Replace the whole `<...>`, brackets included |
| `adb devices` shows nothing | Try a different cable (many are charge-only) or USB port. On Windows, check Device Manager for the mirror |
| `adb` worked, and now shows nothing | Try a different USB port on the computer, then `adb kill-server` and `adb devices` |
| The screen is plain white | See the table in [step 7c](#7c-what-you-should-see): check `seconds_since_heartbeat` in `/status` |
| The player says it can't find the display, or the page is blank in a browser | The display id has a capital letter or a typo. Copy the address from **Open this display's player** in Lemon Glass Panes instead of typing it |
| The mirror shows Android's Settings or its home screen | The app isn't running: run `adb shell pm hide com.android.launcher3`, then step 7 again or `adb shell input keyevent 3` |
| `unauthorized` | Accept **Allow USB debugging?** on the mirror's screen with `scrcpy --otg` ([how](adb-commands.md#approving-allow-usb-debugging-with-no-touch-screen)), or redo the project key step in part 1 |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | See step 4 (a different signing key; uninstalling erases the settings) |
| The screen says "Not set up yet" | Step 7 was not done, or the address was cut short (the quoting in step 7 matters) |
| The screen stays on "Waiting for Wi-Fi or Home Assistant" | Open `<HA address>` in a browser on a computer to check it is up. Check the mirror's Wi-Fi. After a cold power-up, wait a few minutes |
| `page_ok` is `false` but the screen shows the pane | Reload with `/reload`. If it stays, report it with the `/status` output |
| Nothing at `http://<mirror address>:8099/status` | Wrong address, mirror asleep, or the app isn't running: start it again with the command in step 7 |
| Brightness or video stop working after setting a key | Calls from the mirror itself need no key. Check that you did not add the key to the player's address |
| Presence never turns on | Check `/presence`: `state` should be `running`. `no camera` means Android sees no camera, and `error:` shows the reason. Redo step 5 |
| The mirror is slow while a video plays | Check `/status` under `memory` (`available_mb`, `low_memory`). Try `/presence/off`, a smaller video, or a lower `vscans` |

If something here is wrong or missing for your mirror, open an issue and include the output of `/status`. Read it before you post. When a report fails, the presence `last_report` line can contain your Home Assistant's address, so remove anything you don't want public.

Every command used in these guides is explained in the [command glossary](adb-commands.md), and the control server's calls are in the [mirror app API](api.md).
