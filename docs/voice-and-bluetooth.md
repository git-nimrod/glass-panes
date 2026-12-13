# Voice assistant, wake word and Bluetooth proxy

A Lululemon Studio mirror running Lemon Glass Panes can do three more jobs for Home Assistant:

- **Voice:** the mirror becomes a voice assistant. You speak to its microphone, Home Assistant's Assist answers, and the answer plays on the mirror's speaker.
- **Wake word:** the mirror listens for a phrase such as "Okay Nabu" and starts a voice conversation when it hears it. The listening happens on the mirror itself.
- **Bluetooth proxy:** the mirror passes on the Bluetooth signals it hears nearby (BLE sensors, trackers, presence tags), so Home Assistant can use devices in that room.

All three are off until you switch them on, and the mirror runs nothing for them while they are off.

The mirror does this by speaking the same protocol as ESPHome devices, on port 6053. Home Assistant's own **ESPHome** integration adds the mirror, and Home Assistant's Bluetooth and Assist features use it from there. No ESPHome add-on or ESPHome Builder is needed.

## What you need

| | 2AO mirror (Android) | Mirror 1.1, VPY board (Linux) |
|---|---|---|
| Voice and Bluetooth proxy | Mirror app 0.13.0 or newer | The Linux kiosk (0.1.0 or newer), which the lemon glass VPY image includes |
| Wake word | Mirror app 0.13.0 or newer | The Linux kiosk plus one extra library, `pymicro-wakeword` (see [Known limits](#known-limits)) |
| Voice timers and follow-up questions | Mirror app 1.0.0 or newer | The Linux kiosk 0.1.0 or newer |
| Microphone and location permission | Given from the first boot on the lemon glass panes 2AO image (and mirror-android-3). On images 1 and 2, give them once from a computer (below) | Nothing to do |
| Status | Released with Mirror app 0.13.0 | Built. Voice and the wake word are still in testing |

On both boards:

- The **Wake word** needs **Voice** switched on. On its own it does nothing.
- **Voice** works only after Home Assistant has added the mirror in the ESPHome integration and handed it an encryption key (step 2 below). Home Assistant does that by itself; you never type a key.
- For voice you need an **Assist pipeline** in Home Assistant: a conversation agent, speech-to-text and text-to-speech. Home Assistant Cloud provides all three; the Whisper and Piper add-ons are a local option.

[Compatibility](compatibility.md) lists which app version each feature needs.

### Permissions on older Android images (1 and 2 only)

Android needs the microphone permission for voice and the location permission for Bluetooth scans. Android asks for location because Bluetooth scans can reveal where a device is; the app does not read your location. With `adb` connected to the mirror ([adb command glossary](mirror-app/adb-commands.md)), run:

```powershell
adb shell pm grant com.nimrod.mirrorkiosk android.permission.RECORD_AUDIO
```

```powershell
adb shell pm grant com.nimrod.mirrorkiosk android.permission.ACCESS_COARSE_LOCATION
```

For the Bluetooth proxy, Android's **Location** setting must also be on.

## Set it up

### 1. Switch the features on

Each mirror has three switches in Home Assistant. Use either place:

- **Settings > Devices & services > Lemon Glass Panes**, then the mirror's device (named **Glass Panes** and the mirror's name). Under **Controls**, switch on **Voice**, **Bluetooth proxy**, or both.
- Or open **Lemon Glass Panes** in the sidebar, open the mirror's page (the gear on its chip in the top bar), and use the **Speaker and voice** section (**Voice assistant**, **Wake word**, **Bluetooth proxy**).

Leave **Wake word** off for now; it comes in step 5.

The switch entities are `switch.glass_panes_<display>_voice`, `switch.glass_panes_<display>_wake_word` and `switch.glass_panes_<display>_bluetooth_proxy`. With a mirror app older than 0.13.0 they show as unavailable.

### 2. Add the mirror to the ESPHome integration

With **Voice** or **Bluetooth proxy** on, the mirror announces itself on your network.

1. Open **Settings > Devices & services**. Within a minute a **Discovered** card shows **ESPHome** with a name like `glass-panes-a1b2c3`.
2. Click **Add**, then **Submit**.
3. Home Assistant creates a new ESPHome device called **Glass Panes mirror**, makes an encryption key and sends it to the mirror. From then on the mirror accepts only encrypted connections from Home Assistant.

If the card does not appear, add the mirror by hand: **Settings > Devices & services > Add integration > ESPHome**. For **Host**, type the mirror's address (the one you paired it with, without `:8099`). For **Port**, type `6053`. Click **Submit**.

You now have two devices for the same mirror:

| Device | Integration | What it holds |
|---|---|---|
| **Glass Panes** + the mirror's name | Lemon Glass Panes | The Voice, Wake word and Bluetooth proxy switches, plus brightness, presence and the rest |
| **Glass Panes mirror** | ESPHome | The Assist satellite, the **Assistant** and **Wake word** choices, and the Bluetooth scanner |

With more than one mirror, rename each ESPHome device so you can tell them apart: open it and click the pencil icon. Renaming it does not change any Lemon Glass Panes entity.

### 3. Check that voice is ready

Open the **Voice** switch (click it on the device page), then expand **Attributes**. You can also find it in **Developer tools > States**. Wait until `voice_state` says `ready`. [Troubleshooting](#voice_state-values) explains every other value.

### 4. Choose an assistant

1. If you have no Assist pipeline yet, open **Settings > Voice assistants**, click **Add assistant**, give it a name, pick a **Conversation agent**, **Speech-to-text** and **Text-to-speech**, and click **Create**.
2. Open **Settings > Devices & services > ESPHome**, then **Glass Panes mirror**.
3. Under **Configuration**, set **Assistant** to the pipeline you want. **Finished speaking detection** sets how long a pause ends what you say.

### 5. Switch on the wake word (optional)

1. On the Lemon Glass Panes device, switch on **Wake word**.
2. On the ESPHome device (**Glass Panes mirror**), under **Configuration**, set **Wake word** to one of the three phrases built into the mirror:
   - **Okay Nabu** (the default)
   - **Hey Jarvis**
   - **Hey Mycroft**
3. Say the phrase, then your question. You don't need to pause: the mirror keeps up to 2 seconds of what you say after the phrase while Home Assistant gets ready.

Switching **Wake word** on makes Home Assistant reconnect to the mirror, so the **Wake word** choice can take a few seconds to appear.

#### Your own wake word (Android app 1.3.0 and later)

You can add one wake phrase of your own, such as "Mirror mirror", next to the three built-in ones.

1. Train a [microWakeWord](https://github.com/OHF-Voice/micro-wake-word) model for your phrase. A trainer gives you two files: the model (`.tflite`) and its settings (`.json`, the format ESPHome's `micro_wake_word` uses).
   - On an Apple Silicon Mac: [microWakeWord-Trainer-AppleSilicon](https://github.com/TaterTotterson/microWakeWord-Trainer-AppleSilicon).
   - With an NVIDIA graphics card: [microWakeWord-Trainer-Nvidia-Docker](https://github.com/TaterTotterson/microWakeWord-Trainer-Nvidia-Docker).
2. In the builder, open the mirror's settings. Under **Speaker and voice**, open **Fine-tune**, and next to **Your own wake word** choose **Add…**. Pick both files together.
3. The mirror checks that the model runs and keeps it. Home Assistant reconnects to the mirror, and your phrase appears in the ESPHome device's **Wake word** choice. Choose it there.

Keep the phrase to two to four syllables ("Hey Mirror", "Mirror mirror"). The models listen to about 1.5 seconds of sound at a time, so a long phrase such as "Mirror mirror on the wall" does not fit. Adding another wake word replaces the first. **Remove** takes it away, and a mirror listening for it goes back to Okay Nabu.

### 6. Start a conversation from Home Assistant (no wake word needed)

Home Assistant can make the mirror speak first and then listen for the answer. This works with or without the wake word, for example from an automation that runs when someone walks up to the mirror.

In **Developer tools > Actions**, or as an action in an automation:

```yaml
action: assist_satellite.start_conversation
target:
  entity_id: assist_satellite.<the mirror's satellite>
data:
  start_message: "Good morning. Do you want today's weather?"
```

Pick the entity that starts with `assist_satellite.` on the **Glass Panes mirror** device. To have the mirror say something without listening afterwards, use `assist_satellite.announce` with a `message` instead.

### Bluetooth proxy

After step 2, Home Assistant starts using the mirror as a Bluetooth scanner. Open **Settings > Devices & services > Bluetooth** to see it listed with your other adapters and proxies. Bluetooth devices the mirror hears now show up in Home Assistant like those from any other proxy.

The **Bluetooth proxy** switch's attributes show whether it is working: `ble_scanning` (the scan is running), `advertisements_sent` (how many Bluetooth messages it passed on) and `ha_connected`.

## What you see on the mirror

The mirror never uses its microphone without a sign on the screen. No pane can hide it.

| Sign | When |
|---|---|
| A small orange dot in the top-right corner | The microphone is listening for the wake word. What it hears stays on the mirror |
| **Listening…** at the top, with a pulsing dot | What you say is going to Home Assistant |
| **Thinking…** at the top | Home Assistant heard the end of what you said and is working on the answer |
| Nothing | The microphone is closed |

On the 2AO mirror, a full-screen video plays above everything else, so during a video the app shows **Listening…** or **Thinking…** as a short system message instead.

The answer plays on the mirror's speaker at the volume Home Assistant set for it. While the answer plays, and for about 1.5 seconds after, the mirror does not listen for the wake word, so it doesn't wake itself.

**Wake chime:** when the mirror hears the wake word it plays a short two-tone chime, so you know it is listening. The chime is made and played on the mirror itself, not through Home Assistant, and it does not play for follow-up questions. The microphone ignores the first half second, so speak after the chime. To turn it off, switch off the mirror's **Wake chime** (Linux kiosk 0.1.4).

**Follow-up questions:** if the assistant asks you something back, the mirror listens again when the answer finishes, without the wake word.

**Timers:** "Set a timer for 5 minutes" works. Home Assistant keeps the timer. When it finishes, the mirror beeps twice every 2 seconds until you say the wake word, start a conversation, or 2 minutes pass.

## Privacy

- **The microphone is used only while Voice is on.** With Voice off, the microphone is closed and no wake-word model is loaded.
- **With Voice on and Wake word off,** the microphone opens only for a conversation that Home Assistant starts (step 6).
- **With Wake word on,** the microphone stays open, and the mirror itself listens for the phrase. Nothing leaves the mirror until it hears the phrase.
- **Audio goes only to your Home Assistant,** only during a conversation, and only over the encrypted link. The mirror does not offer voice on an unencrypted connection.
- **Nothing is recorded or logged.** The mirror's diary notes that a conversation started or ended, never what was said. Timer names are not logged either.
- **Bluetooth:** the addresses of nearby devices go only to the connected Home Assistant. They are not logged or shown in the mirror's status.
- **One Home Assistant at a time.** By default, port 6053 accepts connections only from the Home Assistant the mirror is paired with, and only one connection at a time.

The camera is separate and works the same way as before: [The mirror's camera](camera.md).

## Entities and attributes

| Entity | Attributes |
|---|---|
| `switch.glass_panes_<display>_voice` | `voice_state` (see below), `encrypted` (Home Assistant has handed over its key), `ha_connected`, `mic_open`, `turns` (conversations since the app started), `esphome_name` (the mirror's name in the ESPHome integration) |
| `switch.glass_panes_<display>_wake_word` | `phrase` (the active wake phrase), `listening`, `wakes` (how often it heard the phrase), `cpu_ms_per_second` (processor time the wake word uses) |
| `switch.glass_panes_<display>_bluetooth_proxy` | `ble_scanning`, `advertisements_sent`, `ha_connected` |
| `switch.glass_panes_<display>_esphome_lock` | None. On (the default) means port 6053 accepts only the Home Assistant address the mirror was paired with. Under **Configuration** |
| `button.glass_panes_<display>_forget_esphome_key` | `has_key` (the mirror holds an encryption key from Home Assistant). Pressing it makes the mirror forget that key. Under **Configuration** |

Changing any of the three switches makes Home Assistant reconnect to the mirror, so the **Glass Panes mirror** device shows as unavailable for a few seconds. With both **Voice** and **Bluetooth proxy** off, the mirror closes port 6053 and that device stays unavailable. This is expected. Delete the ESPHome device if you stop using these features.

## Troubleshooting

### `voice_state` values

| Value | What it means | What to do |
|---|---|---|
| `off` | The **Voice** switch is off | Switch it on |
| `waiting_for_key` | Voice is on, but Home Assistant has not added the mirror in the ESPHome integration yet, so there is no encryption key | Do step 2. If the Discovered card never appears, add the mirror by hand |
| `waiting_for_home_assistant` | The mirror has its key, but Home Assistant is not connected right now | Wait a minute. Check that the ESPHome entry for the mirror is not disabled, and that Home Assistant can reach the mirror's address |
| `waiting_for_assist` | Home Assistant is connected but has not set up the voice assistant on that connection | Open **Settings > Devices & services > ESPHome**, then the three-dot menu on the mirror's entry, and click **Reload** |
| `ready` | Voice works | |

### The mirror listens, but Home Assistant never hears anything

On Home Assistant 2026.12 or newer with Mirror app 1.2.0 or older, every conversation shows Listening, then ends after 15 seconds with no text (in the Assist debug view: `stt-start`, no `stt-vad-start`, then `run-end`). Home Assistant 2026.12 reads a volume setting older apps never sent and turns the mic audio into silence. Update the Mirror app to 1.2.1 ([Update the mirror app](mirror-app/update-app.md)).

The same old apps also drop the ESPHome connection about every 90 seconds while the Bluetooth proxy is busy. 1.2.1 fixes that too.

### "Switch this mirror's Voice on first"

Home Assistant shows this when you switch on **Wake word** while the mirror's **Voice** is off. Switch **Voice** on, then **Wake word**.

If you switch **Voice** off later, **Wake word** can stay on, but it does nothing until Voice is on again.

### The Wake word switch is unavailable

- **2AO mirror:** the mirror app is older than 0.13.0. Update it ([Update the mirror app](mirror-app/update-app.md)).
- **VPY mirror:** the `pymicro-wakeword` library is not installed. See [Known limits](#vpy-mirror-11-linux).

### The mirror never shows up under Discovered

The mirror announces itself only while **Voice** or **Bluetooth proxy** is on. Some networks block these announcements (for example, Home Assistant in Docker without host networking, or separate Wi-Fi networks). Add it by hand with the mirror's address and port `6053` (step 2).

### Home Assistant says "invalid encryption key"

This happens when the mirror's ESPHome entry was deleted and added again, or the mirror moved to a different Home Assistant. The mirror still has the old key, so tell it to forget the key:

1. Open **Settings > Devices & services > Lemon Glass Panes**, then the mirror's device.
2. Under **Configuration**, press **Forget ESPHome key**. Its `has_key` attribute changes to `false`.
3. Add the mirror in the ESPHome integration again (step 2 of [Set it up](#set-it-up)). Home Assistant hands over a new key.

**Forget ESPHome key** needs Lemon Glass Panes 1.0.1 or newer. On an older version, call `/esphome/key/forget` on the mirror's control server instead ([mirror app API](mirror-app/api.md), section 3).

### Home Assistant cannot connect on port 6053

By default the mirror accepts port 6053 only from the Home Assistant address it was paired with. If Home Assistant reaches the mirror from a different address (for example, you paired through a domain name or reverse proxy that points elsewhere), the mirror refuses it. On the mirror's Lemon Glass Panes device, under **Configuration**, switch **ESPHome lock** off. The connection stays encrypted once Home Assistant has the key.

**ESPHome lock** needs Lemon Glass Panes 1.0.1 or newer. On an older version, call `/esphome/lock/off` on the mirror's control server instead ([mirror app API](mirror-app/api.md), section 3).

### A conversation stops on its own

The mirror listens for at most 15 seconds per conversation. Once Home Assistant has what you said, it waits up to 30 seconds more for the answer and then gives up. If answers often take longer, check the speed of your pipeline's speech-to-text, conversation agent and text-to-speech in **Settings > Voice assistants** (the pipeline's three-dot menu, **Debug**).

### Bluetooth devices don't appear

- Check that `ble_scanning` is `true` on the **Bluetooth proxy** switch. If `advertisements_sent` stays at 0, the mirror hears nothing or cannot scan.
- On older Android images (1 and 2), give the location permission and switch Android's Location setting on (see [Permissions](#permissions-on-older-android-images-1-and-2-only)).
- The mirror listens about a quarter of the time (see [Known limits](#known-limits)), so a device that sends rarely can take a while to appear.

## Known limits

### Both boards

- **The Bluetooth proxy is passive.** It passes on what it hears but cannot connect to Bluetooth devices, so a device that has to be connected to before it can be read or controlled needs another proxy (for example an ESP32 running ESPHome).
- **Three wake phrases built in:** Okay Nabu, Hey Jarvis and Hey Mycroft. The Android app (1.3.0 and later) also takes one wake word of your own; see [Your own wake word](#your-own-wake-word-android-app-130-and-later).
- **The wake word uses processor time all the time it is on.** The `cpu_ms_per_second` attribute shows how much.
- **One Home Assistant per mirror.**

### 2AO mirror (Android)

- Wi-Fi and Bluetooth share one radio and antenna on this board. The proxy scans about a quarter of the time so Wi-Fi keeps enough airtime. Pairing a busy Bluetooth device such as a keyboard or game controller directly to the mirror can slow its Wi-Fi.
- Android's echo canceller is off by default, and which microphone setting works best on this mirror is still being tried. How well the wake word is heard over the mirror's own music has not been measured.

### VPY mirror (Mirror 1.1, Linux)

- **Voice and the wake word are built but still in testing.**
- **The wake word needs one extra library** that Debian does not package. Debian 13 also leaves out `pip`, the tool that installs it, so add that first. Over SSH on the mirror, run:

  ```bash
  sudo apt install -y python3-pip
  ```

  ```bash
  sudo pip install --break-system-packages pymicro-wakeword
  ```

  ```bash
  sudo systemctl restart gp-agent
  ```

  Until it is installed, the **Wake word** switch shows as unavailable.
- The microphone sign is drawn by the pane's page, which checks with the mirror every second, so it can appear up to a second late.
- LemonadeMirror, the Linux this kiosk runs on, lists Bluetooth on this board as limited.

More about the Linux kiosk: [Installing Lemon Glass Panes on a Mirror 1.1](mirror-linux/install.md).
