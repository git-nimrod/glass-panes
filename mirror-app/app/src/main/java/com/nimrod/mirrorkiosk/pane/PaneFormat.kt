package com.nimrod.mirrorkiosk.pane

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Calendar
import java.util.TimeZone

/**
 * An entity's raw value in words, exactly like the player: a port of custom_components/glass_panes/player/format.js describe() (and
 * util.js strictNumber, formatNumber). Times say "in 5 min" or "yesterday 9 pm", durations "1 h 15 min", numbers get the player's
 * rounding and thousands commas, and states Home Assistant's own words ("Open", "Away"). Shared cases (pane/format.cases.json in the
 * app's test resources, expected answers made by the player) keep the two the same. Pure apart from the state words, which are given.
 */
class PaneFormat(private val words: Map<String, Any?>) {
    data class Shown(val text: String, val n: Double)

    class Options(
        val domain: String? = null, val deviceClass: String? = null, val format: String? = null, val decimals: Int? = null,
        val thousands: Boolean? = null, val rawState: Boolean = false, val durationUnit: String? = null, val zone: String? = null,
    )

    fun stateWord(domain: String?, deviceClass: String?, state: String): String? {
        val d = words[domain ?: return null].obj().takeIf { it.isNotEmpty() } ?: return null
        val own = deviceClass?.let { d[it].obj()[state] as? String }
        return own ?: d["_"].obj()[state] as? String
    }

    fun describe(raw: Any?, o: Options, now: Long): Shown {
        val format = o.format ?: "auto"
        if (raw == null || raw == "") return Shown("-", Double.NaN)
        if (format == "raw") return Shown(jsString(raw), strictNumber(raw))
        if (format == "duration") durationText(raw, o.durationUnit)?.let { return Shown(it, strictNumber(raw)) }
        if (raw is Boolean) return Shown(if (raw) "Yes" else "No", Double.NaN)
        if (raw is List<*>) return Shown(raw.filter { it != null && it !is Map<*, *> && it !is List<*> }.joinToString(", ") { jsString(it) }.ifEmpty { "-" }, Double.NaN)
        if (raw is Map<*, *>) return Shown("-", Double.NaN)
        val text = jsString(raw)
        val timeish = format != "auto" || o.domain in TIME_DOMAINS || o.deviceClass == "timestamp" || o.deviceClass == "date"
        if (timeish || ISO_DATETIME.matches(text) || ISO_DATE.matches(text)) moment(text, format, o.zone, now)?.let { return Shown(it, Double.NaN) }
        val n = strictNumber(raw)
        if (!n.isNaN()) return Shown(formatNumber(n, o.decimals, o.thousands), n)
        if (!o.rawState) stateWord(o.domain, o.deviceClass, text)?.let { return Shown(it, Double.NaN) }
        return Shown(text, Double.NaN)
    }

    /**
     * format.js tableCell: one table cell's text and the raw value its style rules look at. [col] is {source, attribute, text, format,
     * decimals, unit, duration_unit}; [st] the row entity's state (null: missing).
     */
    fun tableCell(col: Map<String, Any?>, st: Map<String, Any?>?, entityId: String, zone: String?, now: Long): Pair<String, Any?> {
        if (col.str("source") == "text") return (col.str("text") ?: "") to (col.str("text") ?: "")
        val a = st?.get("attributes").obj()
        if (col.str("source") == "name") {
            val text = a.str("friendly_name")?.takeIf { it.isNotEmpty() } ?: entityId.split(".").drop(1).joinToString(".").replace("_", " ").ifEmpty { "-" }
            return text to text
        }
        if (st == null) return "-" to null
        val raw = if (col.str("source") == "attribute") a[col.str("attribute") ?: ""] else st["state"]
        if (raw == null || raw == "" || raw == "unavailable" || raw == "unknown") return "-" to null
        val domain = entityId.substringBefore('.')
        var text = if (col.str("format") == "number") {
            val n = strictNumber(raw); if (n.isNaN()) "-" else formatNumber(n, col.num("decimals")?.toInt())
        } else describe(raw, Options(domain, if (col.str("source") == "attribute") null else a.str("device_class"), col.str("format"),
            col.num("decimals")?.toInt(), null, false, col.str("duration_unit"), zone), now).text
        val isNum = !strictNumber(raw).isNaN() && col.str("format") !in setOf("time", "date", "datetime", "duration")
        val unit = col.str("unit") ?: if (col.str("source") == "state") (a.str("unit_of_measurement") ?: "") else ""
        if (isNum && unit.isNotEmpty() && text != "-") text += (if (Regex("^[%°]").containsMatchIn(unit)) "" else " ") + unit
        return text to (if (raw is Map<*, *> || raw is List<*>) null else raw)
    }

    companion object {
        private val TIME_DOMAINS = setOf("button", "scene", "event", "notify", "input_button", "image", "date", "datetime", "time", "input_datetime")
        val ISO_DATETIME = Regex("^(\\d{4})-(\\d{2})-(\\d{2})[T ](\\d{2}):(\\d{2})(:(\\d{2})(\\.(\\d+))?)?(Z|[+-]\\d{2}:?\\d{2})?$")
        private val ISO_DATE = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$")
        private val CLOCK = Regex("^(\\d{1,2}):(\\d{2})(:\\d{2})?$")
        private val NUMERIC = Regex("^[-+]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][-+]?\\d+)?$")
        private val SHORT_DAYS = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

        /** util.js strictNumber: a number only if the whole text is one, and not with a leading zero (a ZIP code is text). */
        fun strictNumber(v: Any?): Double {
            if (v is Double) return if (v.isFinite()) v else Double.NaN
            if (v is Number) return v.toDouble()
            val t = (if (v == null) "" else jsString(v)).trim()
            if (!NUMERIC.matches(t) || Regex("^[-+]?0\\d").containsMatchIn(t)) return Double.NaN
            return t.toDouble()
        }

        /** util.js formatNumber: `decimals` fixed, else one decimal under 100 and whole above; commas unless thousands is false. */
        fun formatNumber(n: Double, decimals: Int?, thousands: Boolean? = true): String {
            val digits = decimals ?: if (Math.abs(n) < 100 && n != Math.floor(n)) 1 else 0
            // Intl rounds the exact value half away from zero (1.005 is really 1.00499..., so "1.00")
            val r = BigDecimal(n).setScale(digits, RoundingMode.HALF_UP)
            val neg = n < 0 || (n == 0.0 && 1 / n < 0)          // Intl keeps the sign of a negative that rounds to zero ("-0.0")
            val plain = r.abs().toPlainString()
            val whole = plain.substringBefore('.')
            val frac = if ('.' in plain) "." + plain.substringAfter('.') else ""
            val grouped = if (thousands != false) whole.reversed().chunked(3).joinToString(",").reversed() else whole
            return (if (neg) "-" else "") + grouped + frac
        }

        private val UNIT_MINUTES = mapOf("seconds" to 1.0 / 60, "minutes" to 1.0, "hours" to 60.0)

        /** format.js durationText: 75 minutes -> "1 h 15 min", 0.2 -> "<1 min". */
        fun durationText(value: Any?, unit: String?): String? {
            val n = strictNumber(value)
            if (n.isNaN()) return null
            val mins = n * (UNIT_MINUTES[unit ?: "minutes"] ?: 1.0)
            val sign = if (mins < 0) "-" else ""
            val abs = Math.abs(mins)
            if (abs > 0 && abs < 1) return "$sign<1 min"
            val total = jsRound(abs)
            val h = total / 60; val m = total % 60
            if (h == 0L) return "$sign$m min"
            return sign + h + " h" + (if (m != 0L) " $m min" else "")
        }

        private val CSS_SPACE = Regex("[ \\t\\n\\r\\u000C]+")

        /**
         * How the player shows text in a normal (not pre) box: CSS `white-space: normal` turns every run of spaces, tabs and line breaks
         * into one space and drops them at the ends. A TextView keeps a "\n" as a real line break, so a state like "Mon ·\n48° /\n38°"
         * grew lines on the mirror and ran into the widget below (public issue #29). A no-break space is left alone, like CSS does.
         */
        fun cssText(text: String): String = CSS_SPACE.replace(text, " ").trim(' ')

        private val LINE_SPACE = Regex("[ \\t\\u000C]+")

        /**
         * Entity value's keep_line_breaks (public issue #31), the player's preLineText: CSS `white-space: pre-line`. Line breaks stay
         * (CR LF and CR count as one), every other run of spaces and tabs becomes one space, spaces at a line's ends go, and blank lines
         * at the very start and end are dropped. Blank lines in between stay.
         */
        fun preLineText(text: String): String {
            val rows = text.replace("\r\n", "\n").replace('\r', '\n').split('\n').map { LINE_SPACE.replace(it, " ").trim(' ') }
            return rows.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }.joinToString("\n")
        }

        /** JavaScript's Math.round (halves go up). */
        fun jsRound(v: Double): Long = Math.floor(v + 0.5).toLong()

        private fun tz(zone: String?): TimeZone = zone?.let { TimeZone.getTimeZone(it) }?.takeIf { it.id == zone } ?: TimeZone.getDefault()

        /** Date.parse of an ISO date-time: with Z or an offset it is that moment; without one, the device's own zone (as the browser). */
        fun parseIso(text: String): Long? {
            val m = ISO_DATETIME.matchEntire(text) ?: return null
            val g = m.groupValues
            val ms = g[9].takeIf { it.isNotEmpty() }?.padEnd(3, '0')?.take(3)?.toInt() ?: 0
            val c = Calendar.getInstance(if (g[10].isEmpty()) TimeZone.getDefault() else TimeZone.getTimeZone("UTC"))
            c.clear()
            c.set(g[1].toInt(), g[2].toInt() - 1, g[3].toInt(), g[4].toInt(), g[5].toInt(), g[7].ifEmpty { "0" }.toInt())
            c.set(Calendar.MILLISECOND, ms)
            var t = c.timeInMillis
            val off = g[10]
            if (off.isNotEmpty() && off != "Z") {
                val digits = off.substring(1).replace(":", "")
                val mins = digits.substring(0, 2).toInt() * 60 + digits.substring(2, 4).toInt()
                t -= (if (off[0] == '-') -1 else 1) * mins * 60_000L
            }
            return t
        }

        private fun sameDay(a: Long, b: Long, zone: String?): Boolean {
            val x = PaneText.parts(a, zone); val y = PaneText.parts(b, zone)
            return x.y == y.y && x.mo == y.mo && x.d == y.d
        }

        /** util.js time.ampm: "9 am", "12:30 pm". */
        fun ampm(t: Long, zone: String?): String {
            val p = PaneText.parts(t, zone)
            val h = p.h % 12; val hh = if (h == 0) 12 else h
            return (if (p.mi == 0) "$hh" else hh.toString() + ":" + p.mi.toString().padStart(2, '0')) + if (p.h < 12) " am" else " pm"
        }

        private fun momentDate(t: Long, zone: String?, now: Long): String {
            val p = PaneText.parts(t, zone); val today = PaneText.parts(now, zone)
            return p.wd.take(3) + ", " + PaneText.MONTHS[p.mo - 1] + " " + p.d + if (p.y != today.y) ", " + p.y else ""
        }

        private fun relative(t: Long, zone: String?, now: Long): String {
            val diff = t - now
            val mins = jsRound(Math.abs(diff) / 60000.0)
            if (mins < 1) return "now"
            if (mins < 60) return if (diff < 0) "$mins min ago" else "in $mins min"
            val hrs = jsRound(mins / 60.0)
            if (hrs < 24 && sameDay(t, now, zone)) return if (diff < 0) "$hrs" + (if (hrs == 1L) " hr ago" else " hrs ago") else "in $hrs" + if (hrs == 1L) " hr" else " hrs"
            if (sameDay(t, now - 86_400_000, zone)) return "yesterday " + ampm(t, zone)
            if (sameDay(t, now + 86_400_000, zone)) return "tomorrow " + ampm(t, zone)
            return momentDate(t, zone, now) + ", " + ampm(t, zone)
        }

        private fun moment(text: String, format: String, zone: String?, now: Long): String? {
            if (ISO_DATETIME.matches(text)) {
                val t = parseIso(text) ?: return null
                return when (format) {
                    "time" -> ampm(t, zone)
                    "date" -> momentDate(t, zone, now)
                    "datetime" -> momentDate(t, zone, now) + ", " + ampm(t, zone)
                    else -> relative(t, zone, now)
                }
            }
            ISO_DATE.matchEntire(text)?.let { d ->
                val y = d.groupValues[1].toInt(); val mo = d.groupValues[2].toInt(); val day = d.groupValues[3].toInt()
                val c = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear(); set(y, mo - 1, day) }
                val wd = SHORT_DAYS[c.get(Calendar.DAY_OF_WEEK) - 1]
                val thisYear = PaneText.parts(now, zone).y
                return wd + ", " + PaneText.MONTHS[mo - 1] + " " + day + if (y != thisYear) ", $y" else ""
            }
            CLOCK.matchEntire(text)?.let { c ->
                val h = c.groupValues[1].toInt(); val m = c.groupValues[2].toInt()
                if (h < 24 && m < 60) {
                    val h12 = if (h % 12 == 0) 12 else h % 12
                    return (if (m == 0) "$h12" else h12.toString() + ":" + m.toString().padStart(2, '0')) + if (h < 12) " am" else " pm"
                }
            }
            return null
        }
    }
}
