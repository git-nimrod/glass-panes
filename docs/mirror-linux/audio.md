# Sound on the mirror's speakers

The Gen 2 Mirror drives its tweeters and woofers with two TAS5806 amplifiers.[^lmhw] On the lemon glass VPY image, Lemon Glass Panes exposes them to Home Assistant as a media player.[^gpcan] The Gen 1 counterpart is [Sound on the mirror's speakers](../mirror-app/audio.md).

| At a glance | Detail |
|---|---|
| What it does | Adds the mirror's speakers to Home Assistant as a **Speaker** media player |
| Who it is for | Gen 2 owners on the lemon glass VPY image |
| Time | A few minutes once the mirror is paired |
| What is needed | The mirror paired with the Lemon Glass Panes integration 1.0.0 or newer |

## Set it up

1. Pair the mirror ([Pair it](install.md#pair-it)).
2. In Home Assistant, open **Settings > Devices & services > Lemon Glass Panes** and the mirror's device. The **Speaker** entity is there.
3. In **Developer tools > Actions**, call `media_player.play_media` on that entity with a link to an audio file (`http://` or `https://`) and the content type `music`.

Expected result: the file plays through the mirror.

## Supported functions

| Entity | What it does |
|---|---|
| **Speaker** (`media_player`) | Volume, play, pause and stop |
| **Screen** (`media_player`) | Plays a video, song or picture full screen over the pane, then returns to the pane |
| **Voice** and **Wake word** (switches) | The mirror as a Home Assistant voice assistant. Built, still being tried on real mirrors. Off until switched on |
| **Wake chime** (switch) | From kiosk 0.1.4, a short chime when the wake word is heard |

## Music Assistant

Two ways, as on Gen 1:

- Music Assistant can play to Home Assistant media players: add the mirror's **Speaker** as a player there.
- The mirror can be one of Music Assistant's own speakers, in step with other speakers. Add it over SSH with `sudo sh install.sh --music` in the kiosk's installer folder; a **Music Assistant player** switch then appears, off until switched on.[^gpcan]

## Operating notes

- The speaker tuning files are not in the image. On first boot the mirror copies them from its own Android partitions.[^gpinst]
- Bluetooth pairs, but LemonadeMirror has no Bluetooth audio profiles yet, so the mirror is not a Bluetooth speaker.[^lmstat]

## Troubleshooting

| Symptom | Action |
|---|---|
| No **Speaker** entity | Check that the mirror is paired and the integration is 1.0.0 or newer |
| Music sounds thin, with no bass | On images up to v1.4.1217 only the tweeters play.[^woof] `sudo sh fix-woofers.sh --test` says whether the woofers get sound. To fix it, run `sudo sh fix-woofers.sh`, then `sudo systemctl restart gp-agent gp-kiosk`. See [Shell commands](shell-commands.md#sound). Tried on one mirror so far |
| First boot never finished and `mirror-firstboot.log` says `amp tables not found in boot_a` | Images up to v1.3.1215 stop on a mirror whose speaker tuning differs from the unit the image was made on. See [First boot](install.md#5-first-boot) |
| Wake word does nothing | It needs one extra library: `sudo pip install --break-system-packages pymicro-wakeword` |

[^lmhw]: ikiiftekhar2, [LemonadeMirror hardware reference](https://github.com/ikiiftekhar2/lemonademirror/blob/main/docs/hardware-reference.md).
[^lmstat]: ikiiftekhar2, [LemonadeMirror STATUS.md](https://github.com/ikiiftekhar2/lemonademirror/blob/main/docs/STATUS.md).
[^woof]: ril3y, [LemonadeMirror #6](https://github.com/ikiiftekhar2/lemonademirror/issues/6), measured on one mirror.
[^gpcan]: git-nimrod, [What your Mirror 1.1 can already do](what-it-can-do.md).
[^gpinst]: git-nimrod, [Installing Lemon Glass Panes on a Mirror 1.1](install.md).
