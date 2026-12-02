package com.nimrod.mirrorkiosk

import com.nimrod.mirrorkiosk.pane.Json
import com.nimrod.mirrorkiosk.pane.num
import com.nimrod.mirrorkiosk.pane.obj
import com.nimrod.mirrorkiosk.pane.str
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Casting to the mirror, the parts with no Android in them (so they are unit-tested): FCast's wire format and what the mirror plays.
 *
 * FCast (FUTO's open casting protocol, docs.fcast.org, protocol v3) is how phone apps such as Grayjay send a video to a screen: not
 * Chromecast (Google's receiver is proprietary and needs Play Services). The sender hands over a LINK, never the video itself, and the
 * mirror fetches and plays it, then reports where it is so the phone can pause, seek and stop. Screen mirroring (FCast v4: TLS 1.3 and
 * WebRTC) is not offered: Android 6 has neither.
 *
 * Wire format (v3): TCP port 46899; every packet is a 4-byte little-endian length (counting the opcode byte and the body), a 1-byte
 * opcode, and a UTF-8 JSON body (none for a bare opcode: length 1). At most 32000 bytes. On connecting, each side sends Version, then
 * (v3) Initial.
 */
object CastLogic {
    const val PORT = 46899
    const val VERSION = 3
    const val MAX_SIZE = 32_000
    const val SERVICE_TYPE = "_fcast._tcp"

    // opcodes (protocol v3)
    const val PLAY = 1; const val PAUSE = 2; const val RESUME = 3; const val STOP = 4; const val SEEK = 5
    const val PLAYBACK_UPDATE = 6; const val VOLUME_UPDATE = 7; const val SET_VOLUME = 8; const val PLAYBACK_ERROR = 9
    const val SET_SPEED = 10; const val VERSION_MSG = 11; const val PING = 12; const val PONG = 13; const val INITIAL = 14
    const val PLAY_UPDATE = 15

    // playback states as FCast numbers them
    const val IDLE = 0; const val PLAYING = 1; const val PAUSED = 2

    class Packet(val opcode: Int, val body: String?)

    /** One packet as bytes. */
    fun encode(opcode: Int, body: String? = null): ByteArray {
        val json = body?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        val size = 1 + json.size
        require(size <= MAX_SIZE) { "packet too big" }
        val out = ByteArrayOutputStream(4 + size)
        out.write(size and 0xff); out.write((size shr 8) and 0xff); out.write((size shr 16) and 0xff); out.write((size ushr 24) and 0xff)
        out.write(opcode)
        out.write(json)
        return out.toByteArray()
    }

    /** The next packet from [input], or null at the end of the connection. Throws on a broken or too big packet. */
    fun read(input: InputStream): Packet? {
        val head = ByteArray(5)
        if (!readFully(input, head, 5)) return null
        val size = (head[0].toInt() and 0xff) or ((head[1].toInt() and 0xff) shl 8) or ((head[2].toInt() and 0xff) shl 16) or ((head[3].toInt() and 0xff) shl 24)
        if (size < 1 || size > MAX_SIZE) throw IllegalArgumentException("bad packet size $size")
        val opcode = head[4].toInt() and 0xff
        if (size == 1) return Packet(opcode, null)
        val body = ByteArray(size - 1)
        if (!readFully(input, body, body.size)) return null
        return Packet(opcode, String(body, Charsets.UTF_8))
    }

    private fun readFully(input: InputStream, buf: ByteArray, n: Int): Boolean {
        var got = 0
        while (got < n) {
            val r = input.read(buf, got, n - got)
            if (r < 0) return false
            got += r
        }
        return true
    }

    /** What the mirror is asked to play, from FCast's PlayMessage or Home Assistant's /cast/play. [mime] tells the player the stream's
     *  format when the address alone doesn't (DASH or HLS without an .mpd or .m3u8 ending, or a DASH manifest sent inline). */
    data class Play(val url: String, val kind: String, val title: String?, val startS: Double, val volume: Double?, val speed: Double?,
                    val mime: String? = null)

    const val DASH = "application/dash+xml"
    const val HLS = "application/x-mpegURL"
    /** An inline DASH manifest bigger than this is refused (FCast packets are at most 32 000 bytes anyway). */
    const val MAX_MANIFEST = 32_000

    /** What a link with this MIME type is: video, audio or image; null for what the mirror does not play (playlists, JSON). */
    fun kindOf(container: String?, url: String): String? {
        val c = (container ?: "").lowercase().substringBefore(';').trim()
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            c.startsWith("video/") || c == "application/vnd.apple.mpegurl" || c == "application/x-mpegurl" || c == DASH -> "video"
            c.startsWith("audio/") -> "audio"
            c.startsWith("image/") -> "image"
            c == "application/json" -> null
            c.isEmpty() || c == "application/octet-stream" -> when {
                url.lowercase().startsWith("rtsp://") -> "video"
                Regex("\\.(mp4|m4v|mov|webm|mkv|ts|m3u8|mpd)$").containsMatchIn(path) -> "video"
                Regex("\\.(mp3|m4a|aac|ogg|opus|flac|wav)$").containsMatchIn(path) -> "audio"
                Regex("\\.(jpe?g|png|gif|webp|bmp)$").containsMatchIn(path) -> "image"
                else -> "video"
            }
            else -> null
        }
    }

    /** The format to hand the player for this MIME type, when it is a streaming manifest (DASH or HLS); null lets the player go by the address. */
    fun mimeOf(container: String?): String? {
        val c = (container ?: "").lowercase().substringBefore(';').trim()
        return when (c) {
            DASH -> DASH
            "application/vnd.apple.mpegurl", "application/x-mpegurl" -> HLS
            else -> null
        }
    }

    /** A DASH manifest sent inside the play message (Grayjay does this), as a data: address the player reads it from. Percent-encoded by
     *  hand: java.util.Base64 needs Android 8, and URLEncoder turns spaces into '+', which a data: address keeps as '+'. */
    fun manifestAddress(manifest: String): String {
        val out = StringBuilder("data:$DASH,")
        for (b in manifest.toByteArray(Charsets.UTF_8)) {
            val ch = b.toInt() and 0xff
            if ((ch in 'a'.code..'z'.code) || (ch in 'A'.code..'Z'.code) || (ch in '0'.code..'9'.code) || ch == '-'.code || ch == '_'.code ||
                ch == '.'.code || ch == '~'.code) out.append(ch.toChar())
            else out.append('%').append("0123456789ABCDEF"[ch shr 4]).append("0123456789ABCDEF"[ch and 15])
        }
        return out.toString()
    }

    /** A link the mirror may open: http, https or rtsp only (no file:, content: or anything that reaches into the mirror itself). */
    fun urlProblem(url: String?): String? {
        if (url.isNullOrBlank()) return "no address to play"
        if (url.length > 4000) return "that address is too long"
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://") && !lower.startsWith("rtsp://"))
            return "only http, https and rtsp addresses can be played"
        val host = lower.substringAfter("://").substringBefore('/').substringBefore('?').substringAfterLast('@').substringBefore(':')
        if (host == "127.0.0.1" || host == "localhost" || host == "0.0.0.0" || host.startsWith("[::1]") || host == "::1")
            return "the mirror does not play its own addresses"
        return null
    }

    /**
     * Why something would not play, in words a person can act on, from Media3's error code name (PlaybackException.errorCodeName). The
     * code stays in brackets for anyone reading the diary. Never the address: it can hold a camera's password. A camera refusing the
     * login looks the same as one that cannot be reached (Media3 says only "IO unspecified" for both), so the rtsp line names both.
     */
    fun failReason(code: String, url: String?): String {
        val rtsp = url?.lowercase()?.startsWith("rtsp://") == true
        val why = when {
            rtsp && code.startsWith("ERROR_CODE_IO_") ->
                "the camera could not be reached or refused the login (check the address, the camera's user and password, and that it is not in privacy mode)"
            code == "ERROR_CODE_IO_BAD_HTTP_STATUS" || code == "ERROR_CODE_IO_FILE_NOT_FOUND" || code == "ERROR_CODE_IO_NO_PERMISSION" ->
                "the address answered with an error (it may be wrong, gone, or need a login)"
            code == "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED" || code == "ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT" ->
                "the address could not be reached from the mirror"
            code.startsWith("ERROR_CODE_PARSING_") || code.startsWith("ERROR_CODE_DECOD") ->
                "the mirror cannot play this format"
            else -> "it would not play"
        }
        return "$why ($code)"
    }

    /** FCast's PlayMessage: { container, url?, content?, time?, volume?, speed?, headers?, metadata?: { title? } }. Pair(play, problem). */
    fun parsePlay(body: String?): Pair<Play?, String?> {
        val m = try { Json.parse(body ?: "{}").obj() } catch (e: Exception) { return null to "that play message is not JSON" }
        val url = m.str("url")
        val content = m.str("content")
        val container = m.str("container")
        val title = m["metadata"].obj().str("title")?.take(120)
        val startS = (m.num("time") ?: 0.0).coerceAtLeast(0.0)
        if (url == null && content != null) {
            // only a DASH manifest can be played from sent content: its segments are full addresses. A sent HLS playlist usually isn't.
            if (mimeOf(container) != DASH) return null to "the mirror plays sent content only when it is a DASH manifest"
            if (content.length > MAX_MANIFEST) return null to "that DASH manifest is too big"
            if (!content.contains("<MPD", ignoreCase = true)) return null to "that isn't a DASH manifest"
            return Play(manifestAddress(content), "video", title, startS, m.num("volume")?.coerceIn(0.0, 1.0), m.num("speed"), DASH) to null
        }
        urlProblem(url)?.let { return null to it }
        val kind = kindOf(container, url!!) ?: return null to "the mirror can't play ${container ?: "that"}"
        return Play(url, kind, title, startS, m.num("volume")?.coerceIn(0.0, 1.0), m.num("speed"), mimeOf(container)) to null
    }

    /** FCast's SeekMessage { time } in seconds, or null. */
    fun parseSeek(body: String?): Double? = try { Json.parse(body ?: "{}").obj().num("time")?.coerceAtLeast(0.0) } catch (e: Exception) { null }

    /** FCast's SetVolumeMessage { volume } 0-1, or null. */
    fun parseVolume(body: String?): Double? = try { Json.parse(body ?: "{}").obj().num("volume")?.coerceIn(0.0, 1.0) } catch (e: Exception) { null }

    /** FCast's SetSpeedMessage { speed }, kept between a quarter and four times. */
    fun parseSpeed(body: String?): Double? = try { Json.parse(body ?: "{}").obj().num("speed")?.coerceIn(0.25, 4.0) } catch (e: Exception) { null }

    fun versionBody(): String = "{\"version\":$VERSION}"

    fun initialBody(name: String, appVersion: String): String =
        "{\"displayName\":" + q(name) + ",\"appName\":\"Lemon Glass Panes\",\"appVersion\":" + q(appVersion) + "}"

    /** PlaybackUpdateMessage: generationTime (ms), state, time, duration (s), speed. */
    fun playbackUpdate(nowMs: Long, state: Int, timeS: Double, durationS: Double, speed: Double): String =
        "{\"generationTime\":$nowMs,\"state\":$state,\"time\":${num(timeS)},\"duration\":${num(durationS)},\"speed\":${num(speed)}}"

    fun volumeUpdate(nowMs: Long, volume: Double): String = "{\"generationTime\":$nowMs,\"volume\":${num(volume)}}"

    fun errorBody(message: String): String = "{\"message\":" + q(message) + "}"

    /** The FCast state number for the player's state word. */
    fun stateNumber(state: String): Int = when (state) { "playing", "buffering" -> PLAYING; "paused" -> PAUSED; else -> IDLE }

    private fun num(v: Double): String = if (v.isNaN() || v.isInfinite()) "0" else String.format(java.util.Locale.ROOT, "%.3f", v)

    /** A JSON string literal. */
    fun q(s: String): String = "\"" + s.map { c ->
        when {
            c == '"' -> "\\\""; c == '\\' -> "\\\\"; c == '\n' -> "\\n"; c.code < 32 -> " "
            else -> c.toString()
        }
    }.joinToString("") + "\""
}
