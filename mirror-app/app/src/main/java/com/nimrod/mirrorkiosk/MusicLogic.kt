package com.nimrod.mirrorkiosk

/**
 * The rules for the Music Assistant player (Sendspin, MusicPlayer.kt) that need no Android, so they are unit-tested (MusicLogicTest).
 *
 * The rules (Dec 11, 2026): one switch per mirror in Home Assistant ("Music Assistant player"), OFF by default; nothing runs unless
 * it is on. While it is on, the mirror's ESPHome server runs too, because that is how Home Assistant (2026.11 and later) hands
 * Music Assistant the player's pairing token, and the token only ever leaves the mirror over a connection encrypted with the key
 * Home Assistant gave it.
 */
object MusicLogic {
    /** `SendspinCapabilities.feature_flags`: the mirror hands out a pairing token (aioesphomeapi `SendspinFeature.PAIRING_TOKEN`). */
    const val FEATURE_PAIRING_TOKEN = 1

    /** `SendspinPairingTokenStatus` (aioesphomeapi api.proto). */
    const val TOKEN_NOT_READY = 0
    const val TOKEN_OK = 1
    const val TOKEN_ENCRYPTION_REQUIRED = 2
    const val TOKEN_DISABLED = 3
    const val TOKEN_FAILED = 4

    /** The longest name Music Assistant is given for the player. */
    const val MAX_NAME = 40

    /** What the player is when the switch is on: found nothing yet, waiting to be let in, ready, playing, or it failed to start. */
    data class View(val on: Boolean, val started: Boolean, val failed: Boolean, val phase: String, val paired: Boolean)

    /**
     * The Sendspin part of `DeviceCapabilitiesResponse` for one ESPHome connection: (feature_flags, client_id). Nothing while the
     * switch is off, and nothing on the plaintext or key-handover connection (Home Assistant could not fetch a token there anyway).
     */
    fun capabilities(on: Boolean, link: EspLogic.Link, clientId: String): Pair<Int, String> =
        if (on && link == EspLogic.Link.ENCRYPTED) FEATURE_PAIRING_TOKEN to clientId else 0 to ""

    /**
     * The answer to `SendspinPairingTokenRequest`: a status, and whether the token may go with it. Only over a connection encrypted
     * with the key Home Assistant gave the mirror (ESPHome's sendspin_hub does the same): the token is a long-lived credential.
     */
    fun tokenStatus(link: EspLogic.Link, on: Boolean, started: Boolean, failed: Boolean, secretsReadable: Boolean): Int = when {
        link != EspLogic.Link.ENCRYPTED -> TOKEN_ENCRYPTION_REQUIRED
        failed -> TOKEN_FAILED
        !on -> TOKEN_DISABLED
        !started || !secretsReadable -> TOKEN_NOT_READY
        else -> TOKEN_OK
    }

    /**
     * Should the music go quiet right now? While the mirror's own speaker plays something from Home Assistant (an announcement, a
     * doorbell sound), while a phone casts sound to it, and while the voice assistant listens or answers. The player keeps time
     * meanwhile, so it comes back in step with the rest of its Music Assistant group.
     */
    fun duck(speakerPlaying: Boolean, castPlaying: Boolean, voiceBusy: Boolean): Boolean = speakerPlaying || castPlaying || voiceBusy

    /**
     * The player's name in Music Assistant: the mirror's name in Lemon Glass Panes, as Home Assistant sends it with the switch. Control
     * characters and quotes go, spaces are squeezed, at most [MAX_NAME] characters; empty gives [fallback].
     */
    fun cleanName(raw: String?, fallback: String = "Mirror"): String {
        val s = (raw ?: "").filter { it >= ' ' && it != '"' && it != '\\' }.replace(Regex("\\s+"), " ").trim().take(MAX_NAME).trim()
        return s.ifEmpty { fallback }
    }

    /** One word for /status and the switch's attributes. */
    fun state(v: View): String = when {
        !v.on -> "off"
        v.failed -> "failed"
        !v.started -> "starting"
        else -> when (v.phase) {
            "PLAYING" -> "playing"
            "READY" -> if (v.paired) "ready" else "ready_guest"
            "HELD", "PAIRING" -> "waiting_for_pairing"
            "CLOSED" -> "looking_for_music_assistant"
            else -> "connecting"                 // CONNECTING, HANDSHAKE
        }
    }

    /** The `music` block of /status (and of /esphome/music answers). [status] is the player's own line; it never holds a key. */
    fun json(v: View, status: String, server: String?, volume: Int): String =
        "{\"on\":" + v.on + ",\"state\":\"" + state(v) + "\",\"paired\":" + v.paired +
            ",\"server\":" + (if (server.isNullOrEmpty()) "null" else "\"" + AudioLogic.jsonEscape(server) + "\"") +
            ",\"volume\":" + volume.coerceIn(0, 100) + ",\"status\":\"" + AudioLogic.jsonEscape(status.take(255)) + "\"}"
}
