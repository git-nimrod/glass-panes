package com.nimrod.mirrorkiosk

import android.app.Activity
import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.AnimationDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import kotlin.concurrent.thread
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebRequestError

/**
 * The mirror's whole screen: Firefox's engine (GeckoView) filling the display with no
 * toolbar, kept in immersive fullscreen, loading the mirror page from Home Assistant.
 *
 * While the page is loading (and while Wi-Fi or Home Assistant is not reachable yet) a black launch screen with the
 * Glass Panes boot animation covers the browser, so the mirror never shows white or an error page.
 *
 * Configure from a computer with (only the extras you give are changed; see docs/mirror-app/flashing.md):
 *   adb shell am start -n com.nimrod.mirrorkiosk/.MainActivity --es url "<page url>" --es token "<ha token>"
 *       --es key "<optional api key>" --es webhook "<presence webhook id>" --es alive_webhook "<alive webhook id>"
 *       --es rotation "<auto|portrait|portrait_reverse|landscape|landscape_reverse>"
 *   Wi-Fi for a fresh mirror (the installer sends it; nothing is stored by the app, see WifiSetup.kt):
 *   adb shell am start -n com.nimrod.mirrorkiosk/.MainActivity --es wifi_ssid "<name>" --es wifi_pass "<password>" [--es wifi_hidden 1]
 */
class MainActivity : Activity() {

    private lateinit var view: GeckoView
    private lateinit var root: FrameLayout
    /** The native renderer (renderer = "native", off by default): draws the pane without starting the browser engine. */
    private var native: com.nimrod.mirrorkiosk.pane.NativePaneHost? = null
    private var listenSign: ListenSign? = null          // the "the mic is in use" sign (EspServer), above the page
    private lateinit var splash: LinearLayout
    private lateinit var splashText: TextView
    private lateinit var splashPic: ImageView
    private lateinit var barTrack: FrameLayout          // the loading bar under the boot animation
    private lateinit var barFill: View
    private lateinit var splashStep: TextView           // "3 of 5 · Waiting for Wi-Fi · 42 s"
    private var splashAnim: AnimationDrawable? = null          // only exists while the launch screen is showing
    private var splashArt = ""                                 // "boot" (starting up, or a problem after it) or "tree" (the pairing screen)
    private var errorPageShown = false          // the black "can't reach it" page is what just finished loading
    private lateinit var video: VideoLayer             // the native video over the browser (VideoLayer.kt)
    private lateinit var camera: com.nimrod.mirrorkiosk.camera.CameraLayer   // a live camera over the browser (camera/CameraLayer.kt)
    private lateinit var session: GeckoSession
    private val retryLoad = Runnable { loadPage() }
    private var lastStartedUri: String? = null          // the address of the load that started last (onPageStart), see onPageStop

    // Page watchdog. A page can "load" and still be broken: Home Assistant answers "404: Not Found" while it is still starting, or a
    // script fails. Once a player has ever sent a heartbeat (so older players are not affected), the page must say it is alive within
    // 60 s of loading and then at least every 3 minutes. If not, it is loaded again, waiting longer each time (10 s up to 5 min).
    //
    // Three more checks (app 0.10.8), each written to the diary (/log):
    //  - a page load that neither finished nor failed (the browser just sits there) is stopped and tried again with a fresh browser session;
    //  - a start that has not finished after "restart_after" minutes restarts the app itself (at most every 30 minutes);
    //  - "reload_hours" (off by default) loads the page again now and then.
    private var watchdogReloads = 0
    private var nextWatchdogReloadMs = 0L
    private var stallsInRow = 0
    private var nextStallRetryMs = 0L
    private val watchdog = object : Runnable {
        override fun run() {
            Kiosk.main.postDelayed(this, 30_000)
            SpeakerBass.keep(this@MainActivity)            // Android's sound service forgets it if it ever restarts by itself
            val p = Kiosk.prefs(this@MainActivity)
            val now = Kiosk.mono()
            val hasPage = (p.getString("url", "") ?: "").isNotEmpty()

            // 0. dropped off the Wi-Fi: get back on (NetWatch.kt)
            if (NetWatch.check(this@MainActivity, now)) native?.networkUp()   // back on: the native pane reconnects now
            // 0b. a clock left in 1970 by a power cut: take Home Assistant's (ClockFix.kt)
            ClockFix.maybeCheck(this@MainActivity, p.getString("url", "") ?: "", now)

            // 1. a load that never ended
            val timeoutS = Kiosk.loadTimeoutS(this@MainActivity)
            if (hasPage && Recovery.loadStalled(Kiosk.loadStartedMs, Kiosk.lastFinishedMs, now, timeoutS) && now >= nextStallRetryMs) {
                nextStallRetryMs = now + Recovery.waitMs(stallsInRow)
                stallsInRow++
                Kiosk.log("load_stalled", "no end after " + timeoutS + " s, try " + stallsInRow + ", fresh browser session")
                Kiosk.pageOk = false
                Kiosk.noteCantReach()                    // a load that never ends is a failed try too (app 1.3.2)
                restartNow.run()
                return
            }

            // 2. a start that is taking far too long
            if (hasPage && !Kiosk.boot.fullyBooted()) {
                val stuckS = (now - Kiosk.boot.startedMs) / 1000
                if (Recovery.shouldRestartApp(stuckS, Kiosk.restartAfterMin(this@MainActivity), p.getLong("last_app_restart_ms", 0L), now)) {
                    restartApp("start not finished after " + (stuckS / 60) + " min, waiting for " + (Kiosk.boot.waitingFor()?.key ?: "nothing"))
                    return
                }
            }

            // 3. a timed reload
            val hours = Kiosk.reloadHours(this@MainActivity)
            if (hours > 0 && Kiosk.lastLoadMs > 0 && now - Kiosk.lastLoadMs > hours * 3_600_000L) {
                Kiosk.log("timed_reload", "every " + hours + " h")
                loadPage()
                return
            }

            if (!p.getBoolean("heartbeat", false) || !hasPage || Kiosk.lastLoadMs == 0L) return
            // screen switched off (Screen.kt): the page may pause while asleep, so a missing heartbeat means nothing; never reload in the dark
            if (!Screen.isOn(this@MainActivity)) { watchdogReloads = 0; return }
            if (Kiosk.lastAliveMs > Kiosk.lastLoadMs) watchdogReloads = 0
            val neverAlive = Kiosk.lastAliveMs < Kiosk.lastLoadMs && now - Kiosk.lastLoadMs > 60_000
            val wentQuiet = Kiosk.lastAliveMs >= Kiosk.lastLoadMs && now - Kiosk.lastAliveMs > 180_000
            if ((neverAlive || wentQuiet) && now >= nextWatchdogReloadMs) {
                val waits = longArrayOf(10_000, 30_000, 60_000, 120_000, 300_000)
                nextWatchdogReloadMs = now + waits[minOf(watchdogReloads, waits.size - 1)]
                watchdogReloads++
                Kiosk.log("watchdog_reload", if (neverAlive) "the page never said it was alive" else "the page went quiet")
                Kiosk.pageOk = false
                loadPage()
            }
        }
    }

    /** A restart asked for from Home Assistant (engine settings that only apply at start-up, GET /engine/tune?restart=1). */
    fun restartForSettings(why: String) = restartApp(why)

    /** Restarts the app by itself: Android has no root here, so this is the strongest thing the app can do. It comes back in a few seconds and loads the saved page. */
    private fun restartApp(why: String) {
        Kiosk.log("app_restart", why)
        Kiosk.prefs(this).edit().putLong("last_app_restart_ms", Kiosk.mono()).commit()
        try {
            val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val pi = android.app.PendingIntent.getActivity(this, 7, launch,
                android.app.PendingIntent.FLAG_CANCEL_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
            val am = getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
            am.set(android.app.AlarmManager.ELAPSED_REALTIME, android.os.SystemClock.elapsedRealtime() + 3_000, pi)
        } catch (e: Exception) {
            Kiosk.log("app_restart_failed", e.javaClass.simpleName)
            return
        }
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    // Every 10 s: send the "still alive" message to Home Assistant if one is due (only when an alive webhook has been set, see AliveReport).
    private val aliveTick = object : Runnable {
        override fun run() {
            try { AliveReport.maybeSend(this@MainActivity) } catch (e: Exception) { /* a message must never break the screen */ }
            Kiosk.main.postDelayed(this, 10_000)
        }
    }

    // Is the mirror online yet? Checked every 2 s until it is, so the loading bar and the diary know when Wi-Fi came up.
    private val netWatch = object : Runnable {
        override fun run() {
            if (Kiosk.boot.reachedAtMs(BootTimeline.Step.NETWORK) != null) return
            if (isOnline()) { if (Kiosk.boot.reach(BootTimeline.Step.NETWORK)) { Kiosk.log("network_up"); native?.networkUp() } }
            else Kiosk.main.postDelayed(this, 2_000)
        }
    }

    @Suppress("DEPRECATION")
    private fun isOnline(): Boolean = try {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        cm.activeNetworkInfo?.isConnected == true
    } catch (e: Exception) { false }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Kiosk.init(this)
        AppUpdate.onStart(this)                 // "app_updated" in the diary after an update from Home Assistant
        SystemSetup.ensureScreenAdmin(this)     // built-in app (image 3+): the Screen switch works with no adb step

        // Stay awake, show over any lock screen, and turn the screen on when we start.
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
        )

        Kiosk.activity = this
        // a page address saved with a dot after its host (an IP typed as "10.0.0.5.") never loads: Android sends it to DNS
        Kiosk.prefs(this).getString("url", "")?.let { saved ->
            val clean = Origins.withoutHostDot(saved)
            if (clean != saved) { Kiosk.prefs(this).edit().putString("url", clean).apply(); Kiosk.log("page_address", "took the dot off the end of the host: " + (Origins.of(clean) ?: "")) }
        }
        Kiosk.brightnessPct = Kiosk.prefs(this).getInt("brightness", -1)
        Kiosk.orientation = Kiosk.prefs(this).getString("orientation", "auto") ?: "auto"
        applyOrientation()

        view = GeckoView(this)
        view.setBackgroundColor(Color.BLACK)   // never flash white on a mirror
        // A plain frame holds the browser; a native video layer is added on top of it when needed.
        root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        root.addView(view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        buildSplash()
        root.addView(splash, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        video = VideoLayer(this, root, { s ->
            Kiosk.videoState = s
            // look less often while a video plays, so it stays smooth
            if (s == "starting" || s == "playing") Presence.pause() else Presence.resume()
        }, { Kiosk.log("video", it) })
        camera = com.nimrod.mirrorkiosk.camera.CameraLayer(root, {
            val p = Kiosk.prefs(this)
            val url = p.getString("url", "") ?: ""; val token = p.getString("token", "") ?: ""
            if (url.isEmpty() || token.isEmpty()) null else try { com.nimrod.mirrorkiosk.pane.NativePaneHost.originOf(url) to token } catch (e: Exception) { null }
        }, { Kiosk.log("camera", it) })
        showSplash(getString(R.string.splash_starting))
        listenSign = ListenSign(this)
        root.addView(listenSign, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        if (!startNative()) newSession()          // the browser engine starts only when it is needed
        handleIntent(intent, startup = true)
        applyBrightness()

        startService(Intent(this, ControlService::class.java))

        // Turn off Qualcomm's display post-processing (the cause of the striped, grainy text), and
        // do it again once boot has settled, because the system can re-enable it a little later.
        DisplayPostProc.ensureOff(this)
        Kiosk.main.postDelayed({ DisplayPostProc.ensureOff(this) }, 25_000)
        Kiosk.main.postDelayed(watchdog, 30_000)
        Kiosk.main.post(netWatch)
        Kiosk.main.postDelayed(aliveTick, 10_000)
        Kiosk.main.postDelayed(memoryWatch, MemoryWatch.EVERY_MS)

        blackWallpaperOnce()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent, startup = false)
    }

    override fun onResume() {
        super.onResume()
        inFront = true
        Kiosk.main.removeCallbacks(reclaimFront)
        hideSystemUi()
        applyBrightness()
        // Coming back (e.g. after the screen slept): make sure the display fix is still in place.
        if (Kiosk.mono() - DisplayPostProc.lastRunMs > 60_000) {
            DisplayPostProc.ensureOff(this)
        }
    }

    override fun onPause() {
        inFront = false
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        // Another app's screen may have covered the page (or the screen went off: shouldReclaimFront tells them apart)
        val after = Kiosk.reclaimFrontS(this)
        if (after > 0) {
            Kiosk.main.removeCallbacks(reclaimFront)
            Kiosk.main.postDelayed(reclaimFront, after * 1000L)
        }
    }

    /** True while the page is the screen in front (between onResume and onPause). */
    @Volatile var inFront = false
        private set

    private val reclaimFront = Runnable {
        if (Recovery.shouldReclaimFront(Kiosk.reclaimFrontS(this), inFront, Screen.isOn(this), isFinishing)) {
            bringToFront(this, "covered by another app for " + Kiosk.reclaimFrontS(this) + " s")
        }
    }

    /**
     * Android's "memory is getting tight" warnings. GeckoView 143 only reacts to the background levels and to RUNNING_CRITICAL, but a
     * kiosk is always in the foreground, so the early warnings (RUNNING_MODERATE, RUNNING_LOW) would reach nobody. Pass those on as a
     * "free what you can" (at most once a minute; Kiosk.freeEngineMemory).
     */
    /** Every two minutes: while Android still says memory is low, tell the engine again (MemoryWatch). */
    private val memoryWatch = object : Runnable {
        override fun run() {
            try {
                val info = android.app.ActivityManager.RunningAppProcessInfo()
                android.app.ActivityManager.getMyMemoryState(info)
                val mem = android.app.ActivityManager.MemoryInfo()
                (getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mem)
                val availableMb = mem.availMem / 1048576
                val rounds = MemoryWatch.criticalRounds(Kiosk.criticalRounds, info.lastTrimLevel, availableMb)
                val skip = MemoryWatch.skipBoxes(rounds)
                val was = Kiosk.skipBoxes
                if (skip != was) Kiosk.log("memory", if (skip) "memory has stayed critical ($availableMb MB available): widgets that need a browser box show as paused on the next pane"
                    else "memory is no longer critical ($availableMb MB available): paused widgets get their browser box again")
                Kiosk.criticalRounds = rounds; Kiosk.skipBoxes = skip
                if (was && !skip) native?.redrawIfPaused("memory recovered")      // don't leave a paused widget until the next pane change
                if (MemoryWatch.shouldSignal(info.lastTrimLevel)) Kiosk.signalLowMemory("android trim level is still " + info.lastTrimLevel +
                    (if (Kiosk.browserBoxes > 0) " with " + Kiosk.browserBoxes + " browser box(es) on screen; a dashboard card in one can stay blank" else ""))
            } catch (e: Exception) { /* never let this break the screen */ }
            Kiosk.main.postDelayed(this, MemoryWatch.EVERY_MS)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            Kiosk.freeEngineMemory("android trim level " + level, minGapMs = 60_000)
        }
        // low (10) or worse: the hidden panes kept for quick swiping go first
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) native?.trim("android trim level " + level)
        // and the pose model rests for two minutes: swipes go on by the motion rules alone
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) PoseCheck.rest(120_000)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()          // re-apply fullscreen every time we come back
    }

    override fun onDestroy() {
        Kiosk.main.removeCallbacks(retryLoad)
        Kiosk.main.removeCallbacks(watchdog)
        Kiosk.main.removeCallbacks(restartNow)
        Kiosk.main.removeCallbacks(netWatch)
        Kiosk.main.removeCallbacks(aliveTick)
        Kiosk.main.removeCallbacks(barTick)
        Kiosk.main.removeCallbacks(memoryWatch)
        Kiosk.main.removeCallbacks(reclaimFront)
        if (Kiosk.activity === this) Kiosk.activity = null
        if (::video.isInitialized) video.stop()          // let go of the decoder with the screen
        if (::camera.isInitialized) camera.stop(null)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- native pane (Vitro work, phase 1)

    /** Start the native renderer when it is switched on and the mirror is set up. False = use the web player as always. */
    private fun startNative(): Boolean {
        val p = Kiosk.prefs(this)
        val url = p.getString("url", "") ?: ""
        if (Kiosk.renderer(this) != "native" || url.isEmpty() || p.getBoolean("pairing", false)) return false
        // Crash breaker: "native_running" is set while native mode starts and cleared once a pane has shown for a minute (or native
        // hands back to the web player). Still set at the next start = the last run died during native mode. Twice in a row and
        // the mirror goes back to the web player by itself, so a native bug can never leave it restarting over and over.
        if (p.getBoolean("native_running", false)) {
            val strikes = p.getInt("native_strikes", 0) + 1
            if (strikes >= 2) {
                p.edit().putInt("native_off_for", AppUpdate.versionCode(this)).putInt("native_strikes", 0).putBoolean("native_running", false).commit()
                Kiosk.log("native", "the app stopped twice in native mode before it settled: the web player until the next app update")
                nativeGaveUp = "the app stopped twice in native mode, so this app version uses the web player"
                return false
            }
            p.edit().putInt("native_strikes", strikes).commit()
        }
        p.edit().putBoolean("native_running", true).commit()
        return try {
            native = com.nimrod.mirrorkiosk.pane.NativePaneHost(root, url, p.getString("token", "") ?: "",
                onShown = {
                    hideSplash()
                    Kiosk.main.postDelayed({ if (native?.drawing == true) nativeSettled() }, 60_000)
                },
                toWeb = { why -> Kiosk.main.post { useWebPlayer(why) } },
                toNative = { closeWebPage() })
            true
        } catch (e: Exception) {
            Kiosk.log("native", "could not start (" + e.javaClass.simpleName + "): web player")
            false
        }
    }

    /** The native renderer handed the screen back: start the browser engine and load the page, as without it. */
    /** Native mode has shown a pane for a minute without trouble: the crash breaker starts again from zero. */
    private fun nativeSettled() {
        Kiosk.prefs(this).edit().putBoolean("native_running", false).putInt("native_strikes", 0).commit()
    }

    /** A pane the native renderer can't draw: the browser shows it (the native client keeps listening and takes back the next one). */
    private fun useWebPlayer(why: String) {
        // posted from park(): two quick swipes can draw the next pane natively before this runs, and that pane needs no browser
        if (native?.drawing == true) return
        nativeSettled()
        nativeGaveUp = why
        Kiosk.log("native", "web player for this pane: " + why)
        if (!sessionUp()) newSession()
        loadPage()
    }

    /** The native renderer draws again: close the browser page, so the engine lets go of the page's memory. Main thread. */
    private fun closeWebPage() {
        Kiosk.main.removeCallbacks(retryLoad)
        Kiosk.main.removeCallbacks(restartNow)
        if (::video.isInitialized) video.stop()
        if (::camera.isInitialized) camera.stop(null)
        if (sessionUp()) try { view.releaseSession(); session.close() } catch (e: Exception) { /* already gone */ }
        Kiosk.freeEngineMemory("the native renderer took the screen back")
        nativeGaveUp = null
    }

    /** A browser page is open (a session was made and not closed since). */
    private fun sessionUp(): Boolean = ::session.isInitialized && session.isOpen

    /** What the native renderer is doing, for /status ("off" when the switch is off). */
    /** The native renderer while it is showing the pane (null in web mode, or after it handed over to the web player). */
    fun nativePane(): com.nimrod.mirrorkiosk.pane.NativePaneHost? = native?.takeIf { it.active }

    fun nativeStatus(): String = native?.takeIf { it.active }?.status ?: if (Kiosk.renderer(this) == "native") "web player" + (nativeGaveUp?.let { ": $it" } ?: "") else "off"

    /** Why the native renderer handed the screen back this run (shown in /renderer and /status). */
    private var nativeGaveUp: String? = null

    /**
     * A picture of what the screen shows now (GET /screen/capture): how Home Assistant sees the mirror, and how the native drawing of a
     * pane is compared with the web one. Main thread. Native mode draws the app's own views into the picture; web mode asks the browser
     * engine for its page (its surface cannot be drawn like a view, and a native video on top is not in it). Never the camera, never
     * kept: [done] gets the picture or a plain reason. [scale] 0.25 to 1 of the screen's size.
     */
    /** Gesture research (test builds): the frame a cursor can be drawn in, over the pane (screen captures include it). */
    fun overlayRoot(): FrameLayout = root

    fun captureScreen(scale: Float, done: (Bitmap?, String?) -> Unit) {
        val w = (root.width * scale).toInt()
        val h = (root.height * scale).toInt()
        if (w <= 0 || h <= 0) { done(null, "the screen is not laid out yet"); return }
        if (native?.drawing == true || !sessionUp()) {
            try {
                // with the screen off Android runs no layout passes, so a pane shown since then has no sizes yet: lay it out here first
                if (root.isLayoutRequested) {
                    root.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY))
                    root.layout(root.left, root.top, root.right, root.bottom)
                }
                val pic = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(pic)
                canvas.scale(scale, scale)
                root.draw(canvas)
                // a video plays in a TextureView, which a software canvas cannot draw: put its current frame in by hand
                video.frame()?.let { (frame, at) ->
                    canvas.drawBitmap(frame, null, at, null)
                    frame.recycle()
                }
                // the same for browser boxes (issue #33): a GeckoView comes out solid white on a software canvas, so ask each box's
                // engine for its picture and draw it at the box's spot; one that gives none in 3 s gets a labelled placeholder
                val boxes = com.nimrod.mirrorkiosk.pane.PaneIsland.boxesIn(root)
                val rootAt = IntArray(2).also { root.getLocationInWindow(it) }
                val spots = boxes.map { b ->
                    val at = IntArray(2).also { b.asView.getLocationInWindow(it) }
                    val x = (at[0] - rootAt[0]).toFloat(); val y = (at[1] - rootAt[1]).toFloat()
                    android.graphics.RectF(x, y, x + b.asView.width, y + b.asView.height)
                }
                val join = com.nimrod.mirrorkiosk.pane.CaptureJoin(boxes.size) { done(pic, null) }
                val timeUp = Runnable {
                    for (i in join.timeUp()) boxes[i].drawPlaceholder(canvas, spots[i])
                    join.settle()
                }
                boxes.forEachIndexed { i, b ->
                    b.capture({ shot ->
                        if (join.answer(i)) canvas.drawBitmap(shot, null, spots[i], null)
                        shot.recycle()
                        join.settle()
                        if (!join.open) Kiosk.main.removeCallbacks(timeUp)
                    }, {
                        if (join.answer(i)) b.drawPlaceholder(canvas, spots[i])
                        join.settle()
                        if (!join.open) Kiosk.main.removeCallbacks(timeUp)
                    })
                }
                join.settle()                                                  // no boxes: done now
                if (join.open) Kiosk.main.postDelayed(timeUp, 3000)
            } catch (e: OutOfMemoryError) {
                done(null, "not enough memory for the picture")
            }
            return
        }
        try {
            view.capturePixels().accept({ full ->
                if (full == null) done(null, "the browser engine gave no picture")
                else if (scale >= 1f) done(full, null)
                else {
                    val small = Bitmap.createScaledBitmap(full, w, h, true)
                    if (small !== full) full.recycle()
                    done(small, null)
                }
            }, { e -> done(null, "the browser engine could not take the picture (" + (e?.javaClass?.simpleName ?: "no reason") + ")") })
        } catch (e: Exception) {
            done(null, "the browser engine could not take the picture (" + e.javaClass.simpleName + ")")
        }
    }

    // ---------------------------------------------------------------- page / session

    private fun newSession() {
        val s = GeckoSession()

        s.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                lastStartedUri = url
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                Kiosk.lastFinishedMs = Kiosk.mono()
                if (!success) {                      // this load did not finish: try again shortly
                    Kiosk.pageOk = false
                    Kiosk.log("page_stop", "the load did not finish well, trying again soon")
                    Kiosk.noteCantReach()
                    scheduleRetry()
                } else if (errorPageShown) {         // only the black "can't reach it" page loaded: the retry is already queued
                    errorPageShown = false
                    Kiosk.pageOk = false
                } else if (!pageCanBeLoaded()) {     // not set up, pairing, or only the engine's empty start page finished: keep the screen as it is
                    Kiosk.log("page_stop", "only the empty start page finished; the pairing code or loading screen stays")
                } else {                             // the real page loaded: nothing left to retry
                    Kiosk.pageOk = true
                    Kiosk.lastLoadMs = Kiosk.mono()
                    stallsInRow = 0
                    if (Kiosk.boot.reach(BootTimeline.Step.PAGE)) Kiosk.log("page_loaded", Kiosk.boot.secondsTo(BootTimeline.Step.PAGE).toString() + " s after the app started")
                    Kiosk.main.removeCallbacks(retryLoad)
                    hideSplash()
                }
            }
        }

        // If the engine's process dies, build a fresh session and load the page again.
        s.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) { Kiosk.log("engine_crash"); restartSession() }
            override fun onKill(session: GeckoSession) { Kiosk.log("engine_killed"); restartSession() }
        }

        // Network not up yet (the mirror's Wi-Fi takes a couple of minutes after boot): show a
        // black page instead of Firefox's white error page, and keep retrying.
        s.navigationDelegate = object : GeckoSession.NavigationDelegate {
            // Navigation lock: the engine (GeckoView 143) is the last one Mozilla made for Android 6 and gets no more security
            // fixes, so the page may only ever be the Home Assistant address the mirror was given (same scheme, host and port)
            // or our own black waiting page. Links, redirects and scripts that try to go anywhere else are refused.
            // New windows (window.open, target=_blank) are refused too: onNewSession is not overridden, which denies them.
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny> {
                val page = Kiosk.prefs(this@MainActivity).getString("url", "") ?: ""
                val ok = request.uri == BLACK_PAGE || request.uri == "about:blank" || Origins.same(request.uri, page)
                if (!ok) { Kiosk.blockedLoads++; Kiosk.log("blocked_load", Origins.of(request.uri) ?: "not a web address") }
                return GeckoResult.fromValue(if (ok) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError
            ): GeckoResult<String>? {
                Kiosk.pageOk = false
                errorPageShown = true
                Kiosk.log("load_error", "code=" + error.code + " category=" + error.category + " " + PageAddress.hostPort(Kiosk.prefs(this@MainActivity).getString("url", "")))
                Kiosk.noteCantReach()
                showSplash(getString(R.string.splash_waiting))
                scheduleRetry()
                return GeckoResult.fromValue(BLACK_PAGE)
            }
        }

        s.open(runtime(this))
        view.setSession(s)
        session = s
    }

    // Crash backoff: a page that crashes the engine every time would otherwise rebuild it in a tight loop.
    // Crashes close together wait longer each time (1 s, 5 s, 15 s, 1 min, 5 min); 10 calm minutes reset it.
    private var lastCrashMs = 0L
    private var crashesInRow = 0
    private val restartNow = Runnable {
        if (native?.drawing == true) { native?.reload(); return@Runnable }
        if (sessionUp()) try { session.close() } catch (e: Exception) { /* already gone */ }
        newSession()
        loadPage()
    }

    private fun restartSession() {
        Kiosk.main.post {
            val now = Kiosk.mono()
            crashesInRow = if (now - lastCrashMs > 600_000) 0 else crashesInRow + 1
            lastCrashMs = now
            Kiosk.engineRestarts++
            val waits = longArrayOf(1_000, 5_000, 15_000, 60_000, 300_000)
            showSplash(getString(R.string.splash_starting))
            Kiosk.main.removeCallbacks(restartNow)
            Kiosk.main.postDelayed(restartNow, waits[minOf(crashesInRow, waits.size - 1)])
        }
    }

    private fun scheduleRetry() {
        Kiosk.main.removeCallbacks(retryLoad)
        Kiosk.main.postDelayed(retryLoad, 10_000)
    }

    /** True once there is a page address to show, the pairing code is not up, and what finished was not the engine's empty start page
     *  (see PairLogic.finishedLoadIsPage). */
    private fun pageCanBeLoaded(): Boolean {
        val p = Kiosk.prefs(this)
        return PairLogic.finishedLoadIsPage(p.getString("url", ""), p.getBoolean("pairing", false), lastStartedUri)
    }

    private fun loadPage() {
        val p = Kiosk.prefs(this)
        val url = p.getString("url", "") ?: ""
        if (native?.drawing == true && url.isNotEmpty() && !p.getBoolean("pairing", false)) { native?.reload(); return }
        if (!sessionUp()) newSession()
        if (url.isEmpty() || p.getBoolean("pairing", false)) {          // nothing to show yet (or pairing again): show the pairing code instead of staying blank
            showPairingScreen()
            return
        }
        val token = p.getString("token", "") ?: ""
        // A fresh attempt: forget that the last one ended on the black "can't reach it" page. A failed load reports
        // onPageStop(success = false), which never cleared this flag, so the first GOOD load after Wi-Fi came up was
        // mistaken for the black page and the loading screen stayed up over a working page (fixed in app 0.12.0).
        errorPageShown = false
        Kiosk.loadStartedMs = Kiosk.mono()
        Kiosk.log("load_start", Origins.of(url) ?: "address not understood")
        // The mirror page reads "#t=<token>" once, stores it, and strips it from the address.
        // BYPASS_CACHE: always fetch the page fresh from Home Assistant, so a new index.html shows up
        // on the next reload instead of Firefox serving its stored copy.
        session.load(
            GeckoSession.Loader()
                .uri(if (token.isNotEmpty()) "$url#t=$token" else url)
                .flags(GeckoSession.LOAD_FLAGS_BYPASS_CACHE)
        )
    }

    /** The launch screen for a mirror that is not set up: the six-digit code to enter in Glass Panes, and this mirror's address. */
    private var pairingAddress = ""             // the address the pairing screen shows now ("" = none yet), see barTick
    private var pairingAddressTicks = 0

    fun showPairingScreen() {
        Kiosk.pageOk = false
        val ip = PairLogic.localAddress()
        pairingAddress = ip
        val text = getString(R.string.splash_pairing, PairLogic.pretty(Kiosk.pair.code)) +
            (if (ip.isNotEmpty()) "\n" + getString(R.string.splash_pairing_address, ip) else "")
        showSplash(text, "tree")
    }

    fun reloadPage() {
        if (::camera.isInitialized) camera.stop(null)    // the new page asks again if its pane has a camera
        // A full load (rather than a plain reload) also re-supplies the token if storage was wiped.
        loadPage()
    }

    private fun handleIntent(intent: Intent?, startup: Boolean) {
        val e = intent?.extras
        // Wi-Fi from the installer: handed to Android at once and taken out of the intent, so the password is not kept anywhere here
        if (e != null && e.containsKey("wifi_ssid")) {
            val ssid = e.getString("wifi_ssid")
            val pass = e.getString("wifi_pass")
            val hidden = e.getString("wifi_hidden") == "1"
            intent.removeExtra("wifi_ssid"); intent.removeExtra("wifi_pass"); intent.removeExtra("wifi_hidden")
            thread(name = "wifi-setup", isDaemon = true) { WifiSetup.join(applicationContext, ssid, pass, hidden) }
        }
        var changed = false
        val ed = Kiosk.prefs(this).edit()
        e?.getString("url")?.let { ed.putString("url", it); changed = true }
        e?.getString("token")?.let { ed.putString("token", it); changed = true }
        e?.getString("key")?.let { ed.putString("key", it) }
        e?.getString("pair")?.let { ed.putBoolean("pairing", it == "1"); changed = true }          // --es pair 1: show the pairing code again
        e?.getString("webhook")?.let { ed.putString("presence_webhook", it) }
        e?.getString("alive_webhook")?.let { ed.putString("alive_webhook", it) }
        e?.getString("speaker_bass")?.let { ed.putBoolean("speaker_bass", it != "0") }              // --es speaker_bass 0: the old, thin sound
        e?.getString("speaker_eq")?.let { ed.putBoolean("speaker_eq", it != "0") }                  // --es speaker_eq 0: the bass without the curve
        e?.getString("rotation")?.let {
            if (it in Kiosk.orientations) { ed.putString("orientation", it); Kiosk.orientation = it; applyOrientation() }
        }
        if (e != null && e.containsKey("brightness")) {
            val b = e.getInt("brightness", -1)
            ed.putInt("brightness", b)
            Kiosk.brightnessPct = b
            applyBrightness()
        }
        ed.apply()
        SpeakerBass.keep(this)
        if (startup || changed) loadPage()
    }

    // ---------------------------------------------------------------- launch screen

    /**
     * The black launch screen: the lemon glass panes tree (see [loadSplashFrames]), the loading bar, and words only when they are
     * needed (owner, Dec 6, 2026): the pairing code, a step that is taking longer than usual, or a problem after the start.
     * The tree can be switched off (setting "boot_logo", GET /boot/screen?logo=0); the bar stays. The pairing screen always shows it.
     */
    private fun buildSplash() {
        val dm = resources.displayMetrics
        val picW = minOf((dm.widthPixels * 0.7f).toInt(), 720)
        splashPic = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        splashText = TextView(this).apply {
            setTextColor(Color.argb(190, 0x6b, 0xc3, 0x70))      // the brand's soft green
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
        }
        // The loading bar: a dim track with a fill that grows as the start-up steps are done (see BootTimeline)
        barFill = View(this).apply { setBackgroundColor(Color.rgb(0x6b, 0xc3, 0x70)) }
        barTrack = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(60, 255, 255, 255))
            addView(barFill, FrameLayout.LayoutParams(1, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        splashStep = TextView(this).apply {
            setTextColor(Color.rgb(0xe0, 0xa0, 0x30))            // only shown when a step is slow, so always amber
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
        }
        splash = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            addView(splashPic, LinearLayout.LayoutParams(picW * 7 / 10, picW * 7 / 10 * 392 / 400))   // the tree is nearly square
            addView(splashText, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (24 * dm.density).toInt()
            })
            addView(barTrack, LinearLayout.LayoutParams(picW * 6 / 10, (6 * dm.density).toInt()).apply {
                topMargin = (22 * dm.density).toInt()
            })
            addView(splashStep, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (10 * dm.density).toInt()
            })
        }
    }

    /**
     * Frames tree_00 .. tree_23 (res/drawable-nodpi): the lemon glass panes tree rustling, 10 fps on a loop (owner, Nov 30, 2026;
     * made by the same script as the image's boot animation). Since app 1.2.0 it is the start-up logo too, in place of the old
     * "GLASS PANES" lettering (owner, Dec 6, 2026). Read when the launch screen is shown and dropped again when it is hidden,
     * so a mirror with ~950 MB does not hold the decoded frames for nothing.
     */
    private fun loadSplashFrames(): AnimationDrawable {
        val anim = AnimationDrawable()
        var i = 0
        while (true) {
            val id = resources.getIdentifier("tree_%02d".format(i++), "drawable", packageName)
            if (id == 0) break
            anim.addFrame(resources.getDrawable(id, theme), 100)
        }
        anim.isOneShot = false
        return anim
    }

    /** Whether the tree shows while starting up (setting "boot_logo", on by default). */
    private fun bootLogo() = Kiosk.prefs(this).getBoolean("boot_logo", true)

    /** What the launch screen shows right now: the tree, the bar, and words only when needed (see [buildSplash]). */
    private fun refreshSplash() {
        val pairing = splashArt == "tree"
        val booting = !pairing && !Kiosk.boot.fullyBooted()
        val slow = booting && Kiosk.boot.stuck()
        val show = { on: Boolean -> if (on) View.VISIBLE else View.GONE }
        splashPic.visibility = if (pairing || bootLogo()) View.VISIBLE else View.GONE
        barTrack.visibility = show(booting)
        splashStep.visibility = show(slow)                       // while starting, the only words are the step that is slow
        // the pairing code, or a problem after the start (the page failed to load, the engine restarts); never while starting
        splashText.visibility = show(!booting && splashText.text.isNotEmpty())
        if (booting) {
            val w = barTrack.width
            if (w > 0) {
                val lp = barFill.layoutParams
                lp.width = maxOf(2, w * Kiosk.boot.percent() / 100)
                barFill.layoutParams = lp
            }
            barFill.setBackgroundColor(if (slow) Color.rgb(0xe0, 0xa0, 0x30) else Color.rgb(0x6b, 0xc3, 0x70))
            if (slow) splashStep.text = cantReach() ?: Kiosk.boot.problemLine()
        } else if (!pairing && splashArt == "boot" && splashText.visibility == View.VISIBLE) {
            cantReach()?.let { splashText.text = it + "\n" + getString(R.string.splash_cant_reach_help) }
        }
    }

    /** "Can't reach Home Assistant at 192.0.2.5:8123 · 3 min" once loading the page has failed for a minute, else null. A mirror
     *  whose Home Assistant moved to a new address (a router restart) used to show only the amber bar, for as long as it stayed on. */
    private fun cantReach(): String? {
        // only once Wi-Fi is up: before that the step that is slow is Wi-Fi, not Home Assistant
        val online = Kiosk.boot.reachedAtMs(BootTimeline.Step.NETWORK) ?: return null
        val s = minOf(Kiosk.cantReachS(), (Kiosk.mono() - online) / 1000)
        if (s < PageAddress.CANT_REACH_AFTER_S) return null
        return PageAddress.cantReachLine(PageAddress.hostPort(Kiosk.prefs(this).getString("url", "")), s)
    }

    /** The boot logo setting changed (GET /boot/screen): show or hide the tree at once if the launch screen is up. */
    fun bootLogoChanged() { if (splash.visibility == View.VISIBLE) refreshSplash() }

    // Once a second while the launch screen is up: grow the bar, and turn it amber with one line of words when a step is slow.
    // After the start has finished (a later "can't reach Home Assistant") the bar is hidden: it only describes starting up.
    private val barTick = object : Runnable {
        override fun run() {
            if (splash.visibility != View.VISIBLE) return
            // The pairing screen is often drawn before Wi-Fi has an address (right after the installer, or at boot, where Wi-Fi
            // takes about 2.5 minutes), so it showed the code with no address and never caught up (app 1.2.2 and older). Check
            // every 3 s and draw it again when the address appears or changes.
            if (splashArt == "tree" && ++pairingAddressTicks % 3 == 0 && PairLogic.localAddress() != pairingAddress) {
                showPairingScreen()
                return
            }
            refreshSplash()
            Kiosk.main.postDelayed(this, 1_000)
        }
    }

    fun showSplash(message: String, art: String = "boot") {
        splashText.text = message
        splashArt = art
        Kiosk.main.removeCallbacks(barTick)
        splash.animate().cancel()
        splash.alpha = 1f
        if (splash.visibility != View.VISIBLE) splash.visibility = View.VISIBLE
        if (splashAnim == null) splashAnim = loadSplashFrames().also { splashPic.setImageDrawable(it) }
        refreshSplash()                                          // right away, so the words never flash up before the first tick
        Kiosk.main.post(barTick)
        splash.post { splashAnim?.let { if (!it.isRunning) it.start() } }
    }

    /** The page's heartbeat reached the control server, so the real page is running. That is the strongest proof there is,
     *  so take the loading screen away even if the load bookkeeping missed the moment it loaded (safety net, app 0.12.0). */
    fun pageAlive() {
        if (!Kiosk.pageOk) {
            Kiosk.pageOk = true
            Kiosk.log("page_alive", "the page is running but was marked not loaded; loading screen hidden")
        }
        hideSplash()
    }

    fun hideSplash() {
        if (splash.visibility != View.VISIBLE) return
        Kiosk.main.removeCallbacks(barTick)
        splash.animate().alpha(0f).setDuration(400).withEndAction {
            splash.visibility = View.GONE
            splashAnim?.stop()
            splashPic.setImageDrawable(null)           // let go of the frames
            splashAnim = null
        }
    }

    // ---------------------------------------------------------------- listening sign

    /** Show the mic sign (main thread). A native video draws above every view, so then a short system note is shown as well. */
    fun showListenSign(state: ListenSign.State) {
        val sign = listenSign ?: return
        val was = sign.state
        sign.show(state)
        if (::video.isInitialized && video.isUp && state != was && (state == ListenSign.State.LISTENING || state == ListenSign.State.THINKING)) {
            android.widget.Toast.makeText(this, if (state == ListenSign.State.THINKING) R.string.voice_thinking else R.string.voice_listening,
                android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------------------------------------------------------- video

    /**
     * Plays a looping, silent video with Android's own player (the browser engine cannot start a video
     * decoder on this device). Safe to call again with the same address: nothing restarts. A different address
     * swaps in place with no black gap: the last frame stays up until the new video draws (VideoLayer.kt).
     */
    fun playVideo(url: String) = video.play(url)

    fun stopVideo() = video.stop()

    /** A live camera over the page, in the box its widget asked for (camera/CameraLayer.kt). null = playing, else why not. */
    fun startCamera(entity: String, box: com.nimrod.mirrorkiosk.camera.CameraLogic.Box, look: com.nimrod.mirrorkiosk.camera.CameraView.Look): String? = camera.start(entity, box, look)
    fun stopCamera(entity: String?) = camera.stop(entity)
    val cameraStatus: String get() = if (::camera.isInitialized) camera.status else com.nimrod.mirrorkiosk.camera.CameraLogic.statusJson(null, "stopped")

    // ---------------------------------------------------------------- screen

    /** Make the (invisible-anyway) home wallpaper plain black, once, so no green leaf flashes at boot. */
    private fun blackWallpaperOnce() {
        val prefs = Kiosk.prefs(this)
        if (prefs.getBoolean("black_wallpaper", false)) return
        thread(name = "black-wallpaper", isDaemon = true) {
            try {
                val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.BLACK)
                WallpaperManager.getInstance(applicationContext).setBitmap(bmp)
                prefs.edit().putBoolean("black_wallpaper", true).apply()
            } catch (e: Exception) {
                // Not worth failing over; the wallpaper stays as it was.
            }
        }
    }

    /** Turn the picture as the owner chose (Kiosk.orientation). The panel is landscape-native, so this is what makes a
     *  portrait mirror stand up without changing any Android system setting. "auto" leaves it to Android. */
    fun applyOrientation() {
        requestedOrientation = when (Kiosk.orientation) {
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "portrait_reverse" -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            "landscape_reverse" -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    /** 0..100 percent window brightness, or -1 for the system default. With "Screen follows presence" on, the away level while
     *  nobody is there (Kiosk.shownBrightness); Kiosk.brightnessPct stays the level asked for. */
    fun applyBrightness(rise: Boolean = false) {
        Kiosk.main.post { Kiosk.tellLight() }                   // once this is done
        rising?.let { Kiosk.main.removeCallbacks(it) }          // any other change of light stops a rise that is still going
        rising = null
        val pct = Kiosk.shownBrightness(this)
        val ms = Kiosk.riseMs(this)
        val from = shownPct
        // someone walked up and Fade in is set: go up from the away level over ms (PresenceLight.rise) instead of at once
        val to = if (pct < 0) systemPct() else pct.toFloat()
        updateVeil(pct == 0, ms)
        native?.setResting(pct == 0)
        if (::video.isInitialized) video.setResting(pct == 0)
        if (PresenceLight.snaps(rise, ms, from, to)) {
            // from dark: the light at its level at once, and the pane fades in (the veil here, the web player through /light)
            Kiosk.litCount++
            setWindowLevel(pct.toFloat())
            return
        }
        if (rise && ms > 0 && from >= 0f && to > from) {
            val began = Kiosk.mono()
            val step = object : Runnable {
                override fun run() {
                    val gone = Kiosk.mono() - began
                    if (gone >= ms) { rising = null; setWindowLevel(pct.toFloat()); return }
                    setWindowLevel(PresenceLight.rise(from, to, gone, ms))
                    Kiosk.main.postDelayed(this, PresenceLight.RISE_STEP_MS)
                }
            }
            rising = step
            step.run()
            return
        }
        setWindowLevel(pct.toFloat())
    }

    private var rising: Runnable? = null
    private var veil: View? = null

    /**
     * The pane fade for the native renderer (the web player does the same itself, from /light): while the screen is dark and Fade
     * in is set, a black sheet lies over the pane; when the light comes back it fades away over the fade time, so the pane rises out
     * of the glass from 0 to 100 %. A sheet over everything rather than the pane's own alpha, so browser boxes and video go with it.
     */
    private fun updateVeil(dark: Boolean, ms: Int) {
        if (native == null) { veil?.let { it.animate().cancel(); it.visibility = View.GONE }; return }
        val v = veil ?: View(this).also {
            it.setBackgroundColor(Color.BLACK)
            it.translationZ = 1000f                   // above the panes and anything added over them later
            it.visibility = View.GONE
            veil = it
            root.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        if (dark && ms > 0) {
            v.animate().cancel()
            v.alpha = 1f
            v.visibility = View.VISIBLE
            return
        }
        if (dark || v.visibility != View.VISIBLE) return
        v.animate().cancel()
        v.animate().alpha(0f).setDuration(ms.toLong()).withEndAction { v.visibility = View.GONE }.start()
    }
    private var shownPct = -1f            // the level last put on the window (-1 = Android's own)

    /** 0..100 on the window, or below 0 for Android's own level. */
    private fun setWindowLevel(pct: Float) {
        val lp = window.attributes
        lp.screenBrightness =
            if (pct < 0f) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            else pct.coerceIn(0f, 100f) / 100f
        window.attributes = lp
        shownPct = if (pct < 0f) -1f else pct.coerceIn(0f, 100f)
    }

    /** Android's own brightness as 0..100 (the end of a rise when nothing was asked for). */
    private fun systemPct(): Float = try {
        android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) * 100f / 255f
    } catch (e: Exception) { 100f }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    companion object {
        private const val BLACK_PAGE =
            "data:text/html,<html><body style='background:%23000;margin:0'></body></html>"

        private var runtime: GeckoRuntime? = null
        /** The engine switches the running engine was started with (EngineConfig); /engine says when saved ones differ. */
        @Volatile var engineRunning = EngineConfig.Settings()
        val engineGpu: Boolean get() = engineRunning.gpuProcess
        val engineCrash: Boolean get() = engineRunning.crashHelper

        /**
         * Brings the page back to the front, over whatever app is there, and puts the app's own rotation back (the other app may
         * have changed Android's). singleTask: the running page comes forward as it is, nothing reloads.
         */
        fun bringToFront(ctx: android.content.Context, why: String) {
            Kiosk.log("front", why)
            val i = Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            try { ctx.startActivity(i) } catch (e: Exception) { Kiosk.log("front", "could not: " + e.javaClass.simpleName) }
            Kiosk.activity?.applyOrientation()
        }

        /** The engine can only be created once per process, so keep it here. */
        fun runtime(ctx: Context): GeckoRuntime {
            runtime?.let { return it }
            // remote debugging and about:config only in debug builds: a release mirror should not expose the page to anyone with a cable
            val debuggable = (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
            val builder = GeckoRuntimeSettings.Builder()
                .remoteDebuggingEnabled(debuggable)
                .aboutConfigEnabled(debuggable)
                // a page's console.log lines go to Android's log only in debug builds: a release mirror has no one reading logcat, and
                // a browser box's script errors reach the diary anyway (island_error, through /frames)
                .consoleOutput(debuggable)
            val p = Kiosk.prefs(ctx)
            // One CSS pixel = one glass pixel. The board reports 240 dpi, so the engine would otherwise make the page 720x1280 CSS
            // pixels and the player would shrink its 1080x1920 canvas by 2/3 to fit, leaving every line and letter edge to land
            // between physical pixels. At density 1 the window is 1080x1920 and the canvas is drawn unscaled. Only for the Glass
            // Panes player (or no address yet, as before pairing): any other page someone points the app at keeps Android's size.
            val savedUrl = p.getString("url", "") ?: ""
            if (savedUrl.isEmpty() || savedUrl.contains("/glass_panes/player/")) {
                builder.displayDensityOverride(1.0f)
                Kiosk.log("engine", "density 1 (one CSS pixel per glass pixel)")
            }
            // the memory switches (EngineConfig, GET /engine/tune): all as Firefox has them by default, so no file and no change unless chosen
            engineRunning = Kiosk.engineSettings(ctx)
            val yaml = EngineConfig.yaml(engineRunning)
            if (yaml != null) {
                try {
                    val f = java.io.File(ctx.filesDir, "geckoview-config.yaml")
                    f.writeText(yaml)
                    builder.configFilePath(f.path)
                    Kiosk.log("engine", EngineConfig.json(engineRunning, false))
                } catch (e: Exception) {
                    engineRunning = EngineConfig.Settings()
                    Kiosk.log("engine", "could not write the engine settings (" + e.javaClass.simpleName + "); started as Firefox has them")
                }
            }
            return GeckoRuntime.create(ctx.applicationContext, builder.build()).also { runtime = it }
        }
    }
}
