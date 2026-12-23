package com.nimrod.mirrorkiosk

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import java.io.File

/**
 * Small shared state between the screen (MainActivity) and the web server (ControlService).
 * Everything the server needs to read is @Volatile so it can be read from its own thread.
 */
object Kiosk {
    const val PORT = 8099

    /** Anything that touches the screen has to run on the main thread; post it here. */
    val main = Handler(Looper.getMainLooper())

    @Volatile var activity: MainActivity? = null
    @Volatile var pageOk = false
    @Volatile var lastLoadMs = 0L
    @Volatile var blockedLoads = 0         // page loads refused by the navigation lock (anything but the Home Assistant page)
    @Volatile var engineRestarts = 0       // times the browser engine crashed or was killed and was rebuilt
    @Volatile var lastAliveMs = 0L         // the last heartbeat from the player page (GET /alive from the mirror itself)
    @Volatile var loadStartedMs = 0L       // when the latest page load was started (0 = none yet)
    @Volatile var lastFinishedMs = 0L      // when a page load last finished, well or badly. A load started after this has not ended yet
    @Volatile var shownPane = ""           // the pane the player last said it is showing
    @Volatile var cantReachSinceMs = 0L    // the first failed try to reach Home Assistant since the page last showed (0 = none)
    @Volatile var browserBoxes = 0         // browser boxes on the native pane now showing (0 on the web engine or with none)
    @Volatile var boxesPaused = 0          // widgets on the native pane now showing that would need a browser box, skipped for memory
    @Volatile var criticalRounds = 0       // MemoryWatch rounds in a row at critical memory
    @Volatile var skipBoxes = false        // memory has stayed critical: the next pane skips its browser boxes (MemoryWatch.skipBoxes)
    @Volatile var bootId = 0               // counts every start of the app, kept across restarts and power cycles
    val pair = PairLogic()                 // the code shown while the mirror is not set up (see PairLogic)
    val boot = BootTimeline { mono() }     // the steps of this start, for the loading bar and /status
    @Volatile var eventLog: EventLog? = null
    @Volatile var videoState = "stopped"      // stopped | starting | playing | error <what>/<extra>
    @Volatile var brightnessPct = -1          // -1 = system default, otherwise 0..100
    @Volatile var litCount = 0                // walk-ups that put the light on from dark (/light `lit`; PresenceLight.snaps)

    /** How the picture is turned. The panel is landscape-native, so a portrait mirror needs "portrait" or "portrait_reverse"
     *  (they are the two ways up; one of them is upside down on a given mount). "auto" leaves it to Android. */
    val orientations = listOf("auto", "portrait", "portrait_reverse", "landscape", "landscape_reverse")
    @Volatile var orientation = "auto"
    /** Milliseconds since the device booted. Every "how long ago" sum in the app uses this, because it never jumps.
     *  The wall clock does: the mirror has no clock battery, so after a power cut it can start in 1970 and leap 56 years
     *  forward when Wi-Fi sets the time, which used to make every timer think the start had taken forever (app 0.12.0).
     *  The wall clock is kept only for showing people when something happened (the "ms" in the diary). */
    fun mono(): Long = android.os.SystemClock.elapsedRealtime()

    /** A try to reach Home Assistant failed (the page did not load, or the native renderer lost Home Assistant). */
    fun noteCantReach() { if (cantReachSinceMs == 0L) cantReachSinceMs = mono() }

    /** Seconds the page has failed to reach Home Assistant, or 0 while it shows (or nothing has failed yet). */
    fun cantReachS(): Long {
        if (pageOk) { cantReachSinceMs = 0L; return 0L }
        val since = cantReachSinceMs
        return if (since == 0L) 0L else (mono() - since) / 1000
    }

    val startedMs = mono()

    /** Once per run: number this start, open the saved diary and write the first line. Safe to call again. */
    @Synchronized fun init(ctx: Context) {
        if (eventLog != null) return
        val app = ctx.applicationContext
        val p = prefs(app)
        bootId = p.getInt("boot_id", 0) + 1
        p.edit().putInt("boot_id", bootId).apply()
        eventLog = EventLog(File(app.filesDir, "events.log"))
        log("app_start", "version=" + versionName(app) + " device_up=" + (android.os.SystemClock.elapsedRealtime() / 1000) + "s")
        Roots.install(app)
        System.setProperty("http.agent", AppName.userAgent(versionName(app), android.os.Build.VERSION.RELEASE))
        // A crash is written to the diary first (kind, message, where), then Android handles it as before (the app restarts).
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                val at = e.stackTrace.take(4).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }
                log("crash", thread.name + ": " + e.javaClass.simpleName + ": " + (e.message ?: "") + " at " + at)
            } catch (ignored: Throwable) { }
            before?.uncaughtException(thread, e)
        }
    }

    /** Adds one line to the diary (/log). Never put a token in it; the diary also blanks the obvious ones. */
    fun log(kind: String, detail: String = "") {
        eventLog?.add(bootId, (mono() - startedMs) / 1000, System.currentTimeMillis(), kind, detail)
    }

    // ---- Screen follows presence (PresenceLight): the level asked for (brightnessPct) vs the level shown right now ----
    fun screenFollowsPresence(ctx: Context): Boolean = prefs(ctx).getBoolean("presence_screen", false)
    fun awayBrightness(ctx: Context): Int = prefs(ctx).getInt("away_brightness", 0)

    fun dimmedForNobody(ctx: Context): Boolean =
        PresenceLight.dimmed(screenFollowsPresence(ctx), prefs(ctx).getBoolean("presence", true), Presence.state, Presence.told)

    /** The brightness to put on the window now: what was asked for, or the away level while nobody is there. -1 = Android's own. */
    fun shownBrightness(ctx: Context): Int = PresenceLight.shown(brightnessPct, awayBrightness(ctx), dimmedForNobody(ctx))

    fun riseMs(ctx: Context): Int = prefs(ctx).getInt("presence_fade_ms", 0)

    /** Whoever waits for the light to change (/light) looks again now. */
    val lightChanged = Object()
    fun tellLight() = synchronized(lightChanged) { lightChanged.notifyAll() }

    /** Put the right level on the screen (from any thread). rise = someone just walked up: go up over riseMs instead of at once. */
    fun applyLight(rise: Boolean = false) { main.post { activity?.applyBrightness(rise) } }

    // Recovery and reporting settings, all changed with /recovery/tune (ranges and rules are in Recovery.kt)
    fun loadTimeoutS(ctx: Context): Int = prefs(ctx).getInt("load_timeout_s", Recovery.DEFAULT_LOAD_TIMEOUT_S)
    fun restartAfterMin(ctx: Context): Int = prefs(ctx).getInt("restart_after_min", Recovery.DEFAULT_RESTART_AFTER_MIN)
    fun reloadHours(ctx: Context): Int = prefs(ctx).getInt("reload_hours", Recovery.DEFAULT_RELOAD_HOURS)
    fun aliveReportS(ctx: Context): Int = prefs(ctx).getInt("alive_report_s", Recovery.DEFAULT_ALIVE_REPORT_S)
    fun reclaimFrontS(ctx: Context): Int = prefs(ctx).getInt("reclaim_front_s", Recovery.DEFAULT_RECLAIM_FRONT_S)

    fun recoveryJson(ctx: Context): String =
        "{\"load_timeout_s\":" + loadTimeoutS(ctx) + ",\"restart_after_min\":" + restartAfterMin(ctx) +
            ",\"reload_hours\":" + reloadHours(ctx) + ",\"alive_report_s\":" + aliveReportS(ctx) + ",\"reclaim_front_s\":" + reclaimFrontS(ctx) + "}"

    /** The engine switches as saved (EngineConfig.Settings); the running engine uses what it was started with (MainActivity.engineRunning). */
    fun engineSettings(ctx: Context): EngineConfig.Settings {
        val p = prefs(ctx)
        return EngineConfig.Settings(
            gpuProcess = p.getBoolean("engine_gpu_process", false),     // off by default from 1.2.0 (EngineConfig)
            crashHelper = p.getBoolean("engine_crash_helper", false),   // off by default from 1.2.0 (EngineConfig)
            imageCache = p.getInt("engine_image_cache", 0),
            imageExpireS = p.getInt("engine_image_expire_s", 0),
            backCache = p.getBoolean("engine_back_cache", true),
            frameRate = p.getInt("engine_frame_rate", 0),
            keepProcess = p.getBoolean("engine_keep_process", false),   // off by default from 1.0.0 (EngineConfig)
        )
    }

    fun saveEngineSettings(ctx: Context, s: EngineConfig.Settings) {
        prefs(ctx).edit()
            .putBoolean("engine_gpu_process", s.gpuProcess).putBoolean("engine_crash_helper", s.crashHelper)
            .putInt("engine_image_cache", s.imageCache).putInt("engine_image_expire_s", s.imageExpireS)
            .putBoolean("engine_back_cache", s.backCache).putInt("engine_frame_rate", s.frameRate)
            .putBoolean("engine_keep_process", s.keepProcess)
            .commit()
    }

    @Volatile var memoryFrees = 0          // times the engine was asked to free what it can (/engine/minimize, trim warnings)
    @Volatile var lastMemoryFreeMs = 0L

    /**
     * Ask the browser engine to free what it can: caches, decoded pictures, unused JavaScript memory. This is what about:memory's
     * "Minimize memory usage" does (the "memory-pressure" / "heap-minimize" notice, three times a second apart, so things freed by one
     * round can be collected by the next). GeckoView has no public call for it (Mozilla bug 1454752); GeckoAppShell.notifyObservers is
     * public in GeckoView 143, the last version this mirror can run, so it cannot change under us. Returns false when it was skipped
     * because the last one was less than [minGapMs] ago.
     */
    @Volatile var lowMemorySignals = 0     // times the engine was told again that memory is still low (MemoryWatch)

    /** The stronger signal GeckoView itself uses for critical memory: drop caches, decoded images and textures. */
    fun signalLowMemory(why: String) {
        lowMemorySignals++
        log("engine_low_memory", why)
        try { org.mozilla.gecko.GeckoAppShell.notifyObservers("memory-pressure", "low-memory") }
        catch (e: Throwable) { log("engine_low_memory", "failed: " + e.javaClass.simpleName) }
    }

    fun freeEngineMemory(why: String, minGapMs: Long = 5_000): Boolean {
        val now = mono()
        if (lastMemoryFreeMs != 0L && now - lastMemoryFreeMs < minGapMs) return false
        lastMemoryFreeMs = now
        memoryFrees++
        log("engine_free", why)
        for (i in 0 until 3) main.postDelayed({
            try { org.mozilla.gecko.GeckoAppShell.notifyObservers("memory-pressure", "heap-minimize") }
            catch (e: Throwable) { if (i == 0) log("engine_free", "failed: " + e.javaClass.simpleName) }
        }, i * 1000L)
        return true
    }

    /**
     * "native" (the pane drawn with Android views, pane/NativePaneHost.kt; the default from app 1.0.0, owner Nov 28) or "web" (the
     * player in the browser engine). "web" when someone chose it (/renderer?mode=web), or while this very app version had to give
     * native up (it stopped twice in native mode: "native_off_for" holds that versionCode), so the next app update tries native again.
     */
    fun renderer(ctx: Context): String {
        val p = prefs(ctx)
        if (p.getString("renderer", "native") == "web") return "web"
        return if (p.getInt("native_off_for", -1) == AppUpdate.versionCode(ctx)) "web" else "native"
    }

    fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("kiosk", Context.MODE_PRIVATE)

    /** The app's version as installed (versionName from build.gradle.kts, which follows the repo release). */
    fun versionName(ctx: Context): String =
        try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "unknown" }
        catch (e: Exception) { "unknown" }

    private val pssKept = KeptReading<Pair<List<Int>, Boolean>, LongArray>(55_000, 60_000)      // see memoryJson
    private fun mb(kb: Long): Long = if (kb < 0) -1 else (kb + 512) / 1024   // kB -> whole MB, rounded; -1 = unknown

    /** One value from /proc/meminfo in kB, or -1. */
    private fun procMemKb(name: String): Long =
        try {
            File("/proc/meminfo").useLines { lines ->
                lines.firstOrNull { it.startsWith("$name:") }
                    ?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLongOrNull() ?: -1L
            }
        } catch (e: Exception) { -1L }

    /**
     * Real memory numbers measured on the device right now (nothing here is estimated), as JSON for /status:
     *   total_mb / available_mb / low_memory / threshold_mb   Android's own view of the whole device
     *   free_mb / cached_mb                                   straight from /proc/meminfo
     *   app_pss_mb          the app's main process
     *   engine_pss_mb       the browser engine's own processes (content, GPU, ...), all started by this app
     *   app_total_pss_mb    app_pss_mb + engine_pss_mb
     *   processes           each of this app's processes with its own pss_mb
     *   presence_enabled    whether camera presence is switched on, so readings can be compared with and without
     *   trim_level          Android's last "free memory" level for this app (getMyMemoryState; 15 = RUNNING_CRITICAL), app 1.2.1+
     *   browser_boxes       browser boxes on the pane now showing, so a blank dashboard card can be tied to memory (issue #32)
     *   boxes_paused        widgets on that pane shown as paused instead of in a browser box, because memory stayed critical
     * "pss" is the memory a process really holds, with shared pages divided between the processes using them. Android walks every
     * page of every process for it, so one measurement serves for 55 s: the web player's video and camera widgets ask /status
     * every 2 s, and Home Assistant every 30 s and at each change of the page or the screen.
     */
    fun memoryJson(ctx: Context): String {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val myPid = android.os.Process.myPid()
        val mine = ctx.packageName
        val procs = try {
            am.runningAppProcesses.orEmpty().filter { it.processName == mine || it.processName.startsWith("$mine:") }
        } catch (e: Exception) { emptyList() }
        val presenceOn = prefs(ctx).getBoolean("presence", true)
        val pids = (procs.map { it.pid } + myPid).distinct().sorted()
        val pss = pssKept.get(pids to presenceOn, mono()) {
            try { am.getProcessMemoryInfo(pids.toIntArray()).map { it.totalPss.toLong() }.toLongArray() } catch (e: Exception) { null }
        }
        var appKb = 0L; var engineKb = 0L
        val list = StringBuilder()
        if (pss != null) {
            for (i in pids.indices) {
                val kb = pss[i]
                val name = procs.firstOrNull { it.pid == pids[i] }?.processName ?: mine
                if (pids[i] == myPid) appKb += kb else engineKb += kb
                if (list.isNotEmpty()) list.append(',')
                list.append("{\"name\":\"").append(name.replace("\"", "'")).append("\",\"pss_mb\":").append(mb(kb)).append('}')
            }
        }
        val trim = try {
            val me = ActivityManager.RunningAppProcessInfo(); ActivityManager.getMyMemoryState(me); me.lastTrimLevel
        } catch (e: Exception) { 0 }
        return "{\"total_mb\":${info.totalMem / 1048576}," +
            "\"available_mb\":${info.availMem / 1048576}," +
            "\"low_memory\":${info.lowMemory}," +
            "\"threshold_mb\":${info.threshold / 1048576}," +
            "\"free_mb\":${mb(procMemKb("MemFree"))}," +
            "\"cached_mb\":${mb(procMemKb("Cached"))}," +
            "\"app_pss_mb\":${mb(appKb)}," +
            "\"engine_pss_mb\":${mb(engineKb)}," +
            "\"app_total_pss_mb\":${mb(appKb + engineKb)}," +
            "\"processes\":[$list]," +
            "\"trim_level\":$trim," +
            "\"browser_boxes\":$browserBoxes," +
            "\"boxes_paused\":$boxesPaused," +
            "\"presence_enabled\":$presenceOn}"
    }
}
