# Troubleshooting and FAQ

For problems with the mirror itself (adb, the launch screen, presence), see the table at the end of [mirror-app/install-app-lululemon-studio.md](mirror-app/install-app-lululemon-studio.md).

## Quick fixes

| What you see | What to try |
|---|---|
| No **Lemon Glass Panes** in the sidebar | Add the integration first (**Settings > Devices & services > Add integration**). The sidebar item is for administrators only, so check you're signed in as one. Then reload the browser page. |
| The builder is blank | Hard-reload the page (Ctrl+F5). Open the browser console (F12) and, if you see a red error, include it in an issue. Also check the Home Assistant log for `glass_panes`. |
| The builder looks like an old version after an update | If the release notes say Python changed, restart Home Assistant. Then hard-reload once. |
| A widget says "No entity" or shows an empty state | Nothing is bound to it yet. Edit the pane and pick one of your own entities. Shipped panes never contain entity ids. |
| The sports widget is empty | Sports shows only live games, games that just finished, today's game, or games in the next 7 days. The widget shows a short note with the reason. Turn on **Preview with sample data** to see a filled widget. |
| The slideshow says "Folder not found" or "No photos in this folder" | The folder is written relative to a Home Assistant media folder (for example `photos/family` for `/media/photos/family`; `local/photos/family` means the same). Network storage you added in Home Assistant (Settings, System, Storage) appears under `/media`. Only JPEG, PNG and WebP files directly inside the folder are used (not sub-folders), and file names starting with a dot are skipped. |
| The first photos take a moment to appear | Each photo is shrunk once the first time it is needed, then kept in a cache (`glass_panes/cache` in your Home Assistant config folder, trimmed to 300 MB). A big folder of large originals needs a minute to warm up. |
| A camera or photo shows "Idle", "On" or a time instead of the picture | Bind the entity that holds the picture: a `camera.*` or `image.*` entity. Integrations such as Immich add several entities to one device (a slideshow switch, a "next image" button and an image entity); only the image entity has the photo. Picking it in the builder suggests the Image widget; a value widget bound to it also shows the picture. |
| An image or camera entity shows nothing | The entity must be an `image` or `camera` entity that gives a picture right now. The picture is asked for again every few seconds (camera) or when the entity changes (image). Check the entity in Home Assistant's own picture card first. |
| A picture or video won't upload | Pictures can be up to 25 MB, videos up to 100 MB, and SVG isn't allowed. You also need to be an administrator. |
| The video is black on a mirror | Shipped panes include no video, so upload one first. Then look at `/status` on the mirror. |
| The mirror shows a plain white screen | Open `http://<mirror address>:8099/status` and read `seconds_since_heartbeat`. `-1` means the address or display id is wrong (the id is **lowercase**; copy it with **Open this display's player**). A small number means the player runs and the pane has nothing to draw: on the **Mirrors** tab, set the mirror to the **House** or **Looping video** pane. Full table: [step 7c of the app guide](mirror-app/install-app-lululemon-studio.md#7c-what-you-should-see). |
| After a power cut the mirror stays on **Waiting for Wi-Fi or Home Assistant…** although the pane is running behind it | Update the mirror app to 0.12.0 or newer ([update guide](mirror-app/update-app.md)). Older apps could mistake the first good page load after a slow Wi-Fi start for the error page and leave the loading screen up. `/status` shows it: `page_ok` is `false` while `seconds_since_heartbeat` stays small. Starting up still waits for Wi-Fi, which can take one to two and a half minutes after power-on. |
| A mirror command says "hostname contains invalid characters", or complains about `<` | A placeholder still has its angle brackets. Replace the whole `<...>`, including the brackets. |
| `adb` or `fastboot` shows no device | Check the cable first: many micro-USB cables only charge and carry no data. Then try another USB port, then the driver ([Part 1, step 2](mirror-app/install-android-lululemon-studio.md#2-get-windows-to-see-fastboot)). |
| Device Manager shows **QHUSB_BULK** (`VID_05C6&PID_9008`) | That's the chip's emergency download mode (EDL), not fastboot or adb. No ADB or fastboot driver works with it, so don't force one (if you did: right-click it, **Uninstall device**, tick **Delete the driver**). Cut the power and switch on holding **only VOL-**. Fastboot is `VID_18D1&PID_D00D`. See the [install guide](mirror-app/install-android-lululemon-studio.md#if-something-goes-wrong). |
| A freshly flashed mirror stops on **Select a home app** | The image still has Android's stock launcher (up to `lemonglass-panes-2ao-v1.0.1226`). Run `adb shell pm hide com.android.launcher3`; if the mirror never shows up on USB, flash an image newer than `lemonglass-panes-2ao-v1.0.1226`, which doesn't have it. |
| The sign-in link says "unauthorized" | The login was revoked or replaced. Deleting the integration revokes every login too. Pair the display again, or press **Set up a sign-in link…** again. A display login works only from your home network. |
| An old mirror is still listed after setting a mirror up again | In the builder: the gear on the old mirror's chip, then **Connection > Fine-tune > Remove this mirror**. From 1.2.2, **⋮ > Delete** on the old mirror's device page in Home Assistant does the same. **Disable** only hides the device and keeps the mirror in the builder. Panes are kept either way. Next time, use **Pair again…** instead of **Add mirror**: [Remove an old or doubled-up mirror](getting-started.md#remove-an-old-or-doubled-up-mirror). |
| The display shows the wrong pane | The display's `select` entity decides what it shows, and an automation may be setting it. Check that automation's traces. |
| You can't delete a pane | A display is showing it. Switch the display to another pane first. |
| An agent's save is refused | The error lists the reasons: off the canvas, duplicate widget ids, wrong option types and so on. Call `glass_panes.get_schema` to see the rules. |
| Text is cut off at the edge of a mirror | The mirror's frame can hide the outer 40 px. **Mirror view** marks this safe zone; keep content inside it. |
| Voice says `waiting_for_key`, or Home Assistant gives an encryption key error | See [Voice assistant, wake word and Bluetooth proxy](voice-and-bluetooth.md#troubleshooting): every `voice_state` value, the **Forget ESPHome key** button and the **ESPHome lock** switch. |
| "Switch this mirror's Voice on first" | The mirror's **Voice** switch is off. Switch it on, then **Wake word**. |
| The mirror's speaker won't play | Open the Speaker entity's **Attributes**: `error` says why. See [Play music through the mirror](mirror-app/audio.md). |
| A video or picture won't show on the mirror's Screen | See the error messages in [Show videos and pictures on the mirror](screen-player.md#troubleshooting). |
| A camera widget says **Camera off**, **Offline** or **Not available** | See [Live cameras on a pane](cameras.md#what-the-small-card-says). |
| Swipes don't change the pane, or change it by themselves | Presence detection must be on. Then see [Swipe between panes](swipes.md#troubleshooting). |
| A dashboard on a pane is blank on the mirror | The mirror's own login can't open admin-only dashboards. See [Show a Home Assistant dashboard on the mirror](dashboards.md). If only one card stays blank while others in the view draw, and the pane also has maps, radar or news, the mirror is likely short of memory: move the dashboard to a pane of its own (see [Signs the mirror is short of memory](performance.md#signs-the-mirror-is-short-of-memory)). |
| The page on the mirror goes blank and comes back, or panes switch slowly | The mirror may be short of memory. See [Keep the mirror running smoothly](performance.md). |
| A "Show when" widget never appears | An entity condition needs an entity (**Choose entity...**). Until you pick one, the widget stays off. A "Someone is at the mirror" condition is off in the builder preview; use the eye button to see the widget. |

## FAQ

**Is my data sent anywhere?**
Lemon Glass Panes stores everything in your Home Assistant and sends nothing about your house to anyone else. The full picture is in [Privacy](privacy.md). A mirror's camera presence sends a few numbers to Home Assistant and never pictures. Some widgets download public data from outside services when a pane uses them: for example the live radar map (NOAA radar and a street map), the moon photo (NASA) and news feeds (the feed's own site).

**Why admins only?**
The builder changes what screens show and creates logins. Displays themselves use a limited login instead.

**Which languages?**
English only.

**Can I limit a display to certain entities?**
Not with Home Assistant today: it can't restrict a user to certain entities. A display's login is read-only, though: it can read, not
control anything (a login made before 1.0 is an ordinary user until you press **Replace** or pair again).

**How do I go back to an older version?**
- **The integration:** HACS > Lemon Glass Panes > the three dots > **Redownload**, pick the version, **Download**, then restart Home Assistant.
  Take a Home Assistant backup first if you go back to a version before 1.0.
- **The mirror app:** run the action `glass_panes.rollback_mirror_app` with the mirror's display id (**Developer tools > Actions** in the
  sidebar). It goes back to the last version that ran well. The app also does this by itself if a new version keeps failing to start.

**Where do I report bugs or ask questions?**
On [GitHub Issues](https://github.com/git-nimrod/glass-panes/issues/new/choose) (the **Report an issue** button in the builder's top bar opens it). Do not paste tokens or webhook addresses. For questions, there is also the [lemon.glass Discord](https://discord.gg/ueUDvpYGU). Questions about the mirror itself (its boards, firmware, or going back to stock) are answered in the [lemon.glass FAQ](https://lemon.glass/guides/#doc/mirror/faq).
