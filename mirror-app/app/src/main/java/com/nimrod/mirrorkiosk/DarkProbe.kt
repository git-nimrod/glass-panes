package com.nimrod.mirrorkiosk

import kotlin.math.abs

/**
 * Presence research, TEST BUILDS: a silent recording for tuning presence in a dark room (GET /probe/dark?s=180, rows from
 * /probe/dark/rows?from=0). For each presence look it keeps only numbers: the picture's brightness, how many of the 16 x 12
 * squares changed at several thresholds ([THRESHOLDS], after the whole-room shift is taken out), the shift, and whether presence
 * said someone was there and the camera was on its dark settings. Nothing is shown on the screen (it would light the room), and no
 * picture is kept or sent. One walk-in with the lights off then shows which threshold would have caught it and what noise costs.
 */
object DarkProbe {
    val THRESHOLDS = intArrayOf(2, 3, 4, 6, 10)
    private const val MAX_ROWS = 2400
    @Volatile var running = false; private set
    private var startMs = 0L; private var stopMs = 0L
    private val rows = ArrayList<IntArray>()

    /** Squares that changed by more than each threshold, beyond the whole-room shift (as Presence counts them). Pure. */
    fun counts(prev: IntArray, cur: IntArray, thresholds: IntArray = THRESHOLDS): IntArray {
        if (prev.size != cur.size || cur.isEmpty()) return IntArray(thresholds.size)
        var shift = 0
        for (i in cur.indices) shift += cur[i] - prev[i]
        shift /= cur.size
        return IntArray(thresholds.size) { k -> cur.indices.count { abs(cur[it] - prev[it] - shift) > thresholds[k] } }
    }

    fun start(seconds: Int): String? {
        if (running) return "already recording"
        if (Presence.state != "running") return "presence must be on and running (it is ${Presence.state})"
        synchronized(rows) { rows.clear() }
        startMs = Kiosk.mono(); stopMs = startMs + seconds * 1000L; running = true
        Kiosk.log("probe", "dark recording for $seconds s")
        return null
    }

    /** One presence look (called from Presence on its thread). */
    fun onLook(now: Long, prev: IntArray, cur: IntArray, brightness: Int, present: Boolean, dark: Boolean) {
        if (!running) return
        if (now >= stopMs) { running = false; Kiosk.log("probe", "dark recording done: ${synchronized(rows) { rows.size }} looks"); return }
        var shift = 0
        for (i in cur.indices) shift += cur[i] - prev[i]
        shift /= maxOf(1, cur.size)
        val c = counts(prev, cur)
        synchronized(rows) {
            if (rows.size < MAX_ROWS) rows.add(intArrayOf((now - startMs).toInt(), brightness, *c, shift, if (present) 1 else 0, if (dark) 1 else 0))
        }
    }

    fun json(): String {
        val n = synchronized(rows) { rows.size }
        return "{\"running\":$running,\"rows\":$n,\"columns\":[\"t_ms\",\"brightness\"," +
            THRESHOLDS.joinToString(",") { "\"changed_over_$it\"" } + ",\"shift\",\"present\",\"dark\"],\"squares\":192}"
    }

    fun rowsJson(from: Int): String {
        val page = synchronized(rows) { rows.drop(from.coerceAtLeast(0)).take(300).map { it.joinToString(",", "[", "]") } }
        val total = synchronized(rows) { rows.size }
        return "{\"ok\":true,\"from\":$from,\"total\":$total,\"rows\":[" + page.joinToString(",") + "]}"
    }
}
