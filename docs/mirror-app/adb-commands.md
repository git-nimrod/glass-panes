# `adb`, `fastboot` and `scrcpy` command glossary

Run them all in **PowerShell**, on the computer plugged into the mirror's micro-USB port. Words in `<angle brackets>` are placeholders for your own values.

**Where the tools come from:** `adb` and `fastboot` are part of Google's *Platform-Tools*, which Android Studio's SDK Manager installs. `scrcpy` is a separate free tool (`winget install Genymobile.scrcpy`). To avoid typing the folder each time, add it to the path for the current window:

```powershell
$env:Path += ";$env:LOCALAPPDATA\Android\Sdk\platform-tools"
```

**Risk key:** ✅ changes nothing · ⚠️ changes the mirror, but is easy to undo · ⛔ erases something or cannot be undone.

## Connecting

| Command | What it does | Risk |
|---|---|---|
| `adb devices -l` | Lists connected devices. The mirror should say **`device`**. `unauthorized` means the mirror does not trust your computer's key (on a mirror flashed by the installer, use the computer that ran it; flashed by hand, see [Install by hand](install-android-lululemon-studio.md#install-by-hand)). An empty list means there is no connection. Try another cable or port, or wait, because it takes about 3 to 5 minutes after boot | ✅ |
| `adb kill-server` | Stops the background `adb` helper so the next command starts a fresh one. You need this after you swap the key in `%USERPROFILE%\.android\`, because an old helper keeps using the old key | ✅ |
| `scrcpy` (or `scrcpy -w`) | Shows the mirror's screen in a window on your computer, and lets you click it with the mouse (the mirror's own touch screen does not work). `-w` keeps the mirror awake. It needs adb to say `device` first; for **"Allow USB debugging?"** see [the next section](#approving-allow-usb-debugging-with-no-touch-screen) | ✅ |
| `scrcpy --otg --keyboard=aoa --mouse=disabled` | Makes your computer's keyboard act as a USB keyboard on the mirror, without adb, so you can answer **"Allow USB debugging?"** with Tab, Space and Enter. Run `adb kill-server` first. See [the next section](#approving-allow-usb-debugging-with-no-touch-screen) | ✅ |
| `adb shell ip -f inet addr show wlan0` | Prints the mirror's Wi-Fi address (look for `inet 192.168...`) | ✅ |
| `adb shell wm size` | Prints the screen size. On the tested unit: `1920x1080` (the panel is landscape-native; the picture is turned to portrait) | ✅ |


### Approving "Allow USB debugging?" with no touch screen

When a computer the mirror doesn't know yet plugs in, Android shows **Allow USB debugging?** on the mirror and `adb devices -l` says `unauthorized` until someone answers it. The mirror's touch screen doesn't work, and the normal `scrcpy` window needs adb, so it can't help yet. `scrcpy --otg` works without adb: it makes your computer's keyboard act like a USB keyboard plugged into the mirror. (Idea from the [lululemon-mirror-repurpose](https://github.com/TimStewartJ/lululemon-mirror-repurpose) project.)

1. Plug in the mirror, wake its screen, and run `adb devices -l`. It should say `unauthorized`, and the mirror's screen should show **Allow USB debugging?**.
2. Stop adb, because it holds the USB connection that scrcpy needs. This also ends any other adb session on this computer:
   ```powershell
   adb kill-server
   ```
3. Start the keyboard window:
   ```powershell
   scrcpy --otg --keyboard=aoa --mouse=disabled
   ```
   The window stays empty. It's only a keyboard, not a picture of the mirror.
4. Click into that window, but **watch the mirror's screen**. Press **Tab** (or **Shift+Tab**) until **Always allow from this computer** is highlighted and press **Space** to tick it. Then Tab to **OK** (or **Allow**) and press **Enter**. Where the highlight starts can vary, so look before each key instead of typing a fixed sequence.
5. Close the scrcpy window and check:
   ```powershell
   adb start-server
   adb devices -l
   ```
   **Expected:** the mirror listed as `device`.

If the question disappeared from the mirror's screen when adb stopped, close scrcpy, run `adb devices -l` again so it comes back, and repeat from step 2. Don't press keys while the question isn't showing. If scrcpy can't open the mirror on Windows, see scrcpy's [OTG notes](https://github.com/Genymobile/scrcpy/blob/master/doc/otg.md).

## The app

| Command | What it does | Risk |
|---|---|---|
| `adb install <file>.apk` | Installs the app | ✅ |
| `adb install -r <file>.apk` | Installs an update over the existing app and **keeps its settings**. Only works if both are signed with the same key (the project's signed releases are) | ✅ |
| `adb uninstall com.nimrod.mirrorkiosk` | Removes the app **and erases its settings** (page address, login, webhook, brightness, presence on/off). Write them down first | ⛔ |
| `adb shell pm list packages com.nimrod.mirrorkiosk` | Shows whether the app is installed | ✅ |
| `adb shell pm grant com.nimrod.mirrorkiosk android.permission.CAMERA` | Lets the app use the camera (for presence detection). The app has no screen where it can ask. Run it again after any uninstall | ⚠️ |
| `adb shell pm grant com.nimrod.mirrorkiosk android.permission.RECORD_AUDIO` | Lets the app listen through the microphone for the microphone test (`/mic/test`, 0.11.0+). The test reports loudness numbers only; nothing is recorded or sent. |
| `adb shell pm grant com.nimrod.mirrorkiosk android.permission.ACCESS_COARSE_LOCATION` | Lets the app receive Bluetooth scan results for the Bluetooth test (`/bluetooth/test`, 0.11.0+). Android 6 requires this for scanning; the app does not read your location. |
| `adb shell am force-stop com.nimrod.mirrorkiosk` | Stops the app (Android starts it again if it is the home screen) | ✅ |

### Starting the app and giving it settings

`am start` launches the app. Each `--es name 'value'` is one setting. **Only the settings you include are changed.** Everything else stays as it was. Always wrap the command like this, with double quotes outside and single quotes inside, so the `&` characters in the address are not cut off:

```powershell
adb shell "am start -n com.nimrod.mirrorkiosk/.MainActivity --es url '<page address>' --es token '<display login token>' --es webhook '<webhook id>'"
```

| Setting | Meaning |
|---|---|
| `--es url '...'` | The player address for this mirror: `<Home Assistant address>/glass_panes/player/index.html?display=<display id>&kiosk=1&tokenkey=glass_panes_token` |
| `--es token '...'` | The display's login token (made with **Make a sign-in link…** in the builder, shown once). Never share or screenshot it |
| `--es webhook '...'` | The id of the Home Assistant webhook that receives presence reports (id only, not the address) |
| `--es alive_webhook '...'` | The id of a second Home Assistant webhook that receives the "still alive" messages (0.11.0+; see [api.md](api.md)). Nothing is sent without it |
| `--es pair 1` | App 0.12.0+: show the pairing code again (to pair a mirror that is already set up with a new code). `--es pair 0` cancels it. See [install-app-lululemon-studio.md](install-app-lululemon-studio.md) |
| `--es key '...'` | Optional password for the control server (port 8099), required from other devices if set |
| `--es speaker_bass '0'` | 1.4.5+, 2AO: go back to the old speaker sound, without bass or equalizer. `'1'` turns the bass back on (it is on by default) |
| `--es speaker_eq '0'` | 1.4.5+, 2AO: switch off the speakers' equalizer and keep the bass. `'1'` turns it back on (it is on by default) |
| `--es rotation '...'` | `portrait`, `portrait_reverse`, `landscape`, `landscape_reverse` or `auto`. **Unproven**: see "Turning the picture" below |

`Warning: Activity not started, its current task has been brought to the front` is normal when the app was already running, and the app still received the new settings.

## Screen and rotation

| Command | What it does | Risk |
|---|---|---|
| `adb shell settings put global stay_on_while_plugged_in 7` | Keeps the screen awake while the power is connected | ⚠️ |
| `adb shell settings put system screen_off_timeout 2147483647` | Stops the screen turning itself off (about 24 days) | ⚠️ |
| `adb shell input keyevent 82` | Presses the Menu key, which dismisses the lock screen | ✅ |
| `adb shell settings put system accelerometer_rotation 0` | Turns off auto-rotate (the mirror has no rotation sensor to use anyway) | ⚠️ |
| `adb shell settings put system user_rotation 3` | **Stands the picture up in portrait.** If it comes out upside down use `1`. `0` is the original landscape | ⚠️ |

### Turning the picture

Use the two `settings put` commands above. They are the supported way. The app also has its own setting (`/rotation/<value>` on the control server, or `--es rotation`). On a mirror whose Android rotation was already set to portrait, it changed nothing, because Android keeps the system rotation in that case and ignores the app's request. It is untested on a mirror with the system rotation left at `0`.

## Flashing the Android (part 1, see [install-android-lululemon-studio.md](install-android-lululemon-studio.md))

| Command | What it does | Risk |
|---|---|---|
| `adb reboot bootloader` | Restarts the mirror into fastboot over the cable (works once the replacement Android is on it). Before that, hold the **VOL-** button while switching the power on | ⚠️ |
| `fastboot devices` | Lists the mirror while it is in fastboot (the glass stays black, which is normal) | ✅ |
| `fastboot getvar <name>` | Reads one value from the bootloader (for example `product`, `partition-size:userdata`). `getvar all` prints nothing on this bootloader | ✅ |
| `fastboot flash system system.img` | Writes the Android system. **Permanently replaces the system** (about 82 seconds, in four chunks) | ⛔ |
| `fastboot -S 0 flash userdata userdata.sparse` | Writes the data partition **whole** (`-S 0` matters) and **erases everything in it** | ⛔ |
| `fastboot flash boot <file>` | **Never.** The bootloader accepts it, then only starts Lululemon's own signed `boot`. Owners have bricked mirrors this way, with no known fix. Root has the same risk. `fastboot boot <file>` writes nothing, but refuses unsigned images | ⛔ |
| `fastboot reboot` | Starts the mirror normally. Cut the wall power for a few seconds afterwards for a clean picture | ✅ |

## Keys and checks on your computer

| Command | What it does | Risk |
|---|---|---|
| `Get-FileHash <file> -Algorithm SHA256` | Prints a file's fingerprint so you can check a download against the published one | ✅ |
| `Copy-Item "<key>" "$env:USERPROFILE\.android\adbkey" -Force` | Puts the project ADB key where `adb` looks for it. **Back up your own `adbkey` and `adbkey.pub` first**, this replaces them | ⚠️ |
| `apksigner verify --print-certs <file>.apk` | Shows who signed an APK; compare its SHA-256 with the one in [part 2, step 3](install-app-lululemon-studio.md#3-check-the-app-file-is-genuine) | ✅ |

## The mirror's control server (a browser or `curl`, not `adb`)

These are web addresses on the mirror (`http://<mirror address>:8099/...`), listed with their parameters in [api.md](api.md): `/status`, `/reload`, `/brightness/<0-100>`, `/video/start?url=...`, `/presence/on`, `/presence/off`, `/presence/tune?...` and more.

## Windows quoting, the one thing that goes wrong

Most failed commands fail because of quotes:

- Paste long `adb shell "..."` commands as **one line**. A line break in the middle breaks them.
- Inside the double quotes, use **single quotes** around values. The ending must be `'"` (single then double).
- Build the command in Notepad first, so you can check both ends before you paste it.
