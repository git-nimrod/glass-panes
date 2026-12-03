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

Music Assistant can play to Home Assistant media players. In Music Assistant, enable the **Home Assistant players** provider and pick the mirror's **Speaker**. Spotify, Plex and the other services you added to Music Assistant then play on the mirror through it.

Lemon Glass Panes does not sign in to any music service, and Plexamp and Spotify Connect are not built into the mirror.

## Good to know

- **Formats:** on the 2AO mirror, the formats Android 6 plays: MP3, AAC, FLAC, Ogg Vorbis and WAV are the safe ones. The VPY mirror plays through mpv, which handles those and more.
- **Errors:** if a stream will not play, the Speaker shows an `error` attribute that says why (for example "this audio format is not supported by the mirror"). A stream that does not start within 25 seconds counts as an error instead of hanging.
- **Volume:** the media player sets the app's own level, 0 to 100. On the 2AO mirror, Android's system volume is a second layer that the app leaves alone; set it once to a comfortable maximum. On the VPY mirror, the lower half of the volume slider stays usable (the level follows a curve), and the board's amplifier stays where the installer set it.
- **Home Assistant's own files** are sent as an address on Home Assistant's **local** network URL (**Settings > System > Network**). Keep that a plain `http://` address on your home network: Android 6 on the 2AO mirror does not trust many modern HTTPS certificates, so an `https://` address can fail to play.
- **One thing at a time.** A new song replaces the one playing.
- **Memory:** the 2AO app shares about 950 MB with the page and the camera. If the page restarts while music plays, open [an issue](https://github.com/git-nimrod/glass-panes/issues/new/choose) with the mirror's memory reading from its Settings page (**Diagnostics**).
- **Older app:** with a Mirror app older than 0.11.0, the Speaker entity exists but stays unavailable until the app is updated ([Update the mirror app](update-app.md)).
- **Nothing is recorded.** The speaker only plays. The microphone is a separate feature, off by default: [Voice assistant, wake word and Bluetooth proxy](../voice-and-bluetooth.md).

More about the mirror's speaker and other hardware: [lemon.glass hardware page](https://lemon.glass/guides/#doc/mirror/hardware).
