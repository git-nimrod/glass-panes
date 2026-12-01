package com.nimrod.mirrorkiosk.pane

import java.util.Calendar
import java.util.TimeZone

/**
 * Text the native pane shows that must read exactly like the player: the digital clock (widgets.js clockPieces/clockLine) and the
 * dates (timebits.js DATE_FORMATS/dateText, and widgets.js's original "Tuesday, Nov 24"). Pure, so it is unit-tested.
 */
object PaneText {
    val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    val FULL_MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
    private val WEEKDAYS = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
    private val DAY_IDS = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")

    /** One moment in the display's time zone: year, month 1-12, day, hour 0-23, minute, second, weekday name, weekday id. */
    data class Parts(val y: Int, val mo: Int, val d: Int, val h: Int, val mi: Int, val s: Int, val wd: String, val day: String)

    fun parts(epochMs: Long, zone: String?): Parts {
        val tz = zone?.let { TimeZone.getTimeZone(it) }?.takeIf { it.id == zone } ?: TimeZone.getDefault()
        val c = Calendar.getInstance(tz).apply { timeInMillis = epochMs }
        val dow = c.get(Calendar.DAY_OF_WEEK) - 1
        return Parts(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.HOUR_OF_DAY),
            c.get(Calendar.MINUTE), c.get(Calendar.SECOND), WEEKDAYS[dow], DAY_IDS[dow])
    }

    private fun pad(v: Int) = v.toString().padStart(2, '0')

    /** The digital clock's line: 12 h by default ("9:05"), 24 h ("09:05"), seconds, and AM/PM only when hide_meridiem is false. */
    fun clockLine(p: Parts, o: Map<String, Any?>): String {
        val h24 = o.str("format") == "24h"
        val h = if (h24) pad(p.h) else (p.h % 12).let { if (it == 0) 12 else it }.toString()
        val sec = if (o.bool("show_seconds")) ":" + pad(p.s) else ""
        val ap = if (!h24 && o["hide_meridiem"] == false) (if (p.h < 12) " AM" else " PM") else ""
        return h + ":" + pad(p.mi) + sec + ap
    }

    val DATE_FORMATS = mapOf(
        "weekday_month_day" to "W, m d", "weekday_full_month_day" to "W, M d", "weekday_month_day_year" to "W, M d, Y", "weekday_day_month" to "W d M",
        "weekday_day_month_year" to "W d M Y", "short_weekday_month_day" to "w, m d", "short_weekday_day_month" to "w d m", "month_day" to "m d",
        "day_month" to "d m", "month_day_year" to "M d, Y", "day_month_year" to "d M Y", "weekday" to "W", "mdy" to "N/D/y", "mdy_long" to "N/D/Y",
        "dmy" to "D/N/y", "dmy_long" to "D/N/Y", "dmy_dots" to "D.N.Y", "dmy_dashes" to "D-N-Y", "iso" to "Y-N-D",
    )

    /** A date in one of the date widget's formats (an unknown or missing format is the original "Tuesday, Nov 24"). */
    fun dateText(p: Parts, format: String?): String {
        val pattern = DATE_FORMATS[format ?: ""] ?: PaneExtras.DATE_FORMATS[format ?: ""] ?: DATE_FORMATS.getValue("weekday_month_day")
        val b = StringBuilder()
        for (c in pattern) b.append(when (c) {
            'W' -> p.wd; 'w' -> p.wd.substring(0, 3); 'M' -> FULL_MONTHS[p.mo - 1]; 'm' -> MONTHS[p.mo - 1]
            'd' -> p.d.toString(); 'D' -> pad(p.d); 'N' -> pad(p.mo); 'Y' -> p.y.toString(); 'y' -> pad(p.y % 100)
            else -> c.toString()
        })
        return b.toString()
    }

    /** The date widget's whole line: prefix + the date (a day_offset moves it by whole days). */
    fun dateLine(epochMs: Long, zone: String?, o: Map<String, Any?>): String {
        val off = ((o.num("day_offset") ?: 0.0) * 86_400_000).toLong()
        val p = parts(epochMs + off, zone)
        val wk = o.str("show_week")?.takeIf { it != "none" }
        return (o.str("prefix") ?: "") + dateText(p, o.str("format")) + (if (wk != null) "  ·  Week " + (if (wk == "us") usWeek(p.y, p.mo, p.d) else isoWeek(p.y, p.mo, p.d)) else "")
    }

    private fun civil(y: Int, mo: Int, d: Int): Long = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear(); set(y, mo - 1, d) }.timeInMillis / 86_400_000L
    /** timebits.js isoWeek: weeks start Monday, week 1 holds the year's first Thursday. */
    fun isoWeek(y: Int, mo: Int, d: Int): Int {
        val t = civil(y, mo, d); val day = Math.floorMod(t + 4, 7L).toInt().let { if (it == 0) 7 else it }   // 1970-01-01 was a Thursday
        val th = t + 4 - day
        val c = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = th * 86_400_000L }
        val start = civil(c.get(java.util.Calendar.YEAR), 1, 1)
        return Math.ceil(((th - start) + 1) / 7.0).toInt()
    }
    /** timebits.js usWeek: weeks start Sunday, week 1 holds January 1st. */
    fun usWeek(y: Int, mo: Int, d: Int): Int {
        val t = civil(y, mo, d); val jan1 = civil(y, 1, 1); val jan1Day = Math.floorMod(jan1 + 4, 7L)
        return Math.floor(((t - jan1) + jan1Day) / 7.0).toInt() + 1
    }

    /** util.js seeded(): the player's small repeatable random numbers (a linear congruential generator on 32 bits). */
    fun seeded(seed: Long): () -> Double {
        var s = seed and 0xFFFFFFFFL
        return { s = (s * 1664525L + 1013904223L) and 0xFFFFFFFFL; s / 4294967296.0 }
    }

    /**
     * The message widget's words (widgets.js message): the bound entity's state when it has one, else one of `lines`, the same one
     * the player shows (picked from the time, changing every `rotate_minutes`, 30 by default), with `prefix` and `suffix` around it.
     */
    fun messageLine(nowMs: Long, opts: Map<String, Any?>, state: String?): String {
        var t = if (state != null && state !in setOf("unknown", "unavailable", "")) state else ""
        val lines = opts["lines"].list().map { jsString(it) }
        if (t.isEmpty() && lines.isNotEmpty()) {
            val minutes = opts.num("rotate_minutes")?.takeIf { it != 0.0 } ?: 30.0
            val rnd = seeded(Math.floor(nowMs / (minutes * 60000)).toLong())
            rnd()
            t = lines[Math.floor(rnd() * lines.size).toInt()]
        }
        return if (t.isEmpty()) "" else (opts.str("prefix") ?: "") + t + (opts.str("suffix") ?: "")
    }

    /** CSS white-space: normal, which every player text uses: runs of spaces, tabs and newlines are one space, none at the ends. */
    fun collapse(s: String): String = s.replace(Regex("[ \\t\\n\\r\\u000c]+"), " ").trim()

    private fun zoneOf(zone: String?): TimeZone = zone?.let { TimeZone.getTimeZone(it) }?.takeIf { it.id == zone } ?: TimeZone.getDefault()

    /** util.js time.dayStart: 00:00 of the day [offset] days from [nowMs]'s day, in the display's zone. */
    fun dayStart(nowMs: Long, offset: Int, zone: String?): Long {
        val c = Calendar.getInstance(zoneOf(zone)).apply { timeInMillis = nowMs }
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        c.add(Calendar.DAY_OF_MONTH, offset)
        return c.timeInMillis
    }

    fun sameDay(a: Long, b: Long, zone: String?): Boolean { val x = parts(a, zone); val y = parts(b, zone); return x.y == y.y && x.mo == y.mo && x.d == y.d }

    /** util.js time.shortTime: "9", "12:30" (no am/pm). */
    fun shortTime(t: Long, zone: String?): String { val p = parts(t, zone); val h = if (p.h % 12 == 0) 12 else p.h % 12; return if (p.mi == 0) "$h" else "$h:" + pad(p.mi) }

    /** util.js time.time24: "09:05". */
    fun time24(t: Long, zone: String?): String { val p = parts(t, zone); return pad(p.h) + ":" + pad(p.mi) }
}
