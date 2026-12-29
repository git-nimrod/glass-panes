# Play music through the mirror

A Lululemon Studio mirror running Lemon Glass Panes has its own speaker. Home Assistant sees it as a **media player**, so anything that plays to a Home Assistant media player can play to the mirror: a script, an automation, a dashboard card, or **Music Assistant** (which brings Spotify, Plex and many other services with it).

The speaker plays sound only. To show a video or a picture on the mirror, use its **Screen** media player instead: see [Show videos and pictures on the mirror](../screen-player.md).

## What you need

- **2AO mirror (Android):** Mirror app 0.11.0 or newer.
- **Mirror 1.1, VPY board (Linux):** the Linux kiosk.
- The mirror paired in Lemon Glass Panes (**Mirrors > Add mirror > Pair with a code**).

## Set it up

1. Pair the mirror. Lemon Glass Panes adds **`media_player.glass_panes_<display>_speaker`** to the mirror's device (**Settings > Devices & services > Lemon Glass Panes**, then the mirror's device). A display with no mirror connected has no speaker.
2. Try it: open **Developer tools > Actions**, choose `media_player.play_media`, pick the mirror's **Speaker**, and give it a link to an audio file (`http://` or `https://`) with the content type `music`. Or pick a song from **Media** in the sidebar and play it on the mirror's Speaker.

The mirror's page (open **Lemon Glass Panes** in the sidebar, then the gear on the mirror's chip in the top bar) has a **Speaker and voice** section with what is playing, the volume, and Pause, Resume and Stop.

## What works

- Play, pause, resume, stop, seek and volume, from the entity's card, a dashboard or an automation.
- Title and artist, and the position in the track, when the sender gives them. From an action, add them as `extra: {title: ..., artist: ...}`.
- Home Assistant's own media (from **Media**, or a `media-source://` address) is turned into a link the mirror can open.
- Sound only: a video, or an address that is not `http` or `https`, is refused with a plain reason.

## Music Assistant

There are two ways. The **Music Assistant player** is the better one when your mirror has it: Music Assistant plays to the mirror as one of its own speakers, in step with your other Music Assistant speakers, so you can group the mirror with the kitchen and hear the same song at the same moment. The Speaker route works with every mirror app, but plays on its own, out of step with any group.

### The Music Assistant player

Needs the Mirror app 1.3.0 (2AO) or the Linux kiosk 0.1.4 (VPY), and Music Assistant 2.10.7 or newer on the same network. The 2AO mirror also needs Home Assistant 2026.11 or newer to pair by itself.

On the VPY mirror, add the player once over SSH, from the kiosk's folder (it needs the internet and about 150 MB): `sudo sh install.sh --music`. Mirror images made after this feature already have it.

1. Turn on **Music Assistant player** on the mirror's device (**Settings > Devices & services > Lemon Glass Panes**, then the mirror's device), or on the mirror's page in the builder under **Speaker and voice**. It is off until you do.
2. **2AO mirror:** add the mirror to Home Assistant's **ESPHome** integration if it isn't there yet: a **Discovered** card shows up under **Settings > Devices & services**; click **Add**. This is how Home Assistant hands Music Assistant the mirror's pairing key, so Music Assistant pairs with it by itself. If you already use the mirror's voice assistant or Bluetooth proxy, it is there already.
   **VPY mirror:** the first time Music Assistant connects, it asks for a pairing code. The code shows on the mirror's page under the switch (and in the switch's `pairing_code` attribute); type it into Music Assistant.
3. In Music Assistant, the mirror shows up as a player named after your mirror. Play to it, or add it to a group.

The switch's **state** attribute, and the line under it on the mirror's page, say where it stands: looking for Music Assistant, waiting to be paired, ready, or playing.

Good to know:

- The 2AO mirror finds Music Assistant on the network by itself, or tries port 8927 on your Home Assistant host. Music Assistant needs to run on the same network, with that port reachable.
- On the VPY mirror, Music Assistant connects to the mirror's port 8928.
- On the 2AO mirror, while the voice assistant listens or answers, or the Speaker plays an announcement, the music goes quiet and comes back in step with its group. The VPY mirror doesn't do this yet.
- Music Assistant sets this player's volume itself. The Speaker's volume slider doesn't change it.
- On the 2AO mirror the music arrives as plain PCM, about 1.5 Mbit/s on Wi-Fi while it plays.
- If you reset or reflash the mirror, Music Assistant sees a new player. Delete the old one in Music Assistant (**Settings > Players**).

### Through the Speaker

Music Assistant can also play to Home Assistant media players. In Music Assistant, enable the **Home Assistant players** provider and pick the mirror's **Speaker**. Spotify, Plex and the other services you added to Music Assistant then play on the mirror through it.

Lemon Glass Panes does not sign in to any music service, and Plexamp and Spotify Connect are not built into the mirror.

## Good to know

- **Formats:** on the 2AO mirror, the formats Android 6 plays: MP3, AAC, FLAC, Ogg Vorbis and WAV are the safe ones. The VPY mirror plays through mpv, which handles those and more.
- **Speaker sound (2AO, Mirror app 1.4.5 or newer):** the app turns off a filter Android has for phone speakers, which cut nearly all the bass, and adds an equalizer curve made for these speakers. `--es speaker_eq '0'` over ADB switches off only the equalizer, and `--es speaker_bass '0'` goes back to the old sound ([ADB commands](adb-commands.md)).
- **Music Assistant DSP settings (2AO):** finnaGIT measured a Gen 1's speakers and tuned these by ear, on top of the app's equalizer, for a fuller sound with less fuzz ([#69](https://github.com/git-nimrod/glass-panes/issues/69)). The trade-off is loudness: about 13 dB quieter from 300 Hz to 6 kHz. Set them in the DSP settings of the mirror's own player in Music Assistant. They only change music from that player, not voice answers or other sounds.

  | Setting | Frequency | Gain | Q |
  |---|---|---|---|
  | Input gain | | -8.5 dB | |
  | High pass | 110 Hz | | 0.8 |
  | Peak | 170 Hz | +2.5 dB | 1.2 |
  | Low shelf | 300 Hz | +7 dB | 0.7 |
  | Peak | 470 Hz | -4 dB | 1.2 |
  | Peak | 2,220 Hz | -9 dB | 0.7 |
  | High shelf | 10,000 Hz | +1.5 dB | 0.7 |

- **Errors:** if a stream will not play, the Speaker shows an `error` attribute that says why (for example "this audio format is not supported by the mirror"). A stream that does not start within 25 seconds counts as an error instead of hanging.
- **Volume:** the media player sets the app's own level, 0 to 100. On the 2AO mirror, Android's system volume is a second layer. From Mirror app 1.4.5 it starts at the top, unless you had changed it, and the app leaves it alone after that. On the VPY mirror, the lower half of the volume slider stays usable (the level follows a curve), and the board's amplifier stays where the installer set it.
- **Home Assistant's own files** are sent as an address on Home Assistant's **local** network URL (**Settings > System > Network**). Keep that a plain `http://` address on your home network: Android 6 on the 2AO mirror does not trust many modern HTTPS certificates, so an `https://` address can fail to play.
- **One thing at a time.** A new song replaces the one playing.
- **Memory:** the 2AO app shares about 950 MB with the page and the camera. If the page restarts while music plays, open [an issue](https://github.com/git-nimrod/glass-panes/issues/new/choose) with the mirror's memory reading from its Settings page (**Diagnostics**).
- **Older app:** with a Mirror app older than 0.11.0, the Speaker entity exists but stays unavailable until the app is updated ([Update the mirror app](update-app.md)).
- **Nothing is recorded.** The speaker only plays. The microphone is a separate feature, off by default: [Voice assistant, wake word and Bluetooth proxy](../voice-and-bluetooth.md).

More about the mirror's speaker and other hardware: [lemon.glass hardware page](https://lemon.glass/docs/mirror/hardware/).
