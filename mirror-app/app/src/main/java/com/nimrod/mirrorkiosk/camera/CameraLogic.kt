package com.nimrod.mirrorkiosk.camera

import com.nimrod.mirrorkiosk.pane.Json
import com.nimrod.mirrorkiosk.pane.num
import com.nimrod.mirrorkiosk.pane.obj
import com.nimrod.mirrorkiosk.pane.str

/**
 * The rules of a live camera, with no Android in them (unit-tested): the messages Home Assistant's websocket wants for a camera's
 * live stream (camera/capabilities, then camera/stream as HLS), what its answers mean, when to try again, and the box the page asks
 * for. The camera player itself is CameraSession (asking for the stream) and CameraView (playing it).
 */
object CameraLogic {
    /** After a failed try: 5 s, 15 s, 30 s, then every minute. A camera that says it is off (privacy) is asked once a minute. */
    private val RETRY_MS = longArrayOf(5_000, 15_000, 30_000, 60_000)
    const val OFF_RETRY_MS = 60_000L
    /** A session that has shown no picture by now counts as failed (offline). */
    const val FIRST_FRAME_MS = 20_000L
    /** The page renews its /camera/start this often while it wants the picture; a camera nobody renewed for [LEASE_MS] stops. */
    const val LEASE_MS = 12_000L

    fun retryMs(problem: String, fails: Int): Long = if (problem == "off") OFF_RETRY_MS else RETRY_MS[minOf(maxOf(fails, 0), RETRY_MS.size - 1)]

    /** A refusal or failure from Home Assistant, as the card shows it: off (switched off, privacy), offline, or error. ("web" is
     *  set by [streamStep] for a camera that offers only WebRTC.) */
    fun problemOf(code: String?, message: String?): String {
        val m = message ?: ""
        val both = (code ?: "") + " " + m
        if (Regex("camera is off|turned off|privacy", RegexOption.IGNORE_CASE).containsMatchIn(m)) return "off"
        if (Regex("unavailable|not.?found|offline|timed? ?out|not_connected|disconnected", RegexOption.IGNORE_CASE).containsMatchIn(both)) return "offline"
        return "error"
    }

    private val ENTITY = Regex("^camera\\.[a-z0-9_]+$")
    fun validEntity(e: String?): Boolean = e != null && ENTITY.matches(e)

    data class Box(val x: Int, val y: Int, val w: Int, val h: Int)

    /** The box from /camera/start's x, y, w, h (screen pixels), kept on the screen. null = missing or too small to show anything. */
    fun box(p: Map<String, String>, screenW: Int, screenH: Int): Box? {
        val x = p["x"]?.toIntOrNull() ?: return null
        val y = p["y"]?.toIntOrNull() ?: return null
        val w = p["w"]?.toIntOrNull() ?: return null
        val h = p["h"]?.toIntOrNull() ?: return null
        if (w < 16 || h < 16) return null
        val cw = minOf(w, maxOf(screenW, 16)); val ch = minOf(h, maxOf(screenH, 16))
        return Box(x.coerceIn(-cw, maxOf(screenW, 0)), y.coerceIn(-ch, maxOf(screenH, 0)), cw, ch)
    }

    /** "contain": the size the picture takes inside the box, keeping its shape. */
    fun containSize(boxW: Int, boxH: Int, videoW: Int, videoH: Int): Pair<Int, Int> {
        if (videoW <= 0 || videoH <= 0 || boxW <= 0 || boxH <= 0) return boxW to boxH
        val k = minOf(boxW.toDouble() / videoW, boxH.toDouble() / videoH)
        return Math.round(videoW * k).toInt() to Math.round(videoH * k).toInt()
    }

    /** "cover": the size the picture is drawn at so it fills the box (the parts outside are cut off), keeping its shape. */
    fun coverSize(boxW: Int, boxH: Int, videoW: Int, videoH: Int): Pair<Int, Int> {
        if (videoW <= 0 || videoH <= 0 || boxW <= 0 || boxH <= 0) return boxW to boxH
        val k = maxOf(boxW.toDouble() / videoW, boxH.toDouble() / videoH)
        return Math.round(videoW * k).toInt() to Math.round(videoH * k).toInt()
    }

    // ---------------------------------------------------------------- messages to Home Assistant

    fun authMsg(token: String): String = Json.write(mapOf("type" to "auth", "access_token" to token))
    /** Which streams the camera offers (frontend_stream_types: "hls", "web_rtc"). */
    fun capabilitiesMsg(id: Int, entity: String): String = Json.write(mapOf("id" to id, "type" to "camera/capabilities", "entity_id" to entity))
    /** The address of the camera's HLS stream (Home Assistant starts it, and keeps it going while it is read). */
    fun streamMsg(id: Int, entity: String): String = Json.write(mapOf("id" to id, "type" to "camera/stream", "entity_id" to entity, "format" to "hls"))

    // ---------------------------------------------------------------- what comes back

    sealed class Step {
        object AskHls : Step()
        data class Play(val url: String) : Step()
        data class Failed(val problem: String, val why: String) : Step()
    }

    /** The next step after a websocket result: id 1 answers camera/capabilities, id 2 answers camera/stream. */
    fun streamStep(m: Map<String, Any?>): Step? {
        val id = (m.num("id") ?: -1.0).toInt()
        if (id != 1 && id != 2) return null
        if (m["success"] != true) {
            val err = m["error"].obj()
            return Step.Failed(problemOf(err.str("code"), err.str("message")), err.str("message") ?: err.str("code") ?: "refused")
        }
        val r = m["result"].obj()
        if (id == 1) {
            val types = (r["frontend_stream_types"] as? List<*>)?.filterIsInstance<String>() ?: emptyList()
            return if ("hls" in types) Step.AskHls
                else if ("web_rtc" in types) Step.Failed("web", "this camera only offers WebRTC")
                else Step.Failed("error", "this camera offers no live stream")
        }
        val url = r.str("url") ?: return Step.Failed("error", "Home Assistant gave no stream address")
        return Step.Play(url)
    }

    /** /status `camera`: { "entity": ..., "state": ... } (the entity is null when no camera is playing). */
    fun statusJson(entity: String?, state: String): String = Json.write(mapOf("entity" to entity, "state" to state))
}
