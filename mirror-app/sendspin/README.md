# The Music Assistant player inside the Mirror Kiosk app

The app's build compiles this folder as part of the app (`app/build.gradle.kts`, sourceSets), and runs its unit tests with the
app's. It is the [Sendspin](https://github.com/Sendspin/spec) player made by the Glassworks project
(github.com/GlassworksHQ/glassworks, `libs/sendspin` and `libs/synced-audio`, commit `e4592a4`, Dec 11, 2026; the same player
Glassworks publishes as `dev.glassworks:sendspin`). It lets Music Assistant play to the mirror as one of its own speakers, in
sync with its other Sendspin speakers. The app starts it only when the mirror's **Music Assistant player** switch is on
(`MusicPlayer.kt`).

What is here:

- `src/main/java/dev/glassworks/sendspin/**` and `src/main/java/dev/glassworks/syncedaudio/**`: the player, MIT. Unchanged except
  the lines marked "Glass Panes" (listed below).
- `src/main/java/dev/glassworks/esphome/NoiseCipher.kt`: written for Glass Panes. The player imports `NoiseCipher` and
  `NoiseMacException` from Glassworks' `esphome-api`, which runs on Bouncy Castle. This file gives the same two names on noise-java,
  which the app already carries for its ESPHome server, so the app needs no Bouncy Castle.
- `src/test/**`: Glassworks' unit tests for the parts that run without a device (crypto, messages, clock filter, FLAC framing,
  the WebSocket client, the playback scheduler), unchanged, plus `WsClientTlsTest.kt` (Glass Panes). Left out: the tests that need
  Robolectric or a live `aiosendspin` server.

Glass Panes changes inside Glassworks' files (each marked in the code):

- `sendspin/SsCrypto.kt`: X25519 from noise-java's `Curve25519` instead of Bouncy Castle's `X25519` (same RFC 7748 function; an
  all-zero shared secret is still refused).
- `sendspin/WsClient.kt`: `tlsSocketFactory`, so `wss://` trusts the roots the app adds on Android 6 (public issue #36). This client
  is also the one Vitro and the app use for Home Assistant's websocket.
- `sendspin/Compat.kt`: the lint-only `@ChecksSdkIntAtLeast` annotations removed (this app has no androidx).

Licence: `LICENSE-glassworks-MIT.txt`. Thank you to the Glassworks project, and to @aguilaair, for the player.
