# Show videos and pictures on the mirror

Each mirror has a **Screen** media player in Home Assistant. Play a video, a picture or a song on it, and the mirror shows it full screen over the pane. The pane comes back when the video or song ends, or when you stop it.

For sound only, with the pane staying on screen, use the mirror's **Speaker** instead: [Play music through the mirror](mirror-app/audio.md).

## What you need

- **2AO mirror (Android):** Mirror app 1.0.0 or newer.
- **Mirror 1.1, VPY board (Linux):** the Linux kiosk.
- The mirror paired in Lemon Glass Panes. Pairing adds **`media_player.glass_panes_<display>_screen`** to the mirror's device. With an older app it shows as unavailable.

## Play something

**From the media browser:**

1. Open **Media** in the sidebar.
2. Choose the mirror's **Screen** as the player (bottom right).
3. Pick a video, a picture or a song. The media browser shows only what the Screen can play.

**From an action or automation** (**Developer tools > Actions**, or an automation's actions):

```yaml
action: media_player.play_media
target:
  entity_id: media_player.glass_panes_<display>_screen
data:
  media_content_id: "https://example.com/clip.mp4"
  media_content_type: video
  extra:
    title: "Morning stretch"
```

- `media_content_type` is `video`, `image` or `music`.
- `media_content_id` is an `http://` or `https://` address, or a `media-source://` item from Home Assistant's media. The 2AO mirror also takes `rtsp://` addresses for video (a camera stream, for example).
- `title` is optional. A song shows its title in large text while it plays.

Then use the Screen's controls, or the actions `media_player.media_pause`, `media_player.media_play`, `media_player.media_stop`, `media_player.media_seek` and `media_player.volume_set`.

## What the mirror shows

| What you play | On the mirror |
|---|---|
| A video | Full screen. When it ends, the pane comes back |
| A picture | Full screen, the whole picture visible, until you stop it |
| A song | Its title in large text, until the song ends or you stop it |

One thing plays at a time. Playing something new replaces what is on the screen.

## Formats

- **2AO mirror:** ordinary video and audio files, plus HLS (`.m3u8`) and DASH (`.mpd`) streams and `rtsp://` camera streams. Pictures need an `http://` or `https://` address.
- **VPY mirror:** `http://` and `https://` addresses only, played by mpv. Video on this board is not smooth yet ([Installing Lemon Glass Panes on a Mirror 1.1](mirror-linux/install.md)).

## Troubleshooting

- **"Only http, https and rtsp addresses can be played."** The address starts with something else, such as a file path. Serve the file from a web address or from Home Assistant's media.
- **"That address can't be read. If it has a password with # / ? @ or : in it…"** An `rtsp://` address with a password that contains one of those characters. Write them as `%23`, `%2F`, `%3F`, `%40` and `%3A`, or give the camera a user whose password has only letters and numbers. The error never repeats the address, because it contains the password.
- **"The mirror's screen plays videos, pictures and music."** The content type or the file's type is something else (a web page, a document).
- **It starts and then stops.** Open the Screen entity and expand **Attributes**: `error` says why (for example, a format the mirror cannot play). A link that does not start within 25 seconds counts as an error.
- **Home Assistant's own files fail on the 2AO mirror.** Home Assistant sends them as an address on its **local** network URL (**Settings > System > Network**). Keep that a plain `http://` address on your home network: Android 6 does not trust many modern HTTPS certificates.

## Good to know

- The Screen covers whatever pane is showing. If someone is using the mirror, it covers their pane too.
- The Screen and the Speaker are separate players with separate volumes.
- Phone apps that cast with FCast are not offered yet; that is on the [roadmap](roadmap.md).
- For a live camera inside a pane, rather than full screen, use the camera widget: [Live cameras on a pane](cameras.md).
