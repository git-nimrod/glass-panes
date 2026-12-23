package com.nimrod.mirrorkiosk

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.URLDecoder
import java.net.Socket
import kotlin.concurrent.thread

/**
 * A tiny web server so Home Assistant can talk to the mirror (port 8099, local network only):
 *
 *   GET /status                -> JSON about the app: version, is the page loaded, brightness, uptime, presence and
 *                                 its settings, and "memory" (real RAM measurements, see Kiosk.memoryJson)
 *   GET /brightness/<0..100>   -> set brightness; /brightness/default gives control back to Android
 *   GET /rotation/<auto|portrait|portrait_reverse|landscape|landscape_reverse>
 *                              -> turn the picture (the screen is landscape-native; remembered across restarts;
 *                                 "auto" leaves it to Android). If it comes out upside down, use the other one.
 *   GET /reload                -> load the mirror page again
 *   GET /boot/screen?logo=1|0  -> the tree on the start-up screen on or off (remembered; the loading bar stays). No logo= just reads it
 *   Until the mirror is paired (no control key yet), the home network may call only /pair and /status; the rest says 403.
 *   GET /pair?code=482913&url=&token=&key= -> set the mirror up from the code on its screen (only while it is not set up, or after
 *                                 adb ... --es pair 1). ?check=1 only says whether the code is right. See PairLogic.kt.
 *   GET /display/fix          -> run the display clean-up again (turns off Qualcomm CABL/PP)
 *   GET /presence              -> camera presence: someone there? (from changes in light only, see Presence.kt)
 *   GET /presence/on | /off    -> turn the camera presence on or off (remembered across restarts)
 *   GET /presence/external?on=1|0 -> Home Assistant's own presence sensor says someone is there (counts like the camera; 15 min unless repeated)
 *   GET /gesture               -> swipe-between-panes status (Gestures.kt)
 *   GET /gesture/swipes?on=1&panes=a,b -> swipes on/off (remembered) and the panes they step through (empty = all)
 *   GET /gesture/tune?arms=1&hands=1&sensitivity=normal&rot=270&mirror=0 -> swipe tuning and how the camera picture is turned
 *   GET /gesture/setup?start=1|stop=1|forget=1 -> the guided gesture setup on the mirror's own screen (GestureSetupScreen.kt)
 *   GET /presence/tune?scans=120&hold=30&thr=10 -> looks per minute (1-240) / seconds to stay "present"
 *                                 after movement (5-600) / how big a brightness change counts (2-60, lower = more
 *                                 sensitive). &vscans=12 is the looks per minute while a video plays, &fps=0 the
 *                                 camera frame rate (0 = the slowest it offers, otherwise 1-30), &report=60 the
 *                                 seconds between "still here" messages to Home Assistant (10-3600). Any can be
 *                                 left out; the camera picks up fps on its next start (/presence/off, /presence/on).
 *                                 &screen=1 makes the screen follow presence on the mirror itself, dimming to
 *                                 &away=<0-100> while nobody is there (PresenceLight; capability presence_screen);
 *                                 &fade=<0-3000> ms for the light to rise when someone walks up (Home Assistant sends it).
 *   GET /presence/size?w=640   -> camera picture width (default 320; bigger uses more CPU)
 *   GET /log                   -> the mirror's diary of what it did (kept in a file, so it survives a power cycle). ?boot=previous
 *                                 (or current, or a number, default all kept) and ?since=<n> to skip the first n
 *   GET /audio                 -> the audio player: state, volume, title, artist, position (see AudioPlayer.kt)
 *   GET /audio/play?url=<http(s) address>&title=&artist=&volume=0-100&start=<seconds>  -> play a stream through the mirror's speaker
 *   GET /audio/pause | /audio/resume | /audio/stop
 *   GET /audio/seek?s=<seconds> | /audio/volume?v=0-100   (the volume is remembered across restarts)
 *   GET /bluetooth/test?seconds=5 -> turns Bluetooth on if needed, listens for 1-15 seconds and reports COUNTS of nearby advertisements
 *                                 (no addresses or names are kept), then switches Bluetooth off again if the test turned it on.
 *                                 Needs: adb shell pm grant com.nimrod.mirrorkiosk android.permission.ACCESS_COARSE_LOCATION
 *   GET /mic/test?seconds=3    -> listens for 1-10 seconds and reports how loud it was (numbers only: nothing is recorded or sent).
 *                                 Needs: adb shell pm grant com.nimrod.mirrorkiosk android.permission.RECORD_AUDIO
 *   Bluetooth proxy, voice and wake word (app 0.13.0): an ESPHome-style server on port 6053 for Home Assistant (EspServer.kt).
 *   All OFF by default; Home Assistant's Glass Panes switches call these:
 *   GET /esphome               -> the state (switches, encryption, counts; never a key, an address or audio)
 *   GET /esphome/bt/on | /off  -> Bluetooth proxy     GET /esphome/voice/on | /off -> voice     GET /esphome/wake/on | /off -> wake word
 *   GET /music                 -> the Music Assistant player (MusicPlayer; never a key or token)
 *   GET /music/on[?name=] | /music/off -> switch it (off by default); name = what Music Assistant lists it as
 *   GET /esphome/lock/on | /off -> accept 6053 only from the paired Home Assistant host (default on)
 *   GET /esphome/key/forget    -> forget the encryption key Home Assistant handed over (it hands over a new one on its next connection)
 *   GET /voice/test?source=vr|vc|mic&aec=0|1 -> start one voice turn now (the source and aec choices are remembered)
 *   GET /voice/timer/stop -> stop a finished voice timer's ring ({"ok":true,"was_ringing":true|false})
 *   GET /wake/selftest         -> run the bundled test sound through each wake-word model (no mic) and compare with a PC's answers
 *   GET /wakeword              -> the custom wake word, if any (CustomWake.kt; capability custom_wake_word)
 *   POST /wakeword/custom?phrase=Hey%20Mirror&cutoff=0.97&window=5&language=en&sha256=<hex> -> body = a microWakeWord .tflite model,
 *                                 sent by Home Assistant with the control key. Checked, kept, and listed as the wake word "custom".
 *   GET /wakeword/custom/forget -> remove it again (the mirror goes back to Okay Nabu if it was listening for it)
 *   GET /recovery              -> the settings for getting unstuck and for the "still alive" messages
 *   GET /recovery/tune?load_timeout=90&restart_after=15&reload_hours=0&alive_report=60 -> change them (ranges in Recovery.kt)
 *   GET /update                -> the self-updater: can this mirror install updates by itself, what it is doing (AppUpdate.kt)
 *   POST /update/install?sha256=<hex> -> body = a newer APK of this app, sent by Home Assistant. Installed only when the hash matches,
 *                                 it is this app, newer, and signed with the same key as the installed one (UpdateLogic.kt). Needs the
 *                                 control key, and only works when the app is built into the image (the 2AO image from mirror-android-3 on).
 *   GET /engine                -> the browser engine's two memory switches (EngineConfig.kt)
 *   GET /engine/tune?gpu_process=0|1&crash_helper=0|1&image_cache=4..32&image_expire_s=5..60&back_cache=0|1&frame_rate=15..60&restart=1
 *                                 -> change them (0 = Firefox's own value); they apply at the next app start (restart=1 does that now)
 *   GET /engine/minimize       -> ask the engine to free what it can now (caches, decoded pictures, unused script memory)
 *   GET /renderer              -> "web" (default) or "native", and what the native renderer is doing
 *   GET /renderer?mode=native|web&restart=1 -> switch it (applies at the next start; restart=1 does that now)
 *
 * If you set an API key (adb ... --es key "something"), every call from another device needs ?key=something.
 * Calls from the mirror itself (the page running inside this app) never need it.
 * It also holds a CPU wake lock so the board keeps listening even if the screen is dimmed.
 */
class ControlService : Service() {

    private var serverThread: Thread? = null
    @Volatile private var running = false
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Kiosk.init(this)
        AudioPlayer.init(this)
        SpeakerBass.keep(this)                    // a Gen 1's speakers with their bass; a restart of the mirror forgets it
        if (!running) start()
        return START_STICKY            // Android restarts us if we get killed
    }

    override fun onDestroy() {
        running = false
        AudioPlayer.stop()
        MusicPlayer.shutdown()
        Presence.stop()
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun start() {
        running = true
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mirrorkiosk:control").apply {
            setReferenceCounted(false)
            acquire()
        }
        serverThread = thread(name = "mirror-control-http", isDaemon = true) { serve() }
        Presence.sync(this)                       // the camera: for presence, or for swipes alone
        EspServer.init(this)                      // starts nothing unless a switch is on
        MusicPlayer.init(this)                    // the Music Assistant player: nothing unless switched on (after EspServer: it runs the server)
        CastServer.start(this)                    // casting from phones: nothing unless switched on (setting "fcast")
        AppUpdate.watchHealth(this)               // a new version that keeps falling over goes back to the last good one
        Screen.watch(this)                        // Android's screen on/off: wake flags back on, and /events hears every change (#63)
    }

    private fun serve() {
        while (running) {
            try {
                ServerSocket(Kiosk.PORT).use { server ->
                    if (Kiosk.boot.reach(BootTimeline.Step.SERVER)) Kiosk.log("server_up", "port " + Kiosk.PORT)
                    while (running) {
                        val client = server.accept()
                        // at most a few requests at once, so a flood of connections cannot exhaust the app's memory or threads
                        if (!slots.tryAcquire()) { try { client.close() } catch (e: Exception) { }; continue }
                        thread(isDaemon = true) { try { handle(client) } finally { slots.release() } }
                    }
                }
            } catch (e: Exception) {
                // Port busy or network hiccup: wait a bit and try to listen again.
                try { Thread.sleep(5000) } catch (ie: InterruptedException) { /* stopping */ }
            }
        }
    }

    private val slots = java.util.concurrent.Semaphore(8)
    /** What GET /events watches: values already in memory (Events.kt). */
    private val events = Events({
        mapOf(
            "presence" to listOf(Presence.present, Presence.state),
            "audio" to listOf(AudioPlayer.state, AudioPlayer.volume, AudioPlayer.title, AudioPlayer.artist, AudioPlayer.error),
            "screen" to listOf(CastPlayer.state, CastPlayer.kind, CastPlayer.title, CastPlayer.error, Screen.isOn(this), Screen.changes),
            "page" to listOf(Kiosk.pageOk, Kiosk.shownPane),
        )
    })
    private val MAX_LINE = 4096
    private val MAX_HEADERS = 64
    /** The web page origin allowed to read this request's answer (one value per request thread). */
    private val allowOrigin = ThreadLocal<String>()

    /**
     * One line of the request, at most MAX_LINE characters (null at the end of the stream or if the line is too long). Read byte by byte
     * from the raw stream (request lines and headers are plain ASCII), so that an upload's body (POST /update/install) is still
     * untouched in the same stream afterwards.
     */
    private fun boundedLine(r: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = r.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length >= MAX_LINE) return null
            sb.append((c and 0xff).toChar())
        }
    }

    /** Where the player page lives (scheme://host:port of the saved page address); "" when no page is set. */
    private fun pageOrigin(): String {
        val url = Kiosk.prefs(this).getString("url", "") ?: ""
        return try { val u = java.net.URI(url); if (u.scheme == null || u.host == null) "" else u.scheme + "://" + u.host + (if (u.port > 0) ":" + u.port else "") } catch (e: Exception) { "" }
    }

    private fun handle(sock: Socket) {
        try {
            sock.use { s ->
                s.soTimeout = 5000
                val reader = BufferedInputStream(s.getInputStream(), 64 * 1024)
                val first = boundedLine(reader) ?: return
                var origin = ""
                var host = ""
                var headerKey = ""
                var headerToken = ""
                var contentLength = -1L
                for (i in 0 until MAX_HEADERS) {                // read the headers (bounded); only Origin, Host and Content-Length matter
                    val line = boundedLine(reader) ?: return
                    if (line.isEmpty()) break
                    if (line.startsWith("origin:", ignoreCase = true)) origin = line.substringAfter(':').trim()
                    if (line.startsWith("host:", ignoreCase = true)) host = line.substringAfter(':').trim()
                    // the key (and on /pair the login) in headers, so they stay out of the address (integration 1.4 on)
                    if (line.startsWith("x-glass-panes-key:", ignoreCase = true)) headerKey = line.substringAfter(':').trim()
                    if (line.startsWith("x-glass-panes-token:", ignoreCase = true)) headerToken = line.substringAfter(':').trim()
                    if (line.startsWith("content-length:", ignoreCase = true)) contentLength = line.substringAfter(':').trim().toLongOrNull() ?: -1L
                }
                val method = first.substringBefore(' ')
                // A web page from another site, opened in any browser on the home network, must not be able to drive the mirror.
                // Requests with no Origin (Home Assistant, curl, a typed address) and from the player's own page are fine.
                // On the mirror itself, a page from another site (an iframe card on a dashboard) is refused too, "null" origins included.
                val local = s.inetAddress?.isLoopbackAddress == true
                // A web page whose own name was pointed at the mirror (DNS rebinding) sends that name as the Host: refused.
                if (!Origins.hostOk(host)) {
                    reply(s, 403, """{"ok":false,"error":"not allowed from this address name"}""")
                    return
                }
                if (origin.isNotEmpty() && origin != pageOrigin() && (origin != "null" || local)) {
                    reply(s, 403, """{"ok":false,"error":"not allowed from this web page"}""")
                    return
                }
                allowOrigin.set(if (origin.isNotEmpty() && origin == pageOrigin()) origin else "")
                val target = first.split(" ").getOrElse(1) { "/" }
                val path = target.substringBefore('?')
                val query = target.substringAfter('?', "")
                RequestCount.note(path, Kiosk.mono())          // /status `requests`: how often Home Assistant asks, per path

                val wantedKey = Kiosk.prefs(this).getString("key", "") ?: ""
                val fromThisDevice = local
                val givenKey = headerKey.ifEmpty { null } ?: query.split("&").map { it.split("=", limit = 2) }
                    .firstOrNull { it[0] == "key" }?.getOrNull(1)
                    ?.let { try { URLDecoder.decode(it, "UTF-8") } catch (e: Exception) { it } } ?: ""
                // compared in constant time, so the key cannot be guessed a character at a time
                val keyOk = java.security.MessageDigest.isEqual(wantedKey.toByteArray(Charsets.UTF_8), givenKey.toByteArray(Charsets.UTF_8))
                // /pair has its own credential (the code on the screen); the mirror's own page needs no key (Origins.localNeedsKey)
                if (wantedKey.isNotEmpty() && !keyOk && path != "/pair" && (!fromThisDevice || Origins.localNeedsKey(path, origin, pageOrigin()))) {
                    reply(s, 403, """{"ok":false,"error":"bad key"}""")
                    return
                }
                // Not paired yet, so there is no key to ask for: the home network may only pair it and read its status.
                if (wantedKey.isEmpty() && !fromThisDevice && !PairLogic.openBeforePairing(path)) {
                    reply(s, 403, """{"ok":false,"error":"this mirror is not paired yet: pair it from Home Assistant first"}""")
                    return
                }

                if (method != "GET" && !(method == "POST" && (path == "/update/install" || path == "/wakeword/custom"))) {
                    reply(s, 405, """{"ok":false,"error":"only GET (and POST for /update/install and /wakeword/custom)"}""")
                    return
                }

                when {
                    path == "/update/install" -> {
                        // Only Home Assistant, with the control key, may send an update: never the page on the mirror, never a browser.
                        if (method != "POST") reply(s, 405, """{"ok":false,"error":"send the file with POST"}""")
                        else if (wantedKey.isEmpty()) reply(s, 403, """{"ok":false,"error":"this mirror has no control key yet; pair it first"}""")
                        else if (fromThisDevice || origin.isNotEmpty()) reply(s, 403, """{"ok":false,"error":"updates come only from Home Assistant"}""")
                        else {
                            s.soTimeout = 30_000          // a slow Wi-Fi may pause; each read may wait this long
                            val problem = AppUpdate.receive(this, reader, contentLength, params(query)["sha256"])
                            if (problem != null) reply(s, 409, "{\"ok\":false,\"error\":\"" + UpdateLogic.safe(problem) + "\"}")
                            else {
                                reply(s, 200, """{"ok":true,"state":"installing","note":"the app restarts as the new version in about half a minute"}""")
                                AppUpdate.installLater(this)
                            }
                        }
                    }
                    path == "/update" -> reply(s, 200, AppUpdate.json(this))
                    path == "/update/rollback" -> {
                        // go back to the last version that ran well (or to the one built into the mirror's image)
                        val problem = AppUpdate.rollback(this, "asked for by Home Assistant")
                        if (problem == null) reply(s, 200, "{\"ok\":true,\"note\":\"going back; the app restarts\"}")
                        else reply(s, 409, "{\"ok\":false,\"error\":\"" + AudioLogic.jsonEscape(problem) + "\"}")
                    }
                    path == "/engine" -> reply(s, 200, engineJson())
                    path == "/renderer" -> {
                        // GET /renderer -> the setting and what it is doing; /renderer?mode=native|web&restart=1 -> change it (applies at the next start)
                        val mode = params(query)["mode"]
                        if (mode != null && mode != "native" && mode != "web") reply(s, 400, "{\"ok\":false,\"error\":\"mode must be native or web\"}")
                        else {
                            if (mode != null) { Kiosk.prefs(this).edit().putString("renderer", mode).putInt("native_off_for", -1).commit(); Kiosk.log("settings", "renderer " + mode) }
                            reply(s, 200, "{\"ok\":true,\"renderer\":\"" + Kiosk.renderer(this) + "\",\"native\":\"" + UpdateLogic.safe(Kiosk.activity?.nativeStatus() ?: "") + "\"}")
                            if (mode != null && params(query)["restart"] == "1") Kiosk.main.postDelayed({ Kiosk.activity?.restartForSettings("renderer changed") }, 500)
                        }
                    }
                    path == "/screen/capture" -> {
                        // Only Home Assistant (with the key) may ask: never the page on the mirror, never a web page in some browser.
                        if (fromThisDevice || origin.isNotEmpty()) reply(s, 403, """{"ok":false,"error":"only Home Assistant may ask for a picture of the screen"}""")
                        else screenCapture(s, (params(query)["scale"]?.toFloatOrNull() ?: 0.5f).coerceIn(0.25f, 1f))
                    }
                    path == "/engine/minimize" -> {
                        // the player asks for this itself after taking a heavy thing off the screen (a Home Assistant dashboard)
                        val done = Kiosk.freeEngineMemory(if (fromThisDevice) "asked by the page" else "asked over the network")
                        reply(s, 200, "{\"ok\":true,\"started\":" + done + ",\"times\":" + Kiosk.memoryFrees + "}")
                    }
                    path == "/engine/tune" -> {
                        val args = params(query)
                        val (next, problem) = EngineConfig.tune(Kiosk.engineSettings(this), args)
                        if (next == null) {
                            reply(s, 400, "{\"ok\":false,\"error\":\"" + (problem ?: "not understood") + "\"}")
                        } else {
                            Kiosk.saveEngineSettings(this, next)
                            Kiosk.log("settings", "engine " + engineJson())
                            reply(s, 200, "{\"ok\":true,\"engine\":" + engineJson() + "}")
                            if (args["restart"] == "1") Kiosk.main.postDelayed({ Kiosk.activity?.restartForSettings("engine settings changed") }, 500)
                        }
                    }
                    path == "/pair" -> pair(s, params(query) + listOfNotNull(
                        headerToken.ifEmpty { null }?.let { "token" to it }, headerKey.ifEmpty { null }?.let { "key" to it }))
                    path == "/pair/open" -> {
                        // Pair again without adb (app 1.3.1): Home Assistant, holding this mirror's key, asks it to show a new code. The code is
                        // still the credential for the pairing itself; the old login and key keep working until the new pairing replaces them.
                        if (wantedKey.isEmpty()) reply(s, 409, """{"ok":false,"error":"this mirror is not set up yet: it already shows a code"}""")
                        else if (fromThisDevice || origin.isNotEmpty()) reply(s, 403, """{"ok":false,"error":"only Home Assistant may ask for a new code"}""")
                        else {
                            Kiosk.prefs(this).edit().putBoolean("pairing", true).commit()
                            Kiosk.log("pairing_again", "asked for by Home Assistant")
                            reply(s, 200, """{"ok":true,"note":"the mirror shows a new code in a few seconds"}""")
                            Kiosk.main.postDelayed({ Kiosk.activity?.restartForSettings("pairing again: show the code") }, 500)
                        }
                    }
                    path == "/page/address" -> pageAddress(s, params(query)["origin"], wantedKey.isNotEmpty() && !fromThisDevice && origin.isEmpty())
                    path == "/" || path == "/status" -> reply(s, 200, statusJson())
                    // capability pane_fade: the web player hides the pane while the screen is dark and fades it in when it lights
                    // wait=S (up to 25) with the dark and lit it last got: answers as soon as either differs (one call per 25 s at rest)
                    path == "/light" -> {
                        val q = params(query)
                        val want = PresenceLight.waitMs(q["wait"])
                        val dark0 = q["dark"]?.let { it == "1" }
                        val lit0 = q["lit"]?.toIntOrNull()
                        val end = Kiosk.mono() + want
                        while (true) {
                            val dark = PresenceLight.now(Screen.isOn(this), Kiosk.shownBrightness(this)) == 0
                            val lit = Kiosk.litCount
                            if (dark0 == null || dark != dark0 || (lit0 != null && lit != lit0) || Kiosk.mono() >= end) {
                                reply(s, 200, PresenceLight.lightJson(dark, Kiosk.riseMs(this), lit)); break
                            }
                            // told at once when the app changes its light (applyBrightness); the look by itself is for the screen switched elsewhere
                            synchronized(Kiosk.lightChanged) { Kiosk.lightChanged.wait(PresenceLight.LIGHT_LOOK_MS) }
                        }
                    }
                    path == "/alive" -> {
                        // the player page says it is running. Only the page on the mirror itself may say so.
                        if (fromThisDevice) {
                            Kiosk.lastAliveMs = Kiosk.mono()
                            // A running page must never sit behind the loading screen (UI work belongs on the main thread).
                            Kiosk.main.post { Kiosk.activity?.pageAlive() }
                            val p = Kiosk.prefs(this)
                            if (!p.getBoolean("heartbeat", false)) p.edit().putBoolean("heartbeat", true).apply()
                            // From player 0.10.8 on, the heartbeat says which pane is showing (pane) and which was asked for (want)
                            val args = params(query)
                            if (args.containsKey("pane")) {
                                Kiosk.boot.paneTracked = true
                                val pane = args["pane"] ?: ""
                                val want = args["want"] ?: ""
                                if (pane != Kiosk.shownPane) {
                                    Kiosk.shownPane = pane
                                    Kiosk.log("pane", "showing=" + pane + " selected=" + want)
                                }
                                if (pane.isNotEmpty() && pane == want && Kiosk.boot.reach(BootTimeline.Step.PANE)) {
                                    Kiosk.log("fully_booted", Kiosk.boot.secondsToReady().toString() + " s after the app started")
                                }
                            }
                            // From player 1.2.0 on, once per pane shown: the frame rate it measured for 10 s (how much moving widgets cost)
                            args["fps"]?.toIntOrNull()?.let { fps ->
                                Kiosk.log("pane_fps", "pane=" + (args["fps_pane"] ?: "").take(60).filter { it.isLetterOrDigit() || it == '_' } +
                                    " fps=" + fps + " p95_ms=" + (args["p95"]?.toIntOrNull() ?: -1) + " worst_ms=" + (args["worst"]?.toIntOrNull() ?: -1))
                            }
                            reply(s, 200, """{"ok":true}""")
                        } else reply(s, 403, """{"ok":false,"error":"only the page on the mirror"}""")
                    }
                    path == "/frames" -> {
                        // From player 1.2.0 on, a browser box (island) for one widget has no heartbeat: it sends its frame rate here once,
                        // so a widget the native renderer can't draw is measured too (FrameWatch counts only the app's own drawing)
                        if (fromThisDevice) {
                            val args = params(query)
                            args["fps"]?.toIntOrNull()?.let { fps ->
                                Kiosk.log("island_fps", "pane=" + (args["fps_pane"] ?: "").take(60).filter { it.isLetterOrDigit() || it == '_' } +
                                    " widget=" + (args["island"] ?: "").take(64).filter { it.isLetterOrDigit() || it == '_' } +
                                    " fps=" + fps + " p95_ms=" + (args["p95"]?.toIntOrNull() ?: -1) + " worst_ms=" + (args["worst"]?.toIntOrNull() ?: -1))
                            }
                            // From app 1.2.1: an error inside a dashboard's Home Assistant frontend in a browser box (issue #34), which
                            // used to reach only adb logcat. Plain text, cut short; EventLog blanks anything that looks like a login.
                            args["error"]?.takeIf { it.isNotBlank() }?.let { err ->
                                Kiosk.log("island_error", "widget=" + (args["island"] ?: "").take(64).filter { it.isLetterOrDigit() || it == '_' } + " " + err.take(200))
                            }
                            reply(s, 200, """{"ok":true}""")
                        } else reply(s, 403, """{"ok":false,"error":"only the page on the mirror"}""")
                    }
                    path == "/log" -> {
                        val args = params(query)
                        val which = args["boot"] ?: "all"
                        val boot: Int? = when (which) {
                            "all" -> null
                            "current" -> Kiosk.bootId
                            "previous" -> Kiosk.bootId - 1
                            else -> which.toIntOrNull()
                        }
                        val since = args["since"]?.toIntOrNull() ?: 0
                        reply(s, 200, Kiosk.eventLog?.json(boot, since) ?: """{"ok":true,"count":0,"events":[]}""")
                    }
                    path == "/recovery" -> reply(s, 200, Kiosk.recoveryJson(this))
                    path == "/recovery/tune" -> {
                        val args = params(query)
                        val timeout = args["load_timeout"]?.toIntOrNull()
                        val restart = args["restart_after"]?.toIntOrNull()
                        val reload = args["reload_hours"]?.toIntOrNull()
                        val alive = args["alive_report"]?.toIntOrNull()
                        val reclaim = args["reclaim_front"]?.toIntOrNull()
                        val bad = Recovery.check(timeout, restart, reload, alive, reclaim)
                        if (bad != null) {
                            reply(s, 400, """{"ok":false,"error":"$bad"}""")
                        } else {
                            val ed = Kiosk.prefs(this).edit()
                            if (timeout != null) ed.putInt("load_timeout_s", timeout)
                            if (restart != null) ed.putInt("restart_after_min", restart)
                            if (reload != null) ed.putInt("reload_hours", reload)
                            if (alive != null) ed.putInt("alive_report_s", alive)
                            if (reclaim != null) ed.putInt("reclaim_front_s", reclaim)
                            ed.apply()
                            Kiosk.log("settings", "recovery " + Kiosk.recoveryJson(this))
                            reply(s, 200, """{"ok":true,"recovery":${Kiosk.recoveryJson(this)}}""")
                        }
                    }
                    path == "/front" -> {
                        // Bring the mirror's page back over another app's screen (a camera app that opened itself at boot, say)
                        val wasInFront = Kiosk.activity?.inFront == true
                        Kiosk.main.post { MainActivity.bringToFront(applicationContext, "asked over the network") }
                        reply(s, 200, "{\"ok\":true,\"was_in_front\":$wasInFront}")
                    }
                    path == "/reload" -> {
                        Kiosk.main.post { Kiosk.activity?.reloadPage() }
                        reply(s, 200, """{"ok":true}""")
                    }
                    path == "/video/start" -> {
                        val raw = query.split("&").map { it.split("=", limit = 2) }
                            .firstOrNull { it[0] == "url" }?.getOrNull(1)
                        val url = raw?.let { URLDecoder.decode(it, "UTF-8") }
                        val scheme = url?.substringBefore(':', "")?.lowercase()
                        if (url.isNullOrEmpty()) {
                            reply(s, 400, """{"ok":false,"error":"need ?url="}""")
                        } else if (scheme != "http" && scheme != "https") {
                            // only web addresses: never files or other apps' content on the device
                            reply(s, 400, """{"ok":false,"error":"only http and https addresses can be played"}""")
                        } else {
                            Kiosk.main.post { Kiosk.activity?.playVideo(url) }
                            reply(s, 200, """{"ok":true}""")
                        }
                    }
                    path == "/camera/start" -> {
                        val q = params(query)
                        val entity = q["entity"]
                        val dm = resources.displayMetrics
                        val box = com.nimrod.mirrorkiosk.camera.CameraLogic.box(q, dm.widthPixels, dm.heightPixels)
                        if (entity == null || !com.nimrod.mirrorkiosk.camera.CameraLogic.validEntity(entity)) {
                            reply(s, 400, """{"ok":false,"error":"need ?entity=camera.<name>"}""")
                        } else if (box == null) {
                            reply(s, 400, """{"ok":false,"error":"need x, y, w and h in screen pixels (w and h at least 16)"}""")
                        } else {
                            val label = q["label"]?.take(60)?.takeIf { it.isNotBlank() }
                            val look = com.nimrod.mirrorkiosk.camera.CameraView.Look(
                                radius = (q["radius"]?.toFloatOrNull() ?: 0f).coerceIn(0f, 400f),
                                fit = if (q["fit"] == "contain") "contain" else "cover",
                                label = label, whenOff = "none", textPx = (box.h / 14f).coerceIn(14f, 40f))
                            val done = java.util.concurrent.CountDownLatch(1)
                            var why: String? = "the app is not on screen"
                            Kiosk.main.post {
                                val a = Kiosk.activity
                                why = if (a == null) "the app is not on screen" else a.startCamera(entity, box, look)
                                done.countDown()
                            }
                            done.await(2, java.util.concurrent.TimeUnit.SECONDS)
                            val w = why
                            if (w == null) reply(s, 200, """{"ok":true}""")
                            else reply(s, 409, "{\"ok\":false,\"error\":" + com.nimrod.mirrorkiosk.pane.Json.write(w) + "}")
                        }
                    }
                    path == "/camera/stop" -> {
                        val entity = params(query)["entity"]
                        Kiosk.main.post { Kiosk.activity?.stopCamera(entity) }
                        reply(s, 200, """{"ok":true}""")
                    }
                    path == "/video/stop" -> {
                        Kiosk.main.post { Kiosk.activity?.stopVideo() }
                        reply(s, 200, """{"ok":true}""")
                    }
                    path == "/bluetooth/test" -> {
                        val seconds = params(query)["seconds"]?.let { it.toIntOrNull() } ?: BtLogic.DEFAULT_SECONDS
                        val bad = BtLogic.checkSeconds(seconds)
                        if (bad != null) reply(s, 400, """{"ok":false,"error":"$bad"}""")
                        else reply(s, 200, BtProbe.run(this, seconds))
                    }
                    path == "/mic/test" -> {
                        val seconds = params(query)["seconds"]?.let { it.toIntOrNull() } ?: MicLevel.DEFAULT_SECONDS
                        val bad = MicLevel.checkSeconds(seconds)
                        if (bad != null) reply(s, 400, """{"ok":false,"error":"$bad"}""")
                        else reply(s, 200, MicProbe.run(this, seconds))
                    }
                    path == "/esphome" -> reply(s, 200, "{\"ok\":true,\"esphome\":" + EspServer.json() + "}")
                    path.startsWith("/esphome/") -> {
                        val parts = path.removePrefix("/esphome/").split("/")
                        val on = when (parts.getOrNull(1)) { "on" -> true; "off" -> false; else -> null }
                        if (parts == listOf("key", "forget")) {
                            EspServer.forgetKey(this)
                            reply(s, 200, "{\"ok\":true,\"esphome\":" + EspServer.json() + "}")
                        } else if (parts.size != 2 || on == null || parts[0] !in setOf("bt", "voice", "wake", "lock")) {
                            reply(s, 400, """{"ok":false,"error":"use /esphome/bt/on, /esphome/voice/off, /esphome/wake/on, /esphome/lock/on and so on"}""")
                        } else {
                            when (parts[0]) {
                                "bt" -> EspServer.set(this, bt = on)
                                "voice" -> EspServer.set(this, voice = on)
                                "wake" -> EspServer.set(this, wake = on)
                                "lock" -> Kiosk.prefs(this).edit().putBoolean("esp_lock", on).apply()
                            }
                            reply(s, 200, "{\"ok\":true,\"esphome\":" + EspServer.json() + "}")
                        }
                    }
                    path == "/voice/test" -> {
                        val args = params(query)
                        val ed = Kiosk.prefs(this).edit()
                        args["source"]?.let { if (it in setOf("vr", "vc", "mic")) ed.putString("voice_source", it) }
                        args["aec"]?.let { ed.putBoolean("voice_aec", it == "1") }
                        ed.commit()
                        val problem = EspServer.testTurn()
                        if (problem == null) reply(s, 200, """{"ok":true,"note":"speak now; check /esphome for the result"}""")
                        else reply(s, 409, "{\"ok\":false,\"error\":\"" + AudioLogic.jsonEscape(problem) + "\"}")
                    }
                    path == "/voice/timer/stop" -> reply(s, 200, "{\"ok\":true,\"was_ringing\":" + EspServer.stopTimerRing() + "}")
                    path == "/wake/selftest" -> reply(s, 200, WakeWord.selftest(this))
                    path == "/wakeword" -> reply(s, 200, CustomWake.json(this))
                    path == "/wakeword/custom/forget" -> { CustomWake.forget(this); reply(s, 200, CustomWake.json(this)) }
                    path == "/wakeword/custom" -> {
                        // like an update: only Home Assistant, with the control key, may send a model (never a page, never the mirror itself)
                        if (method != "POST") reply(s, 405, """{"ok":false,"error":"send the model with POST"}""")
                        else if (wantedKey.isEmpty()) reply(s, 403, """{"ok":false,"error":"this mirror has no control key yet; pair it first"}""")
                        else if (fromThisDevice || origin.isNotEmpty()) reply(s, 403, """{"ok":false,"error":"wake words come only from Home Assistant"}""")
                        else {
                            s.soTimeout = 30_000
                            val problem = CustomWake.receive(this, reader, contentLength, params(query))
                            if (problem != null) reply(s, 409, "{\"ok\":false,\"error\":\"" + AudioLogic.jsonEscape(problem) + "\"}")
                            else reply(s, 200, CustomWake.json(this))
                        }
                    }
                    path == "/events" -> {
                        // answers when something changed, so Home Assistant need not ask every few seconds (Events.kt)
                        val q = params(query)
                        val since = Events.since(q["since"])
                        if (since == null) reply(s, 400, "{\"ok\":false,\"error\":\"since must be a number, 0 or more\"}")
                        else reply(s, 200, events.waitFor(since, Events.waitMs(q["wait"])))
                    }
                    path == "/cast" -> reply(s, 200, CastPlayer.json())
                    path == "/cast/fcast" -> {
                        val on = params(query)["on"]
                        if (on != "0" && on != "1") reply(s, 400, "{\"ok\":false,\"error\":\"on must be 0 or 1\"}")
                        else { CastServer.set(this, on == "1"); reply(s, 200, CastPlayer.json()) }
                    }
                    path == "/cast/play" -> {
                        // Home Assistant's Screen media player: a video, a song or a picture full screen, as an FCast sender would
                        val args = params(query)
                        val url = args["url"]
                        val problem = CastLogic.urlProblem(url)
                        val kind = if (problem == null) (args["kind"]?.takeIf { it in setOf("video", "audio", "image") } ?: CastLogic.kindOf(args["container"], url!!)) else null
                        if (problem != null || kind == null) reply(s, 400, "{\"ok\":false,\"error\":\"" + AudioLogic.jsonEscape(problem ?: "the mirror can't play that") + "\"}")
                        else {
                            val play = CastLogic.Play(url!!, kind, AudioLogic.cleanText(args["title"]).ifEmpty { null },
                                (args["start"]?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0), args["volume"]?.toIntOrNull()?.let { (it.coerceIn(0, 100)) / 100.0 }, null,
                                CastLogic.mimeOf(args["container"]))
                            Kiosk.main.post { CastPlayer.play(play, "home_assistant") }
                            reply(s, 200, """{"ok":true}""")
                        }
                    }
                    path == "/cast/pause" -> { Kiosk.main.post { CastPlayer.pause() }; reply(s, 200, """{"ok":true}""") }
                    path == "/cast/resume" -> { Kiosk.main.post { CastPlayer.resume() }; reply(s, 200, """{"ok":true}""") }
                    path == "/cast/stop" -> { Kiosk.main.post { CastPlayer.stop() }; reply(s, 200, """{"ok":true}""") }
                    path == "/cast/seek" -> {
                        val sec = params(query)["s"]?.toDoubleOrNull()
                        if (sec == null || sec < 0) reply(s, 400, """{"ok":false,"error":"give ?s= in seconds"}""")
                        else { Kiosk.main.post { CastPlayer.seek(sec) }; reply(s, 200, """{"ok":true}""") }
                    }
                    path == "/cast/volume" -> {
                        val v = params(query)["v"]?.toIntOrNull()
                        if (v == null || v !in 0..100) reply(s, 400, """{"ok":false,"error":"give ?v= from 0 to 100"}""")
                        else { Kiosk.main.post { CastPlayer.changeVolume(v / 100.0) }; reply(s, 200, """{"ok":true}""") }
                    }
                    path == "/music" -> reply(s, 200, "{\"ok\":true,\"music\":" + MusicPlayer.json() + "}")
                    path == "/music/on" || path == "/music/off" -> {
                        MusicPlayer.set(this, path == "/music/on", params(query)["name"])
                        reply(s, 200, "{\"ok\":true,\"music\":" + MusicPlayer.json() + "}")
                    }
                    path == "/audio" -> reply(s, 200, AudioPlayer.json())
                    path == "/audio/play" -> {
                        val args = params(query)
                        val url = args["url"]
                        val volume = args["volume"]?.toIntOrNull()
                        val problem = AudioLogic.checkUrl(url) ?: (if (args.containsKey("volume")) AudioLogic.checkVolume(volume) else null)
                        if (problem != null) {
                            reply(s, 400, """{"ok":false,"error":"${AudioLogic.jsonEscape(problem)}"}""")
                        } else {
                            val startMs = ((args["start"]?.toDoubleOrNull() ?: 0.0) * 1000).toInt().coerceAtLeast(0)
                            AudioPlayer.play(this, url!!, AudioLogic.cleanText(args["title"]), AudioLogic.cleanText(args["artist"]), volume, startMs)
                            reply(s, 200, """{"ok":true}""")
                        }
                    }
                    path == "/audio/pause" -> { AudioPlayer.pause(); reply(s, 200, """{"ok":true}""") }
                    path == "/audio/resume" -> { AudioPlayer.resume(); reply(s, 200, """{"ok":true}""") }
                    path == "/audio/stop" -> { AudioPlayer.stop(); reply(s, 200, """{"ok":true}""") }
                    path == "/audio/seek" -> {
                        val sec = params(query)["s"]?.toDoubleOrNull()
                        if (sec == null || sec < 0) reply(s, 400, """{"ok":false,"error":"use ?s= seconds from the start"}""")
                        else { AudioPlayer.seek(sec); reply(s, 200, """{"ok":true}""") }
                    }
                    path == "/audio/volume" -> {
                        val v = params(query)["v"]?.toIntOrNull()
                        val problem = AudioLogic.checkVolume(v)
                        if (problem != null) reply(s, 400, """{"ok":false,"error":"$problem"}""")
                        else { AudioPlayer.setVolume(this, v!!); reply(s, 200, """{"ok":true,"volume":$v}""") }
                    }
                    // ---- gesture research (test builds only, GestureProbe): numbers only, one job at a time ----
                    path == "/probe" -> reply(s, 200, GestureProbe.json())
                    path == "/probe/rows" -> reply(s, 200, GestureProbe.rowsJson(params(query)["from"]?.toIntOrNull() ?: 0))
                    path == "/probe/track" -> reply(s, 200, HandPose.trackJson(params(query)["from"]?.toIntOrNull() ?: 0))
                    path == "/probe/dark/rows" -> reply(s, 200, DarkProbe.rowsJson(params(query)["from"]?.toIntOrNull() ?: 0))
                    path == "/probe/dark" -> {
                        // with s=: start a silent dark-room recording for s seconds (30-600); without: what has been recorded
                        val secs = params(query)["s"]?.toIntOrNull()
                        if (secs == null) reply(s, 200, DarkProbe.json())
                        else if (secs !in 30..600) reply(s, 400, "{\"ok\":false,\"error\":\"s must be 30-600\"}")
                        else DarkProbe.start(secs)?.let { reply(s, 409, "{\"ok\":false,\"error\":\"" + AudioLogic.jsonEscape(it) + "\"}") }
                            ?: reply(s, 200, DarkProbe.json())
                    }
                    path == "/probe/orient" || path == "/probe/cursor" -> {
                        val q = params(query)
                        val secs = if (path == "/probe/orient") 0 else (q["s"]?.toIntOrNull() ?: 90)
                        val orient = path == "/probe/orient" || q["orient"] == "1"
                        // w: the camera's width while it runs (0 = leave it; 320 to 1280, the camera picks its nearest 4:3 size)
                        val camW = q["w"]?.toIntOrNull() ?: 640
                        val problem = if (secs !in 0..300) "s must be 0-300"
                            else if (camW != 0 && camW !in 320..1280) "w must be 0 or 320-1280"
                            else HandPose.start(this, orient, secs, camW, q["crop"] != "0")
                        if (problem != null) reply(s, 409, "{\"ok\":false,\"error\":\"" + AudioLogic.jsonEscape(problem) + "\"}")
                        else reply(s, 200, "{\"ok\":true,\"started\":\"" + path.removePrefix("/probe/") + "\",\"note\":\"read /probe for the result\"}")
                    }
                    path == "/probe/cpu" || path == "/probe/model" || path == "/probe/record" -> {
                        val q = params(query)
                        val secs = q["s"]?.toIntOrNull() ?: 30
                        val runs = q["runs"]?.toIntOrNull() ?: 20
                        val fps = q["fps"]?.toIntOrNull() ?: 15
                        val perSec = q["per_s"]?.toIntOrNull() ?: 15
                        val label = (q["label"] ?: "now").filter { it.isLetterOrDigit() || it == '_' }.take(20).ifEmpty { "now" }
                        val problem = when (path) {
                            "/probe/cpu" -> if (secs !in 5..120) "s must be 5-120" else GestureProbe.startCpu(this, secs, label)
                            "/probe/model" -> if (runs !in 5..50) "runs must be 5-50" else GestureProbe.startModel(this, runs)
                            else -> if (fps !in 0..30 || perSec !in 1..30) "fps 0-30, per_s 1-30" else GestureProbe.startRecord(this, fps, perSec)
                        }
                        if (problem != null) reply(s, 409, "{\"ok\":false,\"error\":\"" + AudioLogic.jsonEscape(problem) + "\"}")
                        else reply(s, 200, "{\"ok\":true,\"started\":\"" + path.removePrefix("/probe/") + "\",\"note\":\"read /probe for the result\"}")
                    }
                    path == "/presence" -> reply(s, 200, Presence.json())
                    path == "/presence/external" -> {
                        // on=1|0: Home Assistant's own presence sensor (for a room too dark for the camera) says someone is there or not
                        val on = params(query)["on"]
                        if (on != "0" && on != "1") reply(s, 400, "{\"ok\":false,\"error\":\"on must be 0 or 1\"}")
                        else { Presence.setExternal(on == "1"); reply(s, 200, "{\"ok\":true,\"external\":${Presence.externalOn()}}") }
                    }
                    path == "/gesture" -> reply(s, 200, Gestures.json(this))
                    // the black box, numbers only: what the swipe detector was given (from=N: 1500 rows from row N) and what became of each stroke
                    path == "/gesture/looks" -> reply(s, 200, Gestures.looksJson(params(query)["from"]?.toLongOrNull() ?: 0L))
                    path == "/gesture/strokes" -> reply(s, 200, Gestures.strokesJson())
                    path == "/gesture/tune" -> {
                        // arms=0|1, hands=0|1, sensitivity=low|normal|high, rot=0|90|180|270 (how the camera picture is turned), mirror=0|1
                        val q = params(query)
                        fun flag(k: String): Boolean? = q[k]?.let { if (it == "1") true else if (it == "0") false else null }
                        val rot = q["rot"]?.toIntOrNull()
                        val problem = when {
                            listOf("arms", "hands", "mirror").any { q[it] != null && flag(it) == null } -> "arms, hands and mirror must be 0 or 1"
                            q["sensitivity"] != null && q["sensitivity"] !in SwipeLogic.SENSITIVITY -> "sensitivity must be low, normal or high"
                            q["rot"] != null && rot !in SwipeLogic.ROTATIONS -> "rot must be 0, 90, 180 or 270"
                            // the gesture zone (band=50..100 per cent of the picture's width, close=0|1), up and down (updown=off|event|
                            // panes|both, updown_panes=a,b,c), how a pane change looks (transition=none|fade|slide), the arrow sign (arrows=0|1),
                            // the pose check (pose=0|1: a swipe counts only with someone standing at the mirror; PoseCheck.kt)
                            listOf("close", "arrows", "pose").any { q[it] != null && flag(it) == null } -> "close, arrows and pose must be 0 or 1"
                            q["band"] != null && q["band"]?.toIntOrNull() !in 50..100 -> "band must be 50 to 100"
                            q["updown"] != null && q["updown"] !in Gestures.UP_DOWN -> "updown must be off, event, panes or both"
                            q.containsKey("updown_panes") && Gestures.parsePanes(q["updown_panes"] ?: "") == null -> "updown_panes must be up to 30 pane ids (a-z, 0-9, _), comma separated"
                            q["transition"] != null && q["transition"] !in Gestures.TRANSITIONS -> "transition must be none, fade or slide"
                            listOf("arms", "hands", "sensitivity", "rot", "mirror", "band", "close", "updown", "updown_panes", "transition", "arrows", "pose").none { q.containsKey(it) } ->
                                "give arms, hands, sensitivity, rot, mirror, band, close, updown, updown_panes, transition, arrows or pose"
                            else -> Gestures.tune(this, Gestures.Change(flag("arms"), flag("hands"), q["sensitivity"], rot, flag("mirror"),
                                q["band"]?.toIntOrNull(), flag("close"), q["updown"], q["updown_panes"]?.let { Gestures.parsePanes(it) }, q["transition"], flag("arrows"), flag("pose")))
                        }
                        if (problem != null) reply(s, 400, "{\"ok\":false,\"error\":\"" + problem + "\"}")
                        else reply(s, 200, Gestures.json(this))
                    }
                    path == "/gesture/setup" -> {
                        // start=1 shows the guided setup on the mirror's own screen; stop=1 ends it (nothing saved); forget=1 drops
                        // every sample and fitted number. With none of them it answers the /gesture JSON (its "setup" block).
                        val q = params(query)
                        // step=<gesture id> picks the gesture to teach; keep=1 keeps the sweep just caught, redo=1 throws it away;
                        // finish=1 fits what was kept and saves it (app 1.1: one sweep at a time)
                        val asked = listOf("start", "stop", "forget", "keep", "redo", "finish", "mark", "skip").filter { q[it] == "1" } +
                            listOfNotNull(q["step"]?.let { "step" }, q["place"]?.let { "place" })     // place=<spot id>, then mark=1 or skip=1: where to stand and the edges
                        val problem = when {
                            asked.size > 1 -> "give one of start, stop, forget, step, keep, redo or finish"
                            asked == listOf("start") -> GestureSetupScreen.start(this)
                            asked == listOf("stop") -> GestureSetupScreen.stop()
                            asked == listOf("forget") -> GestureSetupScreen.forget(this)
                            asked == listOf("step") -> GestureSetupScreen.pick(q["step"] ?: "")
                            asked == listOf("keep") -> GestureSetupScreen.keep()
                            asked == listOf("redo") -> GestureSetupScreen.redo()
                            asked == listOf("finish") -> GestureSetupScreen.finishNow()
                            asked == listOf("place") -> GestureSetupScreen.place(q["place"] ?: "")
                            asked == listOf("mark") -> GestureSetupScreen.mark()
                            asked == listOf("skip") -> GestureSetupScreen.skip()
                            else -> null
                        }
                        if (problem != null) reply(s, 409, "{\"ok\":false,\"error\":\"" + AudioLogic.jsonEscape(problem) + "\"}")
                        else reply(s, 200, Gestures.json(this))
                    }
                    path == "/boot/screen" -> {
                        // logo=1|0: the lemon glass panes tree on the start-up screen (setting "boot_logo", on by default)
                        val q = params(query)
                        if (q["logo"] != null && q["logo"] != "0" && q["logo"] != "1") reply(s, 400, "{\"ok\":false,\"error\":\"logo must be 0 or 1\"}")
                        else {
                            q["logo"]?.let { Kiosk.prefs(this).edit().putBoolean("boot_logo", it == "1").commit() }
                            Kiosk.main.post { Kiosk.activity?.bootLogoChanged() }
                            reply(s, 200, bootScreenJson())
                        }
                    }
                    path == "/gesture/swipes" -> {
                        // on=1|0 switches swipe-between-panes on or off; panes=a,b,c (or panes= to clear) sets the panes they step through
                        val q = params(query)
                        val list = q["panes"]?.let { Gestures.parsePanes(it) }
                        if (q["on"] != null && q["on"] != "0" && q["on"] != "1") reply(s, 400, "{\"ok\":false,\"error\":\"on must be 0 or 1\"}")
                        else if (q.containsKey("panes") && list == null) reply(s, 400, "{\"ok\":false,\"error\":\"panes must be up to 30 pane ids (a-z, 0-9, _), comma separated\"}")
                        else {
                            val ed = Kiosk.prefs(this).edit()
                            q["on"]?.let { ed.putBoolean("swipes", it == "1") }
                            list?.let { ed.putString("swipe_panes", it.joinToString(",")) }
                            ed.commit()
                            if (q["on"] != null) Presence.sync(this)        // swipes need the camera even with presence off
                            reply(s, 200, Gestures.json(this))
                        }
                    }
                    path == "/presence/on" -> {
                        Kiosk.prefs(this).edit().putBoolean("presence", true).commit()
                        Presence.sync(this)
                        reply(s, 200, """{"ok":true,"presence":"on"}""")
                    }
                    path == "/presence/off" -> {
                        Kiosk.prefs(this).edit().putBoolean("presence", false).commit()
                        Presence.sync(this)                 // the camera stays on if swipes need it; nobody is "there" either way
                        reply(s, 200, """{"ok":true,"presence":"off"}""")
                    }
                    path == "/presence/tune" -> {
                        val args = query.split("&").map { it.split("=", limit = 2) }
                        val hold = args.firstOrNull { it[0] == "hold" }?.getOrNull(1)?.toIntOrNull()
                        val thr = args.firstOrNull { it[0] == "thr" }?.getOrNull(1)?.toIntOrNull()
                        val scans = args.firstOrNull { it[0] == "scans" }?.getOrNull(1)?.toIntOrNull()
                        val vscans = args.firstOrNull { it[0] == "vscans" }?.getOrNull(1)?.toIntOrNull()
                        val fps = args.firstOrNull { it[0] == "fps" }?.getOrNull(1)?.toIntOrNull()
                        val report = args.firstOrNull { it[0] == "report" }?.getOrNull(1)?.toIntOrNull()
                        val screen = args.firstOrNull { it[0] == "screen" }?.getOrNull(1)?.toIntOrNull()      // presence_screen
                        val away = args.firstOrNull { it[0] == "away" }?.getOrNull(1)?.toIntOrNull()
                        val fade = args.firstOrNull { it[0] == "fade" }?.getOrNull(1)?.toIntOrNull()      // ms the light rises over
                        val swipes = args.firstOrNull { it[0] == "swipes" }?.getOrNull(1)?.toIntOrNull()  // swipe between panes (Gestures)
                        // the zone (PresenceZone): margins left out of the camera's view, per cent of the upright picture, and the tall rule
                        val margins = listOf("zone_floor", "zone_top", "zone_left", "zone_right").associateWith { k -> args.firstOrNull { it[0] == k }?.getOrNull(1) }
                        val tall = args.firstOrNull { it[0] == "tall" }?.getOrNull(1)
                        val zoneBad = margins.values.any { it != null && it.toIntOrNull() !in 0..PresenceZone.MAX } || (tall != null && tall != "0" && tall != "1")
                        if (zoneBad) { reply(s, 400, """{"ok":false,"error":"zone_floor, zone_top, zone_left and zone_right 0-45 per cent, tall 0 or 1"}"""); return }
                        if ((hold != null && hold !in 5..600) || (thr != null && thr !in 2..60) ||
                            (scans != null && scans !in 1..240) || (vscans != null && vscans !in 1..240) ||
                            (fps != null && fps !in 0..30) || (report != null && report !in 10..3600) ||
                            (screen != null && screen !in 0..1) || (away != null && away !in 0..100) || (fade != null && fade !in 0..3000) ||
                            (swipes != null && swipes !in 0..1)) {
                            reply(s, 400, """{"ok":false,"error":"hold 5-600 seconds, thr 2-60, scans and vscans 1-240 per minute, fps 0-30, report 10-3600 seconds, screen 0 or 1, away 0-100, fade 0-3000 milliseconds, swipes 0 or 1"}""")
                        } else {
                            val ed = Kiosk.prefs(this).edit()
                            if (screen != null) ed.putBoolean("presence_screen", screen == 1)
                            if (away != null) ed.putInt("away_brightness", away)
                            if (fade != null) ed.putInt("presence_fade_ms", fade)
                            if (swipes != null) ed.putBoolean("swipes", swipes == 1)
                            margins.forEach { (k, v) -> if (v != null) ed.putInt(k, v.toInt()) }
                            if (tall != null) ed.putBoolean("presence_tall", tall == "1")
                            if (scans != null) ed.putInt("scans_per_min", scans)
                            if (vscans != null) ed.putInt("video_scans_per_min", vscans)
                            if (fps != null) ed.putInt("preview_fps", fps)
                            if (report != null) ed.putInt("report_interval_s", report)
                            if (hold != null) ed.putInt("presence_hold_s", hold)
                            if (thr != null) ed.putInt("motion_thr", thr)
                            ed.commit()
                            if (swipes != null) Presence.sync(this)         // swipes need the camera even with presence off
                            if (screen != null || away != null) {
                                Kiosk.applyLight()                // ?screen= and ?away= take effect straight away
                                if (screen != null) Kiosk.log("presence_screen", if (screen == 1) "on" else "off")
                            }
                            reply(s, 200, """{"ok":true}""")
                        }
                    }
                    path == "/presence/size" -> {
                        val w = query.split("&").map { it.split("=", limit = 2) }
                            .firstOrNull { it[0] == "w" }?.getOrNull(1)?.toIntOrNull()
                        if (w == null || w < 160 || w > 1920) reply(s, 400, """{"ok":false,"error":"use ?w= between 160 and 1920"}""")
                        else {
                            Kiosk.prefs(this).edit().putInt("preview_w", w).apply()
                            Presence.restart(this)
                            reply(s, 200, """{"ok":true,"preview_w":$w,"note":"restarting the camera, check /presence in a few seconds"}""")
                        }
                    }
                    path == "/screen" -> reply(s, 200, "{\"ok\":true,\"screen\":" + Screen.json(this) + "}")
                    path == "/screen/on" -> {
                        Screen.on(this)
                        reply(s, 200, """{"ok":true,"screen":"on"}""")
                    }
                    path == "/screen/off" -> {
                        val problem = Screen.off(this)
                        if (problem == null) reply(s, 200, """{"ok":true,"screen":"off"}""")
                        else reply(s, 409, "{\"ok\":false,\"error\":\"" + problem.replace("\"", "'") + "\"}")
                    }
                    path == "/display/fix" -> {
                        DisplayPostProc.ensureOff(this)
                        reply(s, 200, """{"ok":true}""")
                    }
                    path.startsWith("/brightness/") -> {
                        val v = path.removePrefix("/brightness/")
                        val pct = if (v == "default") -1 else v.toIntOrNull()
                        if (pct == null || pct > 100) {
                            reply(s, 400, """{"ok":false,"error":"use 0-100 or default"}""")
                        } else {
                            Kiosk.brightnessPct = pct
                            Kiosk.prefs(this).edit().putInt("brightness", pct).apply()
                            Kiosk.main.post { Kiosk.activity?.applyBrightness() }
                            reply(s, 200, """{"ok":true,"brightness":$pct}""")
                        }
                    }
                    path.startsWith("/rotation/") -> {
                        val v = path.removePrefix("/rotation/")
                        if (v !in Kiosk.orientations) {
                            reply(s, 400, """{"ok":false,"error":"use auto, portrait, portrait_reverse, landscape or landscape_reverse"}""")
                        } else {
                            Kiosk.orientation = v
                            Kiosk.prefs(this).edit().putString("orientation", v).apply()
                            Kiosk.main.post { Kiosk.activity?.applyOrientation() }
                            reply(s, 200, """{"ok":true,"orientation":"$v"}""")
                        }
                    }
                    else -> reply(s, 404, """{"ok":false,"error":"not found"}""")
                }
            }
        } catch (e: Throwable) {
            // A dropped connection, or even running out of memory on one request, is not worth crashing the app over.
        }
    }

    private fun statusJson(): String {
        val now = Kiosk.mono()
        val up = (now - Kiosk.startedMs) / 1000
        val since = if (Kiosk.lastLoadMs == 0L) -1L else (now - Kiosk.lastLoadMs) / 1000
        return "{\"ok\":true,\"app\":\"mirror-kiosk\",\"version\":\"" + Kiosk.versionName(this) + "\"," +
            KioskContract.statusFields(Board.currentStatusName, if (AppUpdate.canInstall(this)) listOf("app_update") else emptyList()) + "," +
            "\"page_ok\":" + Kiosk.pageOk + "," +
            "\"page_address\":" + pageAddressJson() + "," +
            "\"seconds_since_page_load\":" + since + "," +
            "\"engine_restarts\":" + Kiosk.engineRestarts + "," +
            "\"memory_frees\":" + Kiosk.memoryFrees + "," +
            "\"renderer\":\"" + Kiosk.renderer(this) + "\",\"native\":\"" + UpdateLogic.safe(Kiosk.activity?.nativeStatus() ?: "") + "\"," +
            "\"low_memory_signals\":" + Kiosk.lowMemorySignals + "," +
            "\"blocked_loads\":" + Kiosk.blockedLoads + "," +
            "\"seconds_since_heartbeat\":" + (if (Kiosk.lastAliveMs == 0L) -1L else (now - Kiosk.lastAliveMs) / 1000) + "," +
            "\"brightness\":" + Kiosk.brightnessPct + "," +                       // the level asked for (-1 = Android's own)
            "\"brightness_now\":" + PresenceLight.now(Screen.isOn(this), Kiosk.shownBrightness(this)) + "," +   // what the screen shows
            "\"screen\":" + Screen.json(this) + "," +
            "\"orientation\":\"" + Kiosk.orientation + "\"," +
            "\"clock\":" + ClockFix.json() + "," +                            // Android's clock against Home Assistant's (#62)
            "\"video\":\"" + Kiosk.videoState + "\"," +
            "\"camera\":" + (Kiosk.activity?.cameraStatus ?: com.nimrod.mirrorkiosk.camera.CameraLogic.statusJson(null, "stopped")) + "," +
            "\"display_pp\":\"" + DisplayPostProc.state + "\"," +
            "\"display_pp_detail\":\"" + DisplayPostProc.detail.replace("\"", "'") + "\"," +
            "\"boot\":" + Kiosk.boot.json(Kiosk.bootId) + "," +
            "\"boot_screen\":" + bootScreenJson() + "," +
            "\"recovery\":" + Kiosk.recoveryJson(this) + "," +
            "\"network_watch\":" + NetWatch.json(now) + "," +
            "\"requests\":" + RequestCount.json(Kiosk.mono()) + "," +
            "\"alive_report\":\"" + AliveReport.last.replace("\"", "'") + "\"," +
            "\"audio\":" + AudioPlayer.json() + "," +
            "\"music\":" + MusicPlayer.json() + "," +
            "\"presence\":" + Presence.json() + "," +
            "\"esphome\":" + EspServer.json() + "," +
            "\"cast\":" + CastPlayer.json() + "," +
            "\"gesture\":" + Gestures.json(this) + "," +
            "\"memory\":" + Kiosk.memoryJson(this) + "," +
            "\"update\":" + AppUpdate.json(this) + "," +
            "\"engine\":" + engineJson() + "," +
            "\"uptime_s\":" + up + "}"
    }

    /** The engine switches as saved, and whether the running engine still has the old ones (they apply at the next start). */
    private fun engineJson(): String {
        val saved = Kiosk.engineSettings(this)
        return EngineConfig.json(saved, saved != MainActivity.engineRunning)
    }

    /**
     * Pairing (see PairLogic): only while the mirror has no page address yet, or after `--es pair 1`. `check=1` asks whether the code is
     * right and changes nothing. Otherwise the page address, login and control key are stored and the page loads. Answers never echo
     * the token or key, and a wrong code says only that it was wrong.
     */
    private fun pair(s: Socket, args: Map<String, String>) {
        val p = Kiosk.prefs(this)
        val open = (p.getString("url", "") ?: "").isEmpty() || p.getBoolean("pairing", false)
        if (!open) {
            reply(s, 400, """{"ok":false,"error":"this mirror is already set up; to pair it again run adb ... --es pair 1"}""")
            return
        }
        val check = args.containsKey("check")
        val url = Origins.withoutHostDot(args["url"] ?: "")
        val token = args["token"] ?: ""
        val key = args["key"] ?: ""
        if (!check) {
            val bad = PairLogic.payloadProblem(url, token, key)          // before the code is used up, so a bad request wastes nothing
            if (bad != null) { reply(s, 400, """{"ok":false,"error":"$bad"}"""); return }
        }
        when (Kiosk.pair.check(args["code"] ?: "", Kiosk.mono(), consume = !check)) {
            PairLogic.Result.LOCKED -> reply(s, 403, """{"ok":false,"error":"too many wrong codes: wait a minute"}""")
            PairLogic.Result.WRONG -> {
                Kiosk.log("pair_refused", "wrong code")
                Kiosk.main.post { Kiosk.activity?.showPairingScreen() }          // the code changes after too many wrong tries
                reply(s, 403, """{"ok":false,"error":"wrong code"}""")
            }
            PairLogic.Result.OK -> {
                if (check) { reply(s, 200, """{"ok":true,"checked":true}"""); return }
                p.edit().putString("url", url).putString("token", token).putString("key", key).putBoolean("pairing", false).apply()
                Kiosk.log("paired", Origins.of(url) ?: "page address set")
                Kiosk.main.post { Kiosk.activity?.reloadPage() }
                reply(s, 200, """{"ok":true}""")
            }
        }
    }

    /**
     * GET /page/address: the Home Assistant address the page is loaded from, and how long it has failed. With `origin=http(s)://host:port`
     * (only from Home Assistant, with the key: [fromHomeAssistant]) the page moves there, keeping its path and query (which display it
     * is), but only while the page is NOT loading at its saved address, and only after loading it from the new one worked. Home
     * Assistant sends this by itself when its own address changed (a router restart gave it a new IP). The app then restarts on it.
     */
    private fun pageAddress(s: Socket, newOrigin: String?, fromHomeAssistant: Boolean) {
        val p = Kiosk.prefs(this)
        val saved = p.getString("url", "") ?: ""
        if (newOrigin == null) { reply(s, 200, "{\"ok\":true,\"page_address\":" + pageAddressJson() + "}"); return }
        if (!fromHomeAssistant) { reply(s, 403, """{"ok":false,"error":"only Home Assistant may move the page"}"""); return }
        if (Kiosk.pageOk) { reply(s, 409, """{"ok":false,"error":"the page loads at its address now: nothing to move"}"""); return }
        val (next, problem) = PageAddress.withOrigin(saved, newOrigin)
        if (next == null) { reply(s, 400, "{\"ok\":false,\"error\":\"" + AudioLogic.jsonEscape(problem ?: "not understood") + "\"}"); return }
        val tried = PageAddress.hostPort(next)
        val failed = probe(next)
        if (failed != null) {
            Kiosk.log("page_address", "not moved to " + tried + ": " + failed)
            reply(s, 409, "{\"ok\":false,\"error\":\"" + AudioLogic.jsonEscape("the mirror could not load the page from " + tried + ": " + failed) + "\"}")
            return
        }
        p.edit().putString("url", next).commit()
        Kiosk.log("page_address", "moved from " + PageAddress.hostPort(saved) + " to " + tried + " (asked for by Home Assistant)")
        reply(s, 200, "{\"ok\":true,\"origin\":\"" + AudioLogic.jsonEscape(PageAddress.origin(next)) + "\",\"note\":\"the app restarts on the new address\"}")
        Kiosk.main.postDelayed({ Kiosk.activity?.restartForSettings("Home Assistant moved to " + tried) }, 500)
    }

    /** `{"origin":"http://192.0.2.5:8123","cant_reach_s":0}` for /status and /page/address ("" with no page yet). */
    private fun pageAddressJson(): String =
        "{\"origin\":\"" + AudioLogic.jsonEscape(PageAddress.origin(Kiosk.prefs(this).getString("url", ""))) + "\",\"cant_reach_s\":" + Kiosk.cantReachS() + "}"

    /** Load [url] once (the player page, a few KB): null when Home Assistant answered 200, else a short reason. Never follows a redirect. */
    private fun probe(url: String): String? = try {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 3_000
        c.readTimeout = 2_000
        try {
            val code = c.responseCode
            if (code == 200) null else "it answered $code"
        } finally { c.disconnect() }
    } catch (e: Exception) { e.javaClass.simpleName }

    /** The ?a=1&b=2 part of an address as a map, with the values decoded. Used by the newer calls. */
    /** The start-up screen settings for /status and /boot/screen: `{"logo":true}`. */
    private fun bootScreenJson() = "{\"logo\":" + Kiosk.prefs(this).getBoolean("boot_logo", true) + "}"

    private fun params(query: String): Map<String, String> =
        query.split("&").filter { it.isNotEmpty() }.associate { part ->
            val kv = part.split("=", limit = 2)
            val v = kv.getOrElse(1) { "" }
            kv[0] to (try { URLDecoder.decode(v, "UTF-8") } catch (e: Exception) { v })
        }

    /** One picture at a time: a second request while one is being made is told to wait (each holds a screen-sized picture in memory). */
    private val capturing = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Take the picture on the main thread, wait for it here (at most 10 s), and send it as PNG. Nothing is kept afterwards. */
    private fun screenCapture(s: Socket, scale: Float) {
        val activity = Kiosk.activity
        if (activity == null) { reply(s, 409, """{"ok":false,"error":"the screen is not running"}"""); return }
        if (!capturing.compareAndSet(false, true)) { reply(s, 409, """{"ok":false,"error":"a picture is being made already; try again in a moment"}"""); return }
        try {
            val picture = java.util.concurrent.atomic.AtomicReference<android.graphics.Bitmap?>(null)
            val problem = java.util.concurrent.atomic.AtomicReference<String?>(null)
            val ready = java.util.concurrent.CountDownLatch(1)
            Kiosk.main.post {
                try {
                    activity.captureScreen(scale) { pic, why -> picture.set(pic); problem.set(why); ready.countDown() }
                } catch (e: Exception) {
                    problem.set("could not take the picture (" + e.javaClass.simpleName + ")"); ready.countDown()
                }
            }
            if (!ready.await(10, java.util.concurrent.TimeUnit.SECONDS)) { reply(s, 409, """{"ok":false,"error":"taking the picture took too long"}"""); return }
            val pic = picture.get()
            if (pic == null) { reply(s, 409, "{\"ok\":false,\"error\":\"" + UpdateLogic.safe(problem.get() ?: "no picture") + "\"}"); return }
            val png = java.io.ByteArrayOutputStream()
            pic.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png)
            pic.recycle()
            replyBytes(s, png.toByteArray(), "image/png")
        } finally {
            capturing.set(false)
        }
    }

    private fun replyBytes(s: Socket, bytes: ByteArray, type: String) {
        val head = "HTTP/1.1 200 OK\r\nContent-Type: $type\r\nCache-Control: no-store\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        s.getOutputStream().apply {
            write(head.toByteArray(Charsets.UTF_8))
            write(bytes)
            flush()
        }
    }

    private fun reply(s: Socket, code: Int, body: String) {
        val text = when (code) { 200 -> "OK"; 400 -> "Bad Request"; 403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; 409 -> "Conflict"; else -> "Error" }
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code $text\r\nContent-Type: application/json\r\n" +
            (allowOrigin.get()?.takeIf { it.isNotEmpty() }?.let { "Access-Control-Allow-Origin: $it\r\nVary: Origin\r\n" } ?: "") + "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        s.getOutputStream().apply {
            write(head.toByteArray(Charsets.UTF_8))
            write(bytes)
            flush()
        }
    }
}
