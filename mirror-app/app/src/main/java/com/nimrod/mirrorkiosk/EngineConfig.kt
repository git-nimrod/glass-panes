package com.nimrod.mirrorkiosk

/**
 * Memory switches for the browser engine (GeckoView 143), for the mirror's ~930 MB of RAM. Every one is left as Firefox has it until
 * someone changes it (GET /engine/tune) and measures with /status, except keep_process, which is off from app 1.0.0 on (owner,
 * Nov 30, 2026, after the measurement below), and crash_helper and gpu_process, off from app 1.2.0 on (see below):
 *
 *  - gpu_process=false: draw in the app's own process instead of a separate GPU process (pref `layers.gpu-process.enabled`). On the
 *    tested mirror the GPU process went away but the app grew, so the net saving is modest. Off by default from app 1.2.0 (owner,
 *    Dec 6, 2026): test build 1.2.0.3 on a native pane with a heavy-snow browser box held 314 MB with it off against 337 MB on
 *    (363 vs 348 MB available), and every stress pane drew as fast or faster (heavy snow on a web pane 57 to 60 fps, worst stall
 *    500 to 17 ms). /engine/tune?gpu_process=1 brings it back.
 *  - crash_helper=false: no crash reporter process (environment variable `MOZ_CRASHREPORTER_DISABLE`). Off by default from app 1.2.0:
 *    nothing on the mirror reads its reports, and Glassworks measured it on a Lululemon mirror being killed and started again 18 times
 *    in 43 minutes for memory (their research notes, Dec 2026). /engine/tune?crash_helper=1 brings it back.
 *  - image_cache=N (4..32): decoded pictures may use 1/N of the RAM (pref `image.mem.surfacecache.size_factor`, Firefox: 4, a quarter,
 *    about 230 MB here). 8 = an eighth.
 *  - image_expire_s=S (5..60): a decoded picture nobody draws may be thrown away after S seconds (pref
 *    `image.mem.surfacecache.min_expiration_ms`, Firefox: 60 s).
 *  - back_cache=false: keep no old pages for "back" (pref `browser.sessionhistory.max_total_viewers` = 0; Firefox keeps a few). The
 *    mirror never goes back, so this only frees memory after a reload.
 *  - frame_rate=F (15..60): draw animations at most F times a second (pref `layout.frame_rate`, Firefox: the screen's rate).
 *  - keep_process=false: let a web page's content process end when its last page closes (`dom.ipc.keepProcessesAlive.web` = 0;
 *    GeckoView 143 keeps 1) and start no spare one in advance (`dom.ipc.processPrelaunch.enabled` = false). On the mirror a closed
 *    browser box (a WebRTC camera, a dashboard card) left its content process holding memory, and Android at trim level 10, for
 *    10+ minutes. The next box then has to start a process again (slower to appear). Defaults read from GeckoView 143's own
 *    greprefs.js. Measured on the tested mirror (Nov 30, 2026, test build 1.0.0.5, a native pane with one Wyze WebRTC camera box,
 *    80 s after switching back to a native pane): on (Firefox's own) the app held 297 MB with the 71 MB page process still alive,
 *    451 MB available; off, the page process was gone within 20 s: 243 MB, 474 MB available. The GPU process (~44 MB) and the
 *    engine's own share of the app (~100 MB) stay either way once a box has opened.
 *
 * Pref names and defaults were read from Firefox 143's StaticPrefList.yaml (research notes, Nov 24 2026). GeckoView reads them from a
 * small YAML file at start-up (GeckoRuntimeSettings.configFilePath), so a change applies at the next app start. Pure Kotlin: tested.
 */
object EngineConfig {
    data class Settings(
        val gpuProcess: Boolean = false,  // true = Firefox's own; off since 1.2.0
        val crashHelper: Boolean = false, // true = Firefox's own; off since 1.2.0
        val imageCache: Int = 0,          // 0 = Firefox's own (4)
        val imageExpireS: Int = 0,        // 0 = Firefox's own (60 s)
        val backCache: Boolean = true,
        val frameRate: Int = 0,           // 0 = Firefox's own (the screen's rate)
        val keepProcess: Boolean = false, // true = Firefox's own (keep one web content process, prelaunch a spare); off since 1.0.0
    ) {
        /** Everything exactly as Firefox has it: then no file is written at all. */
        val isFirefox: Boolean get() = this == FIREFOX
    }

    /** Firefox's own settings (gpu_process, keep_process and crash_helper on). The app's default differs in those three. */
    val FIREFOX = Settings(gpuProcess = true, keepProcess = true, crashHelper = true)

    val IMAGE_CACHE = 4..32
    val IMAGE_EXPIRE_S = 5..60
    val FRAME_RATE = 15..60

    /** The YAML text for the chosen switches, or null when everything is left as Firefox has it (then no file is used at all). */
    fun yaml(s: Settings): String? {
        if (s.isFirefox) return null
        val prefs = StringBuilder()
        if (!s.gpuProcess) prefs.append("  layers.gpu-process.enabled: false\n")
        if (s.imageCache in IMAGE_CACHE) prefs.append("  image.mem.surfacecache.size_factor: ").append(s.imageCache).append('\n')
        if (s.imageExpireS in IMAGE_EXPIRE_S) prefs.append("  image.mem.surfacecache.min_expiration_ms: ").append(s.imageExpireS * 1000).append('\n')
        if (!s.backCache) prefs.append("  browser.sessionhistory.max_total_viewers: 0\n")
        if (s.frameRate in FRAME_RATE) prefs.append("  layout.frame_rate: ").append(s.frameRate).append('\n')
        if (!s.keepProcess) prefs.append("  dom.ipc.keepProcessesAlive.web: 0\n  dom.ipc.processPrelaunch.enabled: false\n")
        val sb = StringBuilder("# written by Mirror Kiosk (EngineConfig.kt); changed with GET /engine/tune\n")
        if (prefs.isNotEmpty()) sb.append("prefs:\n").append(prefs)
        if (!s.crashHelper) sb.append("env:\n  MOZ_CRASHREPORTER_DISABLE: 1\n")
        return sb.toString()
    }

    /** The old two-switch form (everything else as Firefox has it), kept for the tests and anything that still calls it. */
    fun yaml(gpuProcess: Boolean, crashHelper: Boolean): String? = yaml(FIREFOX.copy(gpuProcess = gpuProcess, crashHelper = crashHelper))

    /** "0"/"1"/"false"/"true"/"off"/"on" as a switch, or null when it is none of those. */
    fun flag(value: String?): Boolean? = when (value?.lowercase()) {
        "1", "true", "on" -> true
        "0", "false", "off" -> false
        else -> null
    }

    /** A number setting: 0 (or "default") puts Firefox's own value back; anything else must be inside [range]. null = not understood. */
    fun number(value: String?, range: IntRange): Int? {
        if (value == null) return null
        if (value.equals("default", ignoreCase = true)) return 0
        val n = value.toIntOrNull() ?: return null
        return if (n == 0 || n in range) n else null
    }

    /**
     * Apply the arguments of /engine/tune to [s]. Returns the new settings, or an error text naming the first argument that is wrong
     * (then nothing is changed).
     */
    fun tune(s: Settings, args: Map<String, String>): Pair<Settings?, String?> {
        var out = s
        args["gpu_process"]?.let { v -> out = out.copy(gpuProcess = flag(v) ?: return null to "gpu_process must be 0 or 1") }
        args["crash_helper"]?.let { v -> out = out.copy(crashHelper = flag(v) ?: return null to "crash_helper must be 0 or 1") }
        args["back_cache"]?.let { v -> out = out.copy(backCache = flag(v) ?: return null to "back_cache must be 0 or 1") }
        args["keep_process"]?.let { v -> out = out.copy(keepProcess = flag(v) ?: return null to "keep_process must be 0 or 1") }
        args["image_cache"]?.let { v -> out = out.copy(imageCache = number(v, IMAGE_CACHE) ?: return null to "image_cache must be 4..32, or 0 for Firefox's own") }
        args["image_expire_s"]?.let { v -> out = out.copy(imageExpireS = number(v, IMAGE_EXPIRE_S) ?: return null to "image_expire_s must be 5..60, or 0 for Firefox's own") }
        args["frame_rate"]?.let { v -> out = out.copy(frameRate = number(v, FRAME_RATE) ?: return null to "frame_rate must be 15..60, or 0 for Firefox's own") }
        return out to null
    }

    fun json(s: Settings, pending: Boolean): String =
        "{\"gpu_process\":" + s.gpuProcess + ",\"crash_helper\":" + s.crashHelper + ",\"image_cache\":" + s.imageCache +
            ",\"image_expire_s\":" + s.imageExpireS + ",\"back_cache\":" + s.backCache + ",\"frame_rate\":" + s.frameRate + ",\"keep_process\":" + s.keepProcess +
            ",\"restart_needed\":" + pending + "}"

    fun json(gpuProcess: Boolean, crashHelper: Boolean, pending: Boolean): String =
        json(Settings(gpuProcess = gpuProcess, crashHelper = crashHelper), pending)
}
