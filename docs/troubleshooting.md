# Troubleshooting and FAQ

For problems with the mirror itself (adb, the launch screen, presence), see the table at the end of [mirror-app/install-app-lululemon-studio.md](mirror-app/install-app-lululemon-studio.md).

## Quick fixes

- [Installing and the builder](#installing-and-the-builder)
- [Widgets and panes](#widgets-and-panes)
- [The mirror's screen, pairing and logins](#the-mirrors-screen-pairing-and-logins)
- [Network](#network)
- [Flashing, adb and fastboot](#flashing-adb-and-fastboot)
- [Voice and sound](#voice-and-sound)
- [Videos, cameras and swipes](#videos-cameras-and-swipes)

### Installing and the builder

| What you see | What to try |
|---|---|
| **Lemon Glass Panes** doesn't show up when you search HACS or the Marketplace | It isn't in the default list yet, so add it by its link first. Home Assistant 2026.11 or newer: **Settings > Marketplace > Add from link**, paste `https://github.com/git-nimrod/glass-panes`. Home Assistant 2026.10: HACS > three-dot menu > **Custom repositories**, paste the same link, type **Integration**. Then search again. Full steps: [Getting started, step 1](getting-started.md#1-install). |
| No **Lemon Glass Panes** in the sidebar | Add the integration first (**Settings > Devices & services > Add integration**). The sidebar item is for administrators only, so check you're signed in as one. Then reload the browser page. |
| The builder is blank | Hard-reload the page (Ctrl+F5). Open the browser console (F12) and, if you see a red error, include it in an issue. Also check the Home Assistant log for `glass_panes`. |
| The builder looks like an old version after an update | If the release notes say Python changed, restart Home Assistant. Then hard-reload once. |

### Widgets and panes

| What you see | What to try |
|---|---|
| A widget says "No entity" or shows an empty state | Nothing is bound to it yet. Edit the pane and pick one of your own entities. Shipped panes never contain entity ids. |
| The sports widget is empty | Sports shows only live games, games that just finished, today's game, or games in the next 7 days. The widget shows a short note with the reason. Turn on **Preview with sample data** to see a filled widget. |
| The slideshow says "Folder not found" or "No photos in this folder" | The folder is written relative to a Home Assistant media folder (for example `photos/family` for `/media/photos/family`; `local/photos/family` means the same). Network storage you added in Home Assistant (Settings, System, Storage) appears under `/media`. Only JPEG, PNG and WebP files directly inside the folder are used (not sub-folders), and file names starting with a dot are skipped. |
| The first photos take a moment to appear | Each photo is shrunk once the first time it is needed, then kept in a cache (`glass_panes/cache` in your Home Assistant config folder, trimmed to 300 MB). A big folder of large originals needs a minute to warm up. |
| A camera or photo shows "Idle", "On" or a time instead of the picture | Bind the entity that holds the picture: a `camera.*` or `image.*` entity. Integrations such as Immich add several entities to one device (a slideshow switch, a "next image" button and an image entity); only the image entity has the photo. Picking it in the builder suggests the Image widget; a value widget bound to it also shows the picture. |
| An image or camera entity shows nothing | The entity must be an `image` or `camera` entity that gives a picture right now. The picture is asked for again every few seconds (camera) or when the entity changes (image). Check the entity in Home Assistant's own picture card first. |
| A picture or video won't upload | Pictures can be up to 25 MB, videos up to 100 MB, and SVG isn't allowed. You also need to be an administrator. |
| The video is black on a mirror | Shipped panes include no video, so upload one first. Then look at `/status` on the mirror. |
| The clock on the mirror is an hour off | Clocks use Home Assistant's time zone (**Settings > System > General**), not the mirror's. Check that first. A mirror can also have its own time zone, on its page under **Connection**, and a clock widget can show another place's time with its **Time zone** option. |
| The display shows the wrong pane | The display's `select` entity decides what it shows, and an automation may be setting it. Check that automation's traces. |
| You can't delete a pane | A display is showing it. Switch the display to another pane first. |
| An agent's save is refused | The error lists the reasons: off the canvas, duplicate widget ids, wrong option types and so on. Call `glass_panes.get_schema` to see the rules. |
| An MCP client connects but can't load the tools (`object has no attribute 'requires_admin'`) | Home Assistant 2026.11 and newer need Lemon Glass Panes 1.2.0 or newer. Update in HACS and restart Home Assistant. The tools need an administrator's login. |
| Text is cut off at the edge of a mirror | The mirror's frame can hide the outer 40 px. **Mirror view** marks this safe zone; keep content inside it. |
| A dashboard on a pane is blank on the mirror | The mirror's own login can't open admin-only dashboards. See [Show a Home Assistant dashboard on the mirror](dashboards.md). If only one card stays blank while others in the view draw, and the pane also has maps, radar or news, the mirror is likely short of memory: move the dashboard to a pane of its own (see [Signs the mirror is short of memory](performance.md#signs-the-mirror-is-short-of-memory)). |
| Widgets on the mirror gently rock or wiggle | The **Weather particles** widget's **Sway** option rocks the other widgets on the pane a little when the wind is 13 mph (21 km/h) or more. To stop it, edit the pane, select the Weather particles widget and switch off **Sway** under its options. It also stops with the **Still** update style and with reduced motion. With no Weather particles widget on the pane, it's something else, so open an issue. |
| The page on the mirror goes blank and comes back, or panes switch slowly | The mirror may be short of memory. See [Keep the mirror running smoothly](performance.md). |
| A "Show when" widget never appears | An entity condition needs an entity (**Choose entity...**). Until you pick one, the widget stays off. A "Someone is at the mirror" condition is off in the builder preview; use the eye button to see the widget. |

### The mirror's screen, pairing and logins

| What you see | What to try |
|---|---|
| A Gen 1 mirror's screen lights straight back up after the Screen switch turns it off | Update the Mirror app to 1.4.1 ([#63](https://github.com/git-nimrod/glass-panes/issues/63)). On older apps, or if it still happens, set **Settings > Security > Screen lock** to **None** on the mirror: Android's Swipe lock screen is what turns it back on. |
| A Gen 1 mirror's clock says 1970 after a restart (calendar shows an empty week) | Mirror app 1.4.0 and newer draw Home Assistant's time on the pane by themselves; the **Clock behind Home Assistant** sensor (app 1.4.1) shows by how much the mirror's own clock is off. It also happens on a network with no internet, where Android can't get the time. |
| Team logos are plain coloured circles with letters on a Gen 1 mirror, often after its power was cut, and **Show log…** says `Certificate not valid until` | The mirror has no clock battery, so it starts in 1970 and refuses every secure web address. Update the Mirror app to 1.4.2. |
| The mirror's page looks stuck, or still shows something old | Press **Reload page** on the mirror's device in Home Assistant (under **Configuration**), or under **Diagnostics** on the mirror's page in the builder. The mirror loads its page again and comes back on the pane it was showing. A saved pane reaches the mirror without this, so if you need it often, look at **Show log…** in the same place and open an issue. |
| The mirror shows a plain white screen | Open `http://<mirror address>:8099/status` and read `seconds_since_heartbeat`. `-1` means the address or display id is wrong (the id is **lowercase**; copy it with **Open this mirror’s page in a tab**). A small number means the player runs and the pane has nothing to draw: on the **Mirrors** tab, set the mirror to the **House** or **Looping video** pane. Full table: [step 7c of the app guide](mirror-app/install-app-lululemon-studio.md#7c-what-you-should-see). |
| The pairing screen shows the six-digit code but no address | The mirror wasn't on Wi-Fi yet when it drew that screen (common right after an install). No restart needed, the code is fine. Take the address from the end of the installer window ("the mirror is on Wi-Fi at …"), or find the mirror in your router's device list or with an IP scanner, where it shows up as `android-` followed by its serial number, or just the serial number. Then **Add mirror > Pair with a code**. If the installer said the mirror never joined Wi-Fi, fix that first. |
| The mirror stays on the lemon tree logo and says **Can't reach Home Assistant at …** (mirror app 1.3.1 or newer, Linux kiosk 0.1.5), often after a router or Home Assistant restart | Home Assistant's address changed, and the mirror still tries the one it was paired with. Home Assistant sends the mirror its new address by itself once the page has failed for 2 minutes (mirror app 1.3.2 or newer), and the mirror moves only after loading the page from it worked. If that doesn't happen (Home Assistant has an old address typed under **Settings > System > Network**, or runs in Docker without host networking), open the mirror's page in the builder, then **Connection > Pair again… > Show a code on the mirror**, and pair with Home Assistant's address under **Advanced**. To stop it happening again, give Home Assistant a fixed address (a DHCP reservation in your router). |
| The mirror stays on the lemon tree logo (it may say **Loading the page … taking longer than usual**), the loading bar stops at about three quarters and the page never shows, and Home Assistant says **Page not loaded**, although pairing, presence and the mirror's switches work. People often first notice it right after updating the mirror app | Those parts are Home Assistant reaching the mirror. The page is the other way round: the mirror has to reach Home Assistant at the address it was given when you paired, and it can't. In the builder, open the mirror's **Settings > Diagnostics > Show log…** and look for `native` lines saying `reconnecting`. The usual causes: the address uses `homeassistant.local` (the Android mirror can't look up `.local` names), it starts with `https` (older mirror apps can't use it), or the log says `Unable to resolve host` with a dot after the IP (`"192.168.x.x."`: a stray dot typed after the address turns the IP into a name Android can't find). To fix it, make the mirror show a code again with `adb shell "am start -n com.nimrod.mirrorkiosk/.MainActivity --es pair 1"`, then use **Connection > Pair again…** on its page and type Home Assistant's IP under **Advanced**, like `http://192.168.x.x:8123`, with nothing after the port. Restart the mirror if the page doesn't come up within a minute. With https, updating the mirror app to 1.2.2 or newer (its **Mirror app** update in Home Assistant) also works for a Let's Encrypt certificate. |
| After a power cut the mirror stays on **Waiting for Wi-Fi or Home Assistant…** although the pane is running behind it | Update the mirror app to 0.12.0 or newer ([update guide](mirror-app/update-app.md)). Older apps could mistake the first good page load after a slow Wi-Fi start for the error page and leave the loading screen up. `/status` shows it: `page_ok` is `false` while `seconds_since_heartbeat` stays small. Starting up still waits for Wi-Fi, which can take one to two and a half minutes after power-on. |
| The sign-in link says "unauthorized" | The login was revoked or replaced. Deleting the integration revokes every login too. Pair the display again, or press **Make a sign-in link…** again. A display login works only from your home network. |
| An old mirror is still listed after setting a mirror up again | In the builder: the gear on the old mirror's chip, then **Connection > Fine-tune > Remove this mirror**. From 1.2.2, **⋮ > Delete** on the old mirror's device page in Home Assistant does the same. **Disable** only hides the device and keeps the mirror in the builder. Panes are kept either way. Next time, use **Pair again…** instead of **Add mirror**: [Remove an old or doubled-up mirror](getting-started.md#remove-an-old-or-doubled-up-mirror). |
| A Mirror 1.1 lost its Home Assistant (wiped or reinstalled) and never shows a pairing code | It is still paired to the old one, so it keeps opening that page. Over SSH on the mirror: `sudo glass-panes set pairing on`, then `sudo systemctl restart gp-agent gp-kiosk`, then **Add mirror > Pair with a code**. Before kiosk 0.1.4 the screen keeps the old page: read the code on the mirror with `curl -s http://127.0.0.1:8099/setup/state` instead. |

### Network

| What you see | What to try |
|---|---|
| A Lululemon Studio mirror on a network with no internet (an IoT network or VLAN) keeps dropping Wi-Fi | Android 6 marks a network that can't reach the internet as bad and won't rejoin it by itself after a drop. Turn that check off over adb: `adb shell settings put global captive_portal_detection_enabled 0`, then `adb reboot`, then forget and rejoin the network. If you run a time server at home (the chrony add-on in Home Assistant is one), the mirror can get its clock from it: `adb shell settings put global ntp_server <its address>`. Home Assistant must still reach the mirror on port 8099 and the mirror Home Assistant on its port (8123 by default). |
| An Android mirror on Ethernet drops off the network | The Ethernet jack and the micro-USB port share one controller, so the wired connection goes away while a USB cable is plugged in. Unplug the USB cable once the mirror is set up. Wi-Fi is not affected. |
| A Mirror 1.1's Wi-Fi is spotty, or Bluetooth devices drop, while Bluetooth is busy | Its Wi-Fi and Bluetooth share one radio, and on 2.4 GHz they get in each other's way (SSH can hang during a Bluetooth scan). Put the mirror on a 5 GHz network. |
| A mirror dropped off Wi-Fi after a router restart or upgrade and stays off until it is unplugged | Mirror app 1.4.0 and Linux kiosk 0.1.7 get back on by themselves: after 2 minutes off the network they ask for the Wi-Fi again, then switch Wi-Fi off and on every 5 minutes. `/status` shows it under `network_watch`. On a Mirror 1.1 installed over SSH, run the installer once more to get it (it is a separate service, `gp-netwatch`). A Mirror 1.1 can also restart itself after a set time off the network: see [What the Linux kiosk can do](mirror-linux/what-it-can-do.md#staying-on-the-network). |
| An Android mirror starts with Wi-Fi off and stays on **Waiting for Wi-Fi** | The mirror app from 1.4.4 switches Wi-Fi on by itself: about a minute after it starts when Wi-Fi was switched off, about 3.5 minutes when Wi-Fi failed to start. On an older app, plug in USB and run `adb shell svc wifi disable`, then `adb shell svc wifi enable`. |

### Flashing, adb and fastboot

| What you see | What to try |
|---|---|
| A mirror command says "hostname contains invalid characters", or complains about `<` | A placeholder still has its angle brackets. Replace the whole `<...>`, including the brackets. |
| `adb` or `fastboot` shows no device | Check the cable first: many micro-USB cables only charge and carry no data. Then try another USB port, then the driver ([Part 1, step 2](mirror-app/install-android-lululemon-studio.md#2-get-windows-to-see-fastboot)). |
| `adb devices` says `unauthorized` on a mirror you flashed by hand with the project key | Your `adb` isn't reading the key you put in `~/.android` (common with Homebrew or Flatpak `adb` on Linux). Point it at the key when the server starts: `adb kill-server`, then `ADB_VENDOR_KEYS="$HOME/Downloads/adbkey" adb start-server` (your path to `adbkey`), then `adb devices -l`. Mirrors set up with the installer trust your computer's own key instead. |
| Device Manager shows **QHUSB_BULK** (`VID_05C6&PID_9008`) | That's the chip's emergency download mode (EDL), not fastboot or adb. No ADB or fastboot driver works with it, so don't force one (if you did: right-click it, **Uninstall device**, tick **Delete the driver**). Cut the power and switch on holding **only VOL-**. Fastboot is `VID_18D1&PID_D00D`. See the [install guide](mirror-app/install-android-lululemon-studio.md#if-something-goes-wrong). |
| A freshly flashed mirror stops on **Select a home app** | The image still has Android's stock launcher (up to `lemonglass-panes-2ao-v1.0.1226`). Run `adb shell pm hide com.android.launcher3`; if the mirror never shows up on USB, flash an image newer than `lemonglass-panes-2ao-v1.0.1226`, which doesn't have it. Kiln (the Glassworks web installer) installs `v1.0.1226` as of December 2026, so after a Kiln install also update the app from Home Assistant once the mirror is paired ([Update the Mirror app](mirror-app/update-app.md)). |
| A freshly flashed Lululemon Studio mirror never gets past the start-up animation, although `adb devices` lists it, and `adb shell getprop init.svc.surfaceflinger` says `restarting` | Parts of system may still hold old data from before the flash, which breaks 64-bit programs (the screen, the app runtime) while 32-bit ones such as adb keep working. It was seen once ([#38](https://github.com/git-nimrod/glass-panes/issues/38)); flashing `system` again fixed it. One known way to get it: a homemade sparse `system` from a converter that marks all-zero blocks "don't care" (for example shihanqu's `raw2sparse.py`), so those blocks are skipped instead of zeroed. Flash the released `system.img`. The installer checks system after flashing and offers to write it again if files came out wrong. To check by hand, compare `adb pull /system/lib64/libEGL.so` with the same file in the release's `system.img`. |
| You want to flash a newer image but don't want to open the mirror again | Once a Lemon Glass Panes image is on it, plug in the USB cable and run `adb reboot bootloader`. After about 10 seconds `fastboot devices` lists it, and the installer can run. The **VOL-** button is only needed the first time, or if the mirror won't start Android. |
| `adb devices` says `unauthorized` on a mirror that still runs Lululemon's software, and no **Allow USB debugging?** prompt ever appears | Expected on stock software 1.20.0 and newer: the stock system never shows that prompt. You don't need adb on stock to install Lemon Glass Panes: the installer works in fastboot (**VOL-** held at power-on). Details on stock versions: [lemon.glass firmware notes](https://lemon.glass/docs/mirror/firmware/). |
| A Lululemon Studio mirror stays in fastboot after something was written to its `boot` partition | There's no known fix. The bootloader only starts Lululemon's own signed `boot`, fastboot can't read one back, and nobody has a stock copy to write back. Don't flash anything else on top. The Lemon Glass Panes installer only ever writes `system` and `userdata`; never run `fastboot flash boot` yourself. |

### Voice and sound

| What you see | What to try |
|---|---|
| Voice says `waiting_for_key`, or Home Assistant gives an encryption key error | See [Voice assistant, wake word and Bluetooth proxy](voice-and-bluetooth.md#troubleshooting): every `voice_state` value, the **Forget ESPHome key** button and the **ESPHome lock** switch. |
| The wake word works and the mirror shows it's listening, but Assist never hears the command (it ends after 15 seconds with no text) | Home Assistant 2026.12 needs Mirror app 1.2.1 or newer on a Lululemon Studio mirror. Update the integration in HACS, then the app from the mirror's **Mirror app** update. |
| "Switch this mirror's Voice on first" | The mirror's **Voice** switch is off. Switch it on, then **Wake word**. |
| A 2AO mirror sounds thin, with no bass | Update the Mirror app to 1.4.5 or newer. |
| A 2AO mirror has no sound since Mirror app 1.4.5 | Over ADB, run `adb shell "am start -n com.nimrod.mirrorkiosk/.MainActivity --es speaker_bass '0'"`, then tell us in [an issue](https://github.com/git-nimrod/glass-panes/issues/new/choose). |
| The mirror's speaker won't play | Open the Speaker entity's **Attributes**: `error` says why. See [Play music through the mirror](mirror-app/audio.md). |

### Videos, cameras and swipes

| What you see | What to try |
|---|---|
| A video or picture won't show on the mirror's Screen | See the error messages in [Show videos and pictures on the mirror](screen-player.md#troubleshooting). |
| A camera widget says **Camera off**, **Offline** or **Not available** | See [Live cameras on a pane](cameras.md#what-the-small-card-says). |
| Swipes don't change the pane, or change it by themselves | On a Mirror 1.1, or with a Mirror app older than 1.1.0, **Presence detection** must be on. Then see [Swipe between panes](swipes.md#troubleshooting). |

## FAQ

### Is my data sent anywhere?
Lemon Glass Panes stores everything in your Home Assistant and sends nothing about your house to anyone else. The full picture is in [Privacy](privacy.md). A mirror's camera presence sends a few numbers to Home Assistant and never pictures. Some widgets download public data from outside services when a pane uses them: for example the live radar map (NOAA radar and a street map), the moon photo (NASA) and news feeds (the feed's own site).

### Why admins only?
The builder changes what screens show and creates logins. Displays themselves use a limited login instead.

### Which languages?
English only.

### Can I limit a display to certain entities?
Not with Home Assistant today: it can't restrict a user to certain entities. A display's login is read-only, though: it can read, not
control anything (a login made before 1.0 is an ordinary user until you press **Replace** or pair again).

### How do I go back to an older version?
- **The integration:** open Lemon Glass Panes in the Marketplace (**Settings > Marketplace**) > the three dots > **Install another version**, pick the version, then restart Home Assistant. On Home Assistant 2026.10: HACS > Lemon Glass Panes > the three dots > **Redownload**.
  Take a Home Assistant backup first if you go back to a version before 1.0.
- **The mirror app:** run the action `glass_panes.rollback_mirror_app` with the mirror's display id (**Developer tools > Actions** in the
  sidebar). It goes back to the last version that ran well. The app also does this by itself if a new version keeps failing to start.

### Do I need Home Assistant?
Yes. Lemon Glass Panes is a Home Assistant integration: the panes are built and stored there, and the mirror shows what Home Assistant tells it.

### Which mirrors does it run on?
Both Lululemon Studio mirrors: the original (FCC ID `2AOSD-RLSYM1R0` on the back label, called 2AO or Gen 1) with an Android image, and the Mirror 1.1 (`VPYLBEE5HY1MW`, called VPY or Gen 2) with a Linux kiosk. The two boards share nothing, so follow the guide for yours. Board revisions and stock versions people have tried are in [Which mirrors work](compatibility.md#which-mirrors-work). Any other screen can show a pane in a browser ([Player](player.md)).

### Which mirror should I buy?
Either works. The original (2AO) is less work to set up but older and slower; the Mirror 1.1 is much faster but needs its case opened and more steps. The FCC ID on the back label tells them apart. Buying tips: [lemon.glass](https://lemon.glass/docs/mirror/buying-used/).

### Can a pane be landscape?
Yes, from Lemon Glass Panes 1.3.0. A pane is tall (1080 x 1920) or wide (1920 x 1080, for a mirror hung on its side); pick it with **Shape** in the builder.

### Can I install other Android apps?
On a 2AO, yes, with `adb install`. The Lemon Glass Panes app is the mirror's home screen, so another app has to be opened over adb or by an intent.

### Do I have to open the mirror?
Once. A 2AO needs its **VOL-** button the first time; later images go on with `adb reboot bootloader`. A Mirror 1.1 needs its case open to reach the board ([its install guide](mirror-linux/install.md)).

### How do I find the mirror's address?
The installer prints it at the end; otherwise your router's device list (a 2AO shows up as `android-` and its serial number) or an IP scanner. Give the mirror Home Assistant's IP, like `http://192.168.x.x:8123`, not `homeassistant.local`.

### Can it play videos and music?
Yes. Panes can have video widgets, the mirror's **Screen** can play a video or picture from Home Assistant ([Screen player](screen-player.md)), and the mirror's speaker is a media player that Music Assistant can play to ([Play music through the mirror](mirror-app/audio.md)).

### Can I go back to Lululemon's software?
Yes. A Mirror 1.1 goes back by restoring the backup its flasher makes ([how](mirror-linux/install.md#going-back-to-stock-android)); that restore is untested end to end, and help is given on the Discord as needed. The original Mirror goes back by messaging the maintainer privately on the [lemon.glass Discord](https://lemon.glass/discord): ask before trying anything. An original Mirror whose `boot` partition was written currently has no fix. See [going back to stock](https://lemon.glass/docs/mirror/back-to-stock/).

### Where do I report bugs or ask questions?
On [GitHub Issues](https://github.com/git-nimrod/glass-panes/issues/new/choose) (the **Report an issue** button in the builder's top bar opens it). Do not paste tokens or webhook addresses. For questions, there is also the [lemon.glass Discord](https://lemon.glass/discord), where Lenny, the help bot, answers from these docs (mention @Lenny or use `/ask` in the help channel) and tags a maintainer when it gets stuck. Questions about the mirror itself (its boards, firmware, or going back to stock) are answered in the [lemon.glass FAQ](https://lemon.glass/docs/mirror/faq/).
