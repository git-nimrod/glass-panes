package com.nimrod.mirrorkiosk

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.os.Handler
import android.os.HandlerThread
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Presence from the mirror's camera, using only changes in light. No faces, no recognition.
 *
 * Nothing leaves the mirror except a few numbers. Pictures are squashed into a tiny 16 x 12 grid of
 * brightness in memory and thrown away; the grid is compared with the previous look (120 looks a minute
 * by default, 1-240 with /presence/tune?scans=).
 * If enough squares got brighter or darker, someone moved in front of the camera. A blurry or frosted
 * cover over the lens works fine for this, because only rough light and shadow matter.
 *
 * To keep the mirror smooth the camera runs at its slowest frame rate on a small picture, and it is
 * looked at much less often while a video plays (pause()/resume(), called from MainActivity).
 *
 * "someone there" = movement seen within the last "presence_hold_s" seconds (default 30). Results go to
 * Home Assistant through a webhook whenever that flips, plus a heartbeat ("report_interval_s", default 60).
 * The webhook id is never built in: it is set on the mirror (adb ... --es webhook "<id>"), and with none
 * set nothing is sent. GET /presence on port 8099 shows the same numbers and the current settings. The old face/distance fields are still in the JSON (always 0 / -1)
 * so anything reading them keeps working.
 *
 * In a dark room (PresenceDark): the change a square must make follows how bright the picture is, with two changed looks in a
 * row needed when that bar is lowered; after 10 s of a dark picture the camera is asked for its longest exposures (the frame-rate
 * range that can slow down, and full exposure compensation), and for its normal settings again once the room is lit.
 * "picture_brightness" (0-255) and "dark_room" in the JSON show it. Every frame also goes to Gestures (swipes, when switched on).
 *
 * Another presence sensor (optional, chosen in Home Assistant; capability presence_external): Home Assistant can say someone is
 * there with /presence/external?on=1, for a room too dark for the camera (a radar sensor, for example). That counts exactly as the
 * camera seeing someone (the screen lights, "someone there" holds for presence_hold_s after it says nobody). It
 * lasts EXTERNAL_MS unless Home Assistant says it again, so it can never stick on if Home Assistant goes away. Without it, the
 * camera alone decides, as before.
 */
@Suppress("DEPRECATION")      // the old Camera API is the one that works best on Android 6 with this camera chip
object Presence {
    @Volatile var state = "off"            // off | starting | running | no camera | error: ...
    @Volatile var cameras = -1             // how many cameras Android can see
    @Volatile var previewSize = ""
    @Volatile var fps = ""                 // the frame rate range the camera was told to use
    @Volatile var motion = 0.0             // share of the picture that changed in the last look (0..1)
    @Volatile var lastMotionMs = 0L
    @Volatile var present = false
    @Volatile var lastSent = ""
    @Volatile var lastFrameMs = 0L         // when the camera last handed over a picture (watchdog)
    @Volatile var cameraRestarts = 0       // times the camera was reopened after dying or going quiet
    // "someone there" as last told to the screen (PresenceLight; null = not decided yet). Arrival is told on the look that saw the
    // movement, not on the next once-a-second tick, so the screen lights with no Home Assistant round trip and no polling delay.
    @Volatile var told: Boolean? = null
    @Volatile var brightness = -1          // the picture's average brightness in the last look, 0-255 (-1 = no look yet)
    @Volatile var dark = false             // the camera is on its dark-room settings
    @Volatile var thresholdNow = 10        // the change a square had to make in the last look
    private val darkMode = PresenceDark.Mode()
    private var streak = 0                 // changed looks in a row
    /** Movement seen while nobody was there that did not reach the head line ("only notice something tall"): a pet, most likely. */
    @Volatile var lowIgnored = 0; private set
    private var zoneKey = ""; private var zoneMask: BooleanArray? = null; private var zoneHeights = IntArray(0); private var zoneCount = 1

    /** The margins the owner set (PresenceZone), from the settings. */
    fun zone(c: Context): PresenceZone.Zone = Kiosk.prefs(c).let {
        PresenceZone.Zone(it.getInt("zone_floor", 0), it.getInt("zone_top", 0), it.getInt("zone_left", 0), it.getInt("zone_right", 0))
    }

    /** The head line gesture setup measured (thousandths of the picture's height from the top), 0 = never measured. */
    fun headLine(c: Context): Int = Kiosk.prefs(c).getInt("pose_head_pm", 0)

    /** The mask for a [gw] x [gh] grid with the saved margins and camera turn, or null when no margin is set. */
    fun maskFor(c: Context, gw: Int, gh: Int): BooleanArray? {
        val z = zone(c)
        return if (z.any) PresenceZone.mask(z, gw, gh, Kiosk.prefs(c).getInt("gesture_rot", 270)) else null
    }
    private var presentSinceMs = 0L        // when "someone there" last turned on (0 = nobody)
    @Volatile private var externalUntil = 0L  // Home Assistant's own presence sensor says someone is there until then (0 = it does not)
    private const val EXTERNAL_MS = 15 * 60_000L

    /** Is Home Assistant's presence sensor saying someone is there right now? */
    fun externalOn(): Boolean = Kiosk.mono() < externalUntil

    /** Home Assistant's presence sensor changed (or says the same again). On counts as the camera seeing someone; off starts the
     *  usual hold, as if they had just left. */
    fun setExternal(on: Boolean) {
        val now = Kiosk.mono()
        val was = externalOn()
        if (on) {
            externalUntil = now + EXTERNAL_MS
            if (!was) { lastMotionMs = maxOf(lastMotionMs, now); Kiosk.log("presence", "someone there (Home Assistant's sensor)") }
            handler?.post { if (!present) { present = true; presentSinceMs = now; tell(true) } }
        } else {
            if (was) { externalUntil = 0L; lastMotionMs = maxOf(lastMotionMs, now); Kiosk.log("presence", "Home Assistant's sensor: nobody") }
        }
    }

    private var cam: Camera? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var texture: SurfaceTexture? = null
    private var ctx: Context? = null
    private var w = 0
    private var h = 0
    private var bufSize = 0
    private var prevGrid: IntArray? = null
    private var lastLookMs = 0L
    private var lastReportMs = 0L
    private var sentPresent = false
    @Volatile var slow = false; private set      // read by GestureProbe (test builds)
    /** Gesture research (test builds): a picture width asked for while the hand cursor runs (0 = the saved preview_w). */
    @Volatile var gestureW = 0; private set

    /** Gesture research: run the camera at [w] wide for now (0 = back to the saved size), restarting it if that changes anything. */
    fun useWidth(context: Context, w: Int) {
        if (gestureW == w) return
        gestureW = w
        restart(context)
    }
    private var failures = 0               // reopen attempts in a row without a picture arriving (for backoff)
    private var reopenPending = false

    /** Gesture setup asks for the camera's quickest frame rate while it runs, so a sweep is seen in more looks (owner, Dec 2). */
    @Volatile var fast = false; private set

    fun useFast(context: Context, on: Boolean) {
        if (fast == on) return
        fast = on
        if (thread != null) restart(context)
    }

    /** "Notice people" is on. Off, the camera may still run for swipes or a gesture setup, but nobody is ever "there". */
    private fun detecting(): Boolean = ctx?.let { Kiosk.prefs(it).getBoolean("presence", true) } ?: true

    /** Should the camera run? For presence, for swipes (which only borrow its frames), or for a gesture setup. */
    fun wanted(context: Context): Boolean = Kiosk.prefs(context).let { it.getBoolean("presence", true) || it.getBoolean("swipes", false) } || GestureSetupScreen.running()

    /** Start or stop the camera to match the settings. Call after "presence" or "swipes" changes, and round a gesture setup. */
    fun sync(context: Context) {
        if (wanted(context)) start(context) else stop()
        if (!detecting()) { lastMotionMs = 0L; present = false }
    }

    fun start(context: Context) {
        if (thread != null) return             // already on (running, starting, stalled or retrying after an error)
        ctx = context.applicationContext
        state = "starting"
        val t = HandlerThread("mirror-presence").apply { start() }
        thread = t
        val hd = Handler(t.looper)
        handler = hd
        hd.post { open() }
        hd.postDelayed(object : Runnable {                  // heartbeat + "someone there" timeout
            override fun run() { tick(); hd.postDelayed(this, 1000) }
        }, 1000)
    }

    /** Stop and start again (used after the picture size changes). Asked again at the end of the wait: with presence and swipes switched
     *  off meanwhile, or off already, the camera stays off. */
    fun restart(context: Context) {
        stop()
        Handler(android.os.Looper.getMainLooper()).postDelayed({ sync(context) }, 1500)
    }

    fun stop() {
        val t = thread ?: return
        val hd = handler
        thread = null; handler = null           // so start() right after stop() builds a fresh thread
        hd?.removeCallbacksAndMessages(null)     // drop the tick and any pending reopen
        hd?.post {
            try { cam?.setPreviewCallbackWithBuffer(null); cam?.stopPreview(); cam?.release() } catch (e: Throwable) {}
            cam = null
            texture?.release(); texture = null
            state = "off"; present = false; slow = false; prevGrid = null; failures = 0; reopenPending = false; told = null
            Kiosk.applyLight()                   // presence off: back to the level asked for
            t.quitSafely()
        }
    }

    /**
     * A video is playing: keep the camera on (so someone walking up is still noticed) but look much less
     * often ("video_scans_per_min", default 12 = every 5 s), which leaves the CPU to the video.
     */
    fun pause() { slow = true }

    fun resume() { slow = false }

    /**
     * Watchdog: the camera service can die (on Android 6 it shares a process with video playback) or simply
     * stop sending pictures. Either way: let go of the camera and open it again, waiting longer each time
     * (5 s, 15 s, 45 s ... up to 5 min) until pictures flow again.
     */
    private fun reopen(why: String) {
        if (reopenPending) return
        reopenPending = true
        try { cam?.setPreviewCallbackWithBuffer(null); cam?.stopPreview() } catch (e: Throwable) {}
        try { cam?.release() } catch (e: Throwable) {}
        cam = null
        texture?.release(); texture = null
        prevGrid = null
        state = why
        Kiosk.applyLight()                       // a camera that is not working never keeps the screen dark
        cameraRestarts++
        val wait = minOf(300000L, 5000L * Math.pow(3.0, minOf(failures, 5).toDouble()).toLong())
        failures++
        handler?.postDelayed({ reopenPending = false; if (state == why) { state = "starting"; open() } }, wait)
    }

    private fun open() {
        var c: Camera? = null
        try {
            cameras = Camera.getNumberOfCameras()
            if (cameras < 1) { state = "no camera"; return }
            // prefer a front-facing camera (the one looking out of the glass); otherwise the first one
            var id = 0
            val info = Camera.CameraInfo()
            for (i in 0 until cameras) {
                Camera.getCameraInfo(i, info)
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) { id = i; break }
            }
            c = Camera.open(id)
            val p = c.parameters
            // Motion needs only a rough picture, so a small one is used (default width 320, change it with
            // /presence/size?w=640). 4:3 shapes are preferred.
            val wantW = if (gestureW > 0) gestureW else ctx?.let { Kiosk.prefs(it).getInt("preview_w", 320) } ?: 320
            val all = p.supportedPreviewSizes
            val four3 = all.filter { it.width * 3 == it.height * 4 }
            val size = (if (four3.isNotEmpty()) four3 else all).minByOrNull { abs(it.width - wantW) }!!
            p.setPreviewSize(size.width, size.height)
            w = size.width; h = size.height
            previewSize = "${w}x$h"
            // The camera normally streams ~30 pictures a second but only ~2 are looked at. By default ask for
            // the slowest frame rate it offers (numbers are frames per second x 1000), which saves CPU and
            // memory. "preview_fps" (set with /presence/tune?fps=) picks the range whose top speed is
            // nearest to that many frames a second instead; 0 means the slowest.
            pickFps(p, dark)
            try { c.parameters = p } catch (e: Exception) { fps = "default"; /* keep the camera's own defaults */ }
            try { Camera.getCameraInfo(id, info); GestureProbe.noteCamera(id, cameras, info, c.parameters, previewSize, fps) } catch (e: Throwable) { }
            texture = SurfaceTexture(10)                  // the picture goes nowhere on screen
            c.setPreviewTexture(texture)
            bufSize = w * h * 3 / 2
            repeat(2) { c.addCallbackBuffer(ByteArray(bufSize)) }
            c.setPreviewCallbackWithBuffer { data, camera -> look(data); camera.addCallbackBuffer(data) }
            // the camera service died or the camera hit an error: callbacks arrive on this thread's looper
            c.setErrorCallback { code, _ -> reopen("camera error $code") }
            c.startPreview()
            cam = c
            lastFrameMs = Kiosk.mono()      // the frame watchdog counts from here
            state = "running"
            Kiosk.applyLight()
        } catch (e: Exception) {
            // let go of a half-opened camera, or every retry fails with "Fail to connect to camera service"
            try { c?.release() } catch (x: Throwable) {}
            if (cam === c) cam = null
            texture?.release(); texture = null
            state = "error: " + (e.message ?: e.javaClass.simpleName).replace("\"", "'")
            Kiosk.applyLight()
            handler?.postDelayed({ if (state.startsWith("error")) { state = "starting"; open() } }, 30000)
        }
    }

    /** The frame-rate range: in a dark room the one that can slow down furthest (longer exposures); otherwise "preview_fps" picks
     *  the range whose top speed is nearest to it, and 0 (the default) the slowest. */
    private fun pickFps(p: Camera.Parameters, darkRoom: Boolean) {
        val wantFps = (ctx?.let { Kiosk.prefs(it).getInt("preview_fps", 0) } ?: 0) * 1000
        val ranges = p.supportedPreviewFpsRange
        val chosen = if (darkRoom) ranges?.minWithOrNull(compareBy({ it[0] }, { -it[1] }))
                     else if (fast) ranges?.maxWithOrNull(compareBy({ it[1] }, { it[0] }))            // gesture setup: the quickest
                     else if (wantFps > 0) ranges?.minWithOrNull(compareBy({ abs(it[1] - wantFps) }, { it[0] }))
                     else ranges?.minWithOrNull(compareBy({ it[1] }, { it[0] }))
        if (chosen != null) {
            p.setPreviewFpsRange(chosen[0], chosen[1])
            fps = "${chosen[0] / 1000}-${chosen[1] / 1000}"
        }
    }

    /** Switch the camera to its dark-room settings (longest exposures, full exposure compensation) or back. Live if the camera takes
     *  it, else with the preview stopped for a moment. */
    private fun applyDark(darkRoom: Boolean) {
        val c = cam ?: return
        try {
            val p = c.parameters
            pickFps(p, darkRoom)
            if (p.maxExposureCompensation > 0) p.exposureCompensation = if (darkRoom) p.maxExposureCompensation else 0
            try { c.parameters = p }
            catch (e: RuntimeException) { c.stopPreview(); c.parameters = p; c.startPreview(); repeat(2) { c.addCallbackBuffer(ByteArray(bufSize)) } }
            dark = darkRoom
            Kiosk.log("presence", (if (darkRoom) "dark room: longer exposures, " else "room lit: normal camera, ") + "fps $fps, brightness $brightness")
        } catch (e: Exception) { Kiosk.log("presence", "dark-room settings refused: " + e.javaClass.simpleName) }
    }

    // ---- motion: compare a tiny brightness grid with the one from the last look ("scans_per_min", default 120) ----
    private fun look(data: ByteArray) {
        val now = Kiosk.mono()
        lastFrameMs = now; failures = 0
        GestureProbe.onFrame(data, w, h, now)          // gesture research recording (test builds); does nothing unless asked
        HandPose.onFrame(data, w, h)                   // gesture research hand cursor (test builds); copies a frame only when asked
        ctx?.let { c ->                                // swipes look at every frame, not only presence's looks
            // swipes get the camera's frames and the room's brightness, never "someone there" or presence's own sensitivity
            Gestures.onFrame(c, data, w, h, now, PresenceDark.threshold(brightness, Gestures.threshold(c), dark), slow)
        }
        // "Notice people" off, swipes on: the looks go on, for the room's brightness (what swipes need in the dark). Movement then stays
        // in here: nobody is "there" and the motion reading stays 0.
        val noticing = detecting()
        val prefs = ctx?.let { Kiosk.prefs(it) }
        var perMin = (prefs?.getInt("scans_per_min", 120) ?: 120).coerceIn(1, 240)
        if (slow) perMin = minOf(perMin, (prefs?.getInt("video_scans_per_min", 12) ?: 12).coerceIn(1, 240))
        if (now - lastLookMs < 60000L / perMin - 20) return        // -20 ms so a frame landing a hair early still counts
        lastLookMs = now
        val gw = 16; val gh = 12
        val grid = IntArray(gw * gh)
        val sx = w / gw; val sy = h / gh
        for (gy in 0 until gh) for (gx in 0 until gw) {
            var sum = 0; var n = 0
            var y = gy * sy
            while (y < (gy + 1) * sy) {
                var x = gx * sx
                while (x < (gx + 1) * sx) { sum += data[y * w + x].toInt() and 0xff; n++; x += 2 }
                y += 2
            }
            grid[gy * gw + gx] = if (n > 0) sum / n else 0
        }
        brightness = PresenceDark.mean(grid)
        if (darkMode.update(brightness, now)) applyDark(darkMode.dark)
        prevGrid?.let { prev ->
            // The whole room getting brighter or darker (a lamp, a cloud) shifts every square the same
            // amount; take that shift out so only parts of the picture changing differently count.
            var shift = 0
            for (i in grid.indices) shift += grid[i] - prev[i]
            shift /= grid.size
            val saved = ctx?.let { Kiosk.prefs(it).getInt("motion_thr", 10) } ?: 10
            val thr = PresenceDark.threshold(brightness, saved, dark)
            thresholdNow = thr
            // the zone: squares in a margin the owner set are left out, and the highest changed square is noted for the tall rule
            val c = ctx
            if (c != null) {
                val z = zone(c); val rot = Kiosk.prefs(c).getInt("gesture_rot", 270)
                val key = "$z|$rot"
                if (key != zoneKey) {
                    zoneKey = key
                    zoneMask = if (z.any) PresenceZone.mask(z, gw, gh, rot) else null
                    zoneHeights = PresenceZone.heights(gw, gh, rot)
                    zoneCount = maxOf(1, zoneMask?.count { it } ?: grid.size)
                }
            }
            val mask = zoneMask
            var changed = 0; var highest = -1
            for (i in grid.indices) {
                if (mask != null && !mask[i]) continue
                if (abs(grid[i] - prev[i] - shift) <= thr) continue
                changed++
                val up = zoneHeights.getOrElse(i) { -1 }
                if (up >= 0 && (highest < 0 || up < highest)) highest = up
            }
            val moved = changed.toDouble() / (if (mask != null) zoneCount else grid.size)
            motion = if (noticing) moved else 0.0
            DarkProbe.onLook(now, prev, grid, brightness, present, dark)          // test builds: the dark-room recording, numbers only
            streak = if (moved > PresenceDark.shareNeeded(saved, dark)) streak + 1 else 0
            if (noticing && streak >= PresenceDark.looksNeeded(thr, saved)) {
                // "only notice something tall": nobody there yet, and the movement stays below the head line = a pet, not an arrival
                val tall = c == null || present || !Kiosk.prefs(c).getBoolean("presence_tall", false) || PresenceZone.arrives(highest, moved, headLine(c))
                if (!tall) lowIgnored++
                else {
                    lastMotionMs = now
                    if (!present) { present = true; presentSinceMs = now; tell(true) }       // light the screen now, not on the next tick
                }
            }
        }
        prevGrid = grid
    }

    /** "someone there" flipped: with "Screen follows presence" on, the screen lights up or dims (PresenceLight). */
    private fun tell(someone: Boolean) {
        if (someone == told) return
        told = someone
        val c = ctx ?: return
        if (!Kiosk.screenFollowsPresence(c)) return
        Kiosk.applyLight(rise = someone)
        Kiosk.log("presence_screen", if (someone) "someone there: light up" else "nobody: dim")
    }

    // ---- once a second: decide "someone there", report to Home Assistant when it matters ----
    private fun tick() {
        val now = Kiosk.mono()
        // no picture for 30 s while "running" (the slowest look is every 5 s): the camera went quiet
        if (state == "running" && now - lastFrameMs > 30000) reopen("stalled")
        val holdMs = (ctx?.let { Kiosk.prefs(it).getInt("presence_hold_s", 30) } ?: 30) * 1000L
        present = detecting() && (now - lastMotionMs < holdMs || externalOn())
        if (!present) presentSinceMs = 0L else if (presentSinceMs == 0L) presentSinceMs = now
        if (state == "running") tell(present)
        val changed = present != sentPresent
        val beatMs = (ctx?.let { Kiosk.prefs(it).getInt("report_interval_s", 60) } ?: 60).coerceIn(10, 3600) * 1000L
        if ((changed && now - lastReportMs >= 2000) || now - lastReportMs >= beatMs) {
            lastReportMs = now; sentPresent = present
            report()
        }
    }

    private fun report() {
        val c = ctx ?: return
        val p = Kiosk.prefs(c)
        val id = p.getString("presence_webhook", "") ?: ""
        if (id.isEmpty()) { lastSent = "no webhook set"; return }
        // Home Assistant is the host the mirror page is loaded from.
        val page = p.getString("url", "") ?: ""
        val base = try { URL(page).let { "${it.protocol}://${it.host}" + (if (it.port > 0) ":${it.port}" else "") } }
                   catch (e: Exception) { lastSent = "no page address set"; return }
        val body = json()
        thread(isDaemon = true) {
            try {
                val conn = URL("$base/api/webhook/$id").openConnection() as HttpURLConnection
                conn.requestMethod = "POST"; conn.doOutput = true
                conn.connectTimeout = 4000; conn.readTimeout = 4000
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                lastSent = "HTTP " + conn.responseCode
                conn.disconnect()
            } catch (e: Exception) { lastSent = "failed: " + (e.message ?: "").replace("\"", "'") }
        }
    }

    /** The settings that can be changed with /presence/tune (and the one on/off switch), for /status and /presence. */
    fun settingsJson(): String {
        val p = ctx?.let { Kiosk.prefs(it) } ?: return "{}"
        return "{\"enabled\":${p.getBoolean("presence", true)}," +
            "\"scans_per_min\":${p.getInt("scans_per_min", 120)}," +
            "\"video_scans_per_min\":${p.getInt("video_scans_per_min", 12)}," +
            "\"hold_s\":${p.getInt("presence_hold_s", 30)}," +
            "\"threshold\":${p.getInt("motion_thr", 10)}," +
            "\"preview_w\":${p.getInt("preview_w", 320)}," +
            "\"preview_fps\":${p.getInt("preview_fps", 0)}," +
            "\"report_interval_s\":${p.getInt("report_interval_s", 60)}," +
            "\"webhook_set\":${(p.getString("presence_webhook", "") ?: "").isNotEmpty()}," +
            "\"screen_follows\":${p.getBoolean("presence_screen", false)}," +
            "\"away_brightness\":${p.getInt("away_brightness", 0)}," +
            "\"swipes\":${p.getBoolean("swipes", false)},\"swipe_panes\":[${Gestures.panes(ctx!!).joinToString(",") { "\"$it\"" }}]," +
            "\"zone_floor\":${p.getInt("zone_floor", 0)},\"zone_top\":${p.getInt("zone_top", 0)},\"zone_left\":${p.getInt("zone_left", 0)}," +
            "\"zone_right\":${p.getInt("zone_right", 0)},\"tall_only\":${p.getBoolean("presence_tall", false)},\"head_line\":${p.getInt("pose_head_pm", 0)}," +
            "\"low_ignored\":$lowIgnored," +
            "\"fade_ms\":${p.getInt("presence_fade_ms", 0)}}"
    }

    fun json(): String {
        val now = Kiosk.mono()
        fun ago(t: Long): Long = if (t == 0L) -1L else (now - t) / 1000
        // faces / distance / hardware_faces are kept (always empty) so Home Assistant's side keeps working
        return "{\"present\":$present,\"distance_m\":-1.0,\"faces\":0," +
            "\"motion\":${Math.round(motion * 100) / 100.0},\"seconds_since_face\":-1," +
            "\"seconds_since_motion\":${ago(lastMotionMs)},\"state\":\"$state\",\"cameras\":$cameras," +
            "\"hardware_faces\":0,\"preview\":\"$previewSize\",\"fps\":\"$fps\",\"rotation\":0," +
            "\"seconds_since_frame\":${ago(lastFrameMs)},\"camera_restarts\":$cameraRestarts," +
            "\"last_report\":\"$lastSent\",\"external\":${externalOn()},\"picture_brightness\":$brightness,\"dark_room\":$dark,\"threshold_now\":$thresholdNow," +
            "\"gestures\":${Gestures.json(ctx)},\"settings\":${settingsJson()}}"
    }
}
