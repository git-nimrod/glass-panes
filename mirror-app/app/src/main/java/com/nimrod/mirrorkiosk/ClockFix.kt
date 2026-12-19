package com.nimrod.mirrorkiosk

import android.content.Context

/**
 * Puts the mirror's clock right from Home Assistant's. The mirror has no clock battery: after a power cut it starts in 1970, and on
 * the tested mirror Android's own network time never fixed it (16 minutes after Wi-Fi was up the clock still said Dec 31, 1969),
 * so the clock widget showed the wrong time and every https picture failed ("certificate not valid until"). A network without
 * internet access (a common IoT setup) never gets network time at all. Home Assistant is always reachable, and every answer it
 * sends carries a Date header: that is the time used here. Setting the clock needs SET_TIME, which Android grants only to the app
 * built into the image, and Android gives an UPDATE of a built-in app only the privileged permissions that the copy in the image
 * asked for: on images made before this, the clock stays wrong (seen on the tested mirror). Then the gap is kept as [offsetMs] and
 * everything the native pane draws (clocks, dates, "updated at") uses [now], so the mirror shows the right time anyway. Only https
 * (certificate dates) and the web player still see Android's wrong clock until a new image or network time fixes it.
 */
object ClockFix {
    /** Before this the clock cannot be right (2025-01-01): look every watchdog round until it is fixed. */
    const val SANE_MS = 1_735_689_600_000L
    /** A clock this far from Home Assistant's is set. Smaller drifts are left to Android. */
    const val OFF_BY_MS = 60_000L
    /** With a sane clock, compare again this often. */
    const val EVERY_MS = 6 * 3600_000L

    /** Should the clock be set to [haMs]? Only from a believable Home Assistant time, and only when it is clearly off. */
    fun shouldSet(wallMs: Long, haMs: Long): Boolean = haMs >= SANE_MS && Math.abs(wallMs - haMs) > OFF_BY_MS

    /** Is a look due? [lastMs] is Kiosk.mono() of the last look (0 = never). */
    fun due(wallMs: Long, nowMono: Long, lastMs: Long): Boolean = wallMs < SANE_MS || lastMs == 0L || nowMono - lastMs >= EVERY_MS

    /** Home Assistant's time minus Android's, when Android's is wrong and may not be set by us (0 otherwise). */
    @Volatile var offsetMs = 0L; private set

    /** For /status: how far Android's clock is behind Home Assistant's while the pane draws Home Assistant's time (0 = it agrees). */
    fun json(): String = "{\"offset_s\":" + (offsetMs / 1000) + "}"

    /** The time to show people: Android's clock, corrected by [offsetMs]. */
    fun now(): Long = System.currentTimeMillis() + offsetMs

    @Volatile private var lastLookMs = 0L
    @Volatile private var busy = false
    @Volatile private var refusedLogged = false

    /** Called by MainActivity's watchdog. [pageUrl] is the saved Home Assistant page; its origin is asked for the time. */
    fun maybeCheck(ctx: Context, pageUrl: String, nowMono: Long) {
        if (pageUrl.isEmpty() || busy || !due(System.currentTimeMillis(), nowMono, lastLookMs)) return
        busy = true
        lastLookMs = nowMono
        val app = ctx.applicationContext
        Thread {
            try {
                val origin = com.nimrod.mirrorkiosk.pane.NativePaneHost.originOf(pageUrl)
                val conn = java.net.URL("$origin/manifest.json").openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 5000; conn.readTimeout = 5000; conn.requestMethod = "HEAD"; conn.useCaches = false
                val before = System.currentTimeMillis()
                val ha = try { conn.responseCode; conn.date } finally { conn.disconnect() }
                if (!shouldSet(before, ha)) {
                    if (ha >= SANE_MS && offsetMs != 0L) { offsetMs = 0L; Kiosk.log("clock_ok", "Android's clock is right again") }
                    return@Thread
                }
                try {
                    (app.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager).setTime(ha)
                    offsetMs = 0L
                    Kiosk.log("clock_set", "was " + iso(before) + ", now " + iso(ha) + " (Home Assistant's clock)")
                } catch (e: SecurityException) {
                    offsetMs = ha - before
                    if (!refusedLogged) { refusedLogged = true; Kiosk.log("clock_wrong", "clock says " + iso(before) + ", Home Assistant " + iso(ha) + "; this app may not set it (the image's copy never asked to), so the pane draws Home Assistant's time") }
                }
            } catch (e: Exception) {
                // Home Assistant not reachable yet (or https with a certificate the wrong clock rejects): the next round tries again
            } finally { busy = false }
        }.start()
    }

    private fun iso(ms: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms)) + " UTC"
}
