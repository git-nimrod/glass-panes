package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Paint
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.ReplacementSpan
import android.view.Gravity
import android.widget.LinearLayout
import kotlin.concurrent.thread

/**
 * The native pane's widgets that fetch data from Home Assistant, phase 2: weather (line layout), calendar agenda (list view), to-do
 * list and sports (line layout). Each follows widgets.js; the rows use the player's .gp-row/.gp-gline (line-height 1.35, .1em above
 * and below, collapsing between rows). Data is fetched on a background thread; the widget redraws when it arrives.
 */
object PaneData {
    private const val LP_WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    private const val LP_FILL = LinearLayout.LayoutParams.MATCH_PARENT

    val COND = mapOf(
        "partlycloudy" to "Partly cloudy", "clear-night" to "Clear", "sunny" to "Sunny", "lightning-rainy" to "Thunderstorms",
        "lightning" to "Thunderstorms", "snowy-rainy" to "Sleet", "windy-variant" to "Windy", "pouring" to "Heavy rain", "rainy" to "Rain",
        "snowy" to "Snow", "cloudy" to "Cloudy", "fog" to "Foggy", "hail" to "Hail", "windy" to "Windy", "exceptional" to "Alert",
    )

    private fun bad(v: String?) = v == null || v == "unknown" || v == "unavailable" || v == ""

    /** A widget whose data comes from a request: fetched on a thread at most every [every] ms (and when asked again), then drawn. */
    abstract class Fetching<T>(spec: Map<String, Any?>, view: android.view.View, host: PaneView) : PaneWidgets.Base(spec, view, host) {
        @Volatile protected var data: T? = null
        @Volatile protected var failed = false
        private var busy = false
        private var nextAt = 0L
        abstract val every: Long
        /** Runs on a background thread; throws when the request fails. */
        abstract fun fetch(now: Long, zone: String?): T
        /** How long to wait before trying again after failure number [tries] (null: wait for the normal refresh). */
        open fun retryAfter(tries: Int, e: Exception): Long? = null
        private var tries = 0

        protected fun refetchSoon() { nextAt = 0L }

        protected fun maybeFetch(now: Long, zone: String?) {
            if (busy || now < nextAt) return
            busy = true
            nextAt = now + every
            thread(name = "pane-data", isDaemon = true) {
                val got: Result<T> = try { Result.success(fetch(now, zone)) } catch (e: Exception) { Result.failure(e) }
                view.post {
                    busy = false
                    got.onSuccess { data = it; failed = false; tries = 0 }
                    got.onFailure { e -> failed = true; retryAfter(tries++, e as? Exception ?: Exception(e))?.let { nextAt = com.nimrod.mirrorkiosk.ClockFix.now() + it } }
                    draw(com.nimrod.mirrorkiosk.ClockFix.now(), host.io.zone)
                }
            }
        }

        override fun render(now: Long, zone: String?) { maybeFetch(now, zone); draw(now, zone) }
        abstract fun draw(now: Long, zone: String?)
    }

    /** Rows like the player's .gp-row: line-height 1.35, .1em above and below (one .1em between rows). */
    internal fun rows(box: LinearLayout, ctx: Context, host: PaneView, style: Map<String, Any?>, size: Float, color: Int, align: String?,
                      lines: List<CharSequence>) {
        box.removeAllViews()
        val gap = Math.round(size * 0.1f)
        lines.forEachIndexed { i, line ->
            val tv = PaneWidgets.text(ctx, host, style, size, color, 1.35f, align)
            tv.text = line
            box.addView(tv, LinearLayout.LayoutParams(LP_FILL, LP_WRAP).apply { topMargin = gap; if (i == lines.size - 1) bottomMargin = gap })
        }
    }

    // ------------------------------------------------------------------------------------------------ weather

    /** weather: the line layout (one line, parts joined with " · ") or the stacked one (the temperature big, then small labels). */
    /** The day's forecast: high, low, condition and the chance of rain or snow (percent). */
    data class Forecast(val hi: Double?, val lo: Double?, val cond: String?, val pop: Double?)

    private val SNOW = listOf("snowy", "snowy-rainy", "hail"); private val RAIN = listOf("rainy", "pouring", "lightning-rainy")
    /** The precipitation line: what is falling now if the current condition says so, else the day's chance when it is 30% or more. */
    fun precipLine(cur: String?, fc: Forecast?): String {
        if (cur in SNOW) return if (cur == "snowy") "Snowing now" else "Sleet now"
        if (cur in RAIN) return "Raining now"
        val pop = fc?.pop?.let { PaneFormat.jsRound(it) }
        if (pop == null || pop < 30) return ""
        val what = if (fc.cond in SNOW) (if (fc.cond == "snowy") "Snow" else "Sleet") else if (fc.cond in RAIN || fc.cond == "lightning") "Rain" else "Precip"
        return "$what $pop%"
    }

    class Weather(spec: Map<String, Any?>, ctx: Context, host: PaneView) :
        Fetching<Forecast>(spec, LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }, host) {
        private val box = view as LinearLayout
        private val ctx = ctx
        override val every = 30 * 60_000L
        private var shownKey: String? = null
        private val stacked get() = opts.str("layout") == "stacked"

        override fun isEmpty() = box.childCount == 0

        override fun fetch(now: Long, zone: String?): Forecast {
            val entity = host.entityOf(id, "weather") ?: return Forecast(null, null, null, null)
            for (type in listOf("twice_daily", "daily")) {
                val res = host.io.service("weather", "get_forecasts", mapOf("entity_id" to entity, "type" to type))
                val list = res?.get("service_response").obj()[entity].obj()["forecast"].list().map { it.obj() }
                if (list.isNotEmpty()) return pick(list, (opts.num("day_offset") ?: 0.0).toInt(), now, zone)
            }
            throw IllegalStateException("no forecast yet")
        }

        // no forecast (Home Assistant just started): ask again after 1 min, then 2, 4, 8 ... instead of after half an hour (widgets.js weather)
        override fun retryAfter(tries: Int, e: Exception): Long? = minOf(every, 60_000L shl tries.coerceAtMost(5))

        /** widgets.js pickForecast: the day's high, low and condition (twice-daily lists have a day and a night period). */
        private fun pick(list: List<Map<String, Any?>>, offset: Int, now: Long, zone: String?): Forecast {
            val from = PaneText.dayStart(now, offset, zone); val to = PaneText.dayStart(now, offset + 1, zone)
            val inDay = list.filter { f -> f.str("datetime")?.let { PaneFormat.parseIso(it) }?.let { it in from until to } == true }
            if (list.any { it.containsKey("is_daytime") }) {
                var day = inDay.firstOrNull { it["is_daytime"] == true }
                val night = inDay.firstOrNull { it["is_daytime"] != true }
                if (day == null && offset == 0) day = list.firstOrNull { it["is_daytime"] == true }
                val pops = listOfNotNull(day, night).mapNotNull { it.num("precipitation_probability") }
                return Forecast(day?.num("temperature"), night?.num("temperature"), day?.str("condition") ?: night?.str("condition"), pops.maxOrNull())
            }
            val f = inDay.firstOrNull() ?: return Forecast(null, null, null, null)
            return Forecast(f.num("temperature"), f.num("templow"), f.str("condition"), f.num("precipitation_probability"))
        }

        override fun draw(now: Long, zone: String?) {
            val entity = host.entityOf(id, "weather")
            if (entity == null) { box.removeAllViews(); shownKey = null; return }
            if (!host.io.hasState(entity)) return
            val o = opts
            val offset = (o.num("day_offset") ?: 0.0).toInt()
            val show = (o["show"] as? List<*>)?.mapNotNull { it as? String }?.toSet() ?: setOf("temperature", "condition", "high_low")
            val fc = data ?: Forecast(null, null, null, null)
            val (hi, lo, fcond) = fc
            val s = host.io.state(entity)
            val cur = s?.get("state")?.let { jsString(it) }?.takeIf { !bad(it) }
            val temp = s?.get("attributes").obj().num("temperature")?.let { PaneFormat.jsRound(it).toString() + "°" }
            // condition_from today: the day's forecast condition rather than the one right now
            val useFc = offset != 0 || o.str("condition_from") == "today"
            val cond = COND[if (useFc) fcond else cur] ?: (if (useFc) fcond else cur) ?: ""
            val wet = if ("precipitation" in show) precipLine(if (offset != 0) null else cur, fc) else ""
            val hiLo = if (offset != 0 && "temperature" in show) (lo?.let { "low " + PaneFormat.jsRound(it) + "°" } ?: "")
                       else if (hi != null && lo != null) PaneFormat.jsRound(hi).toString() + "/" + PaneFormat.jsRound(lo) else ""
            val big = if (offset != 0) hi?.let { PaneFormat.jsRound(it).toString() + "°" } else temp
            val key = listOf(big, cond, hiLo, wet, stacked, cur, fcond, style.hashCode()).joinToString("|")
            if (key == shownKey) return
            shownKey = key
            box.removeAllViews()
            if (stacked) {
                box.gravity = if (o.bool("middle")) Gravity.CENTER_VERTICAL else Gravity.TOP      // middle: the lines centred top to bottom
                if (o.str("icon") == "chibi") {
                    // fun.js chibiWeather (stacked): a block 1.5 x the size, .15em above the text, lined up like the text (centre, right or left)
                    val sz = PaneFormat.jsRound(S * 1.5).toInt()
                    val side = when (align) { "center" -> Gravity.CENTER_HORIZONTAL; "right" -> Gravity.END; else -> Gravity.START }
                    box.addView(PaneChibi.IconView(ctx).apply { shapes = PaneChibi.shapesFor(ctx, if (offset != 0) fcond else cur) },
                        LinearLayout.LayoutParams(sz, sz).apply { gravity = side; bottomMargin = Math.round(S * 0.15f) })
                }
                if ("temperature" in show && (offset == 0 || big != null))
                    box.addView(PaneWidgets.text(ctx, host, style, S, fg, 1f, align).apply { text = big ?: "--°" }, LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
                val small = o.num("detail_size")?.takeIf { it != 0.0 }?.toFloat() ?: maxOf(12f, Math.round(S * 0.27f).toFloat())
                // detail_font: the small lines in that font, as written (no capitals or letter spacing)
                val df = o.str("detail_font")
                listOf(if ("condition" in show) cond else "", if ("high_low" in show) hiLo else "", wet).filter { it.isNotEmpty() }.forEach { t ->
                    val tv = if (df != null) PaneWidgets.text(ctx, host, style + ("font" to df), small, color("dim"), lh, align)
                             else PaneWidgets.text(ctx, host, style, small, color("dim"), lh, align, spacingEm = 0.1f, upper = true)
                    box.addView(tv.apply { text = t }, LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
                }
                return
            }
            val bits = ArrayList<String>()
            if ("temperature" in show && big != null) bits.add(big + if ("condition" in show && cond.isNotEmpty()) " $cond" else "")
            else if ("condition" in show && cond.isNotEmpty()) bits.add(cond)
            if ("high_low" in show && hiLo.isNotEmpty()) bits.add(hiLo)
            if (wet.isNotEmpty()) bits.add(wet)
            val t = PaneText.collapse(bits.joinToString("  ·  "))
            if (t.isNotEmpty()) box.addView(PaneWidgets.text(ctx, host, style, S, fg, lh, align).apply { text = t }, LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
        }
    }

    // ------------------------------------------------------------------------------------------------ calendar agenda

    /** The time column of an agenda row: dim, at least [minWidth] px wide, then [after] px of space (an inline-block in the player). */
    class TimeSpan(private val color: Int, private val minWidth: Float, private val after: Float) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?) =
            Math.round(maxOf(paint.measureText(text, start, end), minWidth) + after)
        override fun draw(c: android.graphics.Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val p = Paint(paint).apply { color = this@TimeSpan.color }
            c.drawText(text, start, end, x, y.toFloat(), p)
        }
    }

    class Agenda(spec: Map<String, Any?>, ctx: Context, host: PaneView) :
        Fetching<List<Triple<Long, String, String>>>(spec, LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }, host) {
        private val box = view as LinearLayout
        private val ctx = ctx
        override val every = 300_000L
        private var gaveUp = false
        private var shownKey: String? = null

        override fun isEmpty() = box.childCount == 0

        // a failed fetch tries again sooner: 15 s, 30 s, 1 min, 2 min; a 4xx (no access, a deleted calendar) waits for the refresh
        override fun retryAfter(tries: Int, e: Exception): Long? =
            if (gaveUp || tries >= 4 || (e.message ?: "").contains(" answered 4") || (e.message ?: "").contains("refused")) null else 15_000L shl tries

        override fun fetch(now: Long, zone: String?): List<Triple<Long, String, String>> {
            val o = opts
            val cals = (host.slotValue(id, "calendars") as? List<*>)?.mapNotNull { it as? String } ?: listOfNotNull(host.slotValue(id, "calendars") as? String)
            val off = (o.num("day_offset") ?: 0.0).toInt()
            val from = PaneText.dayStart(now, off, zone); val to = PaneText.dayStart(now, off + (o.num("days") ?: 1.0).toInt().coerceAtLeast(1), zone)
            var problem: Exception? = null
            val seen = HashSet<String>(); val items = ArrayList<Triple<Long, String, String>>()
            for (cal in cals) {
                val list = try { host.io.calendar(cal, from, to) } catch (e: Exception) { problem = e; emptyList() }
                for (ev in list) {
                    val start = ev["start"].obj()
                    val allDay = start.str("date") != null
                    if (allDay && o["show_all_day"] == false) continue
                    val whenMs = if (allDay) null else start.str("dateTime")?.let { PaneFormat.parseIso(it) }
                    val key = jsString(ev["summary"]) + "|" + (if (allDay) start.str("date") else start.str("dateTime"))
                    if (!seen.add(key)) continue
                    val stamp = if (whenMs == null) "•" else when (o.str("time_style")) {
                        "24h" -> PaneText.time24(whenMs, zone); "ampm" -> PaneFormat.ampm(whenMs, zone); else -> PaneText.shortTime(whenMs, zone)
                    }
                    items.add(Triple(whenMs ?: 0L, stamp, jsString(ev["summary"])))
                }
            }
            problem?.let { if (items.isEmpty()) throw it }
            return items.sortedBy { it.first }
        }

        override fun draw(now: Long, zone: String?) {
            val o = opts
            val items = data ?: return
            val skip = (o.num("skip") ?: 0.0).toInt()
            val shown = items.drop(skip).take((o.num("max_items") ?: 6.0).toInt().let { if (it == 0) 6 else it })
            val key = shown.toString() + failed + style.hashCode()
            if (key == shownKey) return
            shownKey = key
            if (shown.isEmpty()) {
                val empty = if (o.containsKey("empty_text")) o.str("empty_text") else "Nothing on the calendar"   // as the agenda column; "" = say nothing
                if (o.bool("hide_when_empty") || empty.isNullOrEmpty() || failed) box.removeAllViews()
                else rows(box, ctx, host, style, S, color("dim"), align, listOf(empty))
                return
            }
            // shorten colon: only what follows "Who: " in a title
            fun short(t: String): String {
                if (o.str("shorten") != "colon") return t
                val i = t.lastIndexOf(": ")
                return if (i > 0 && t.length - i - 2 >= 3) t.substring(i + 2) else t
            }
            when (o.str("time_position")) {
                "after" -> { afterRows(shown.map { (_, t, summary) -> short(PaneText.collapse(summary)) to (if (t == "•") "all day" else t) }); return }
                "below" -> { belowRows(shown.map { (_, t, summary) -> PaneText.collapse(summary) to (if (t == "•") "all day" else t) }); return }
            }
            val dim = color("dim")
            val (minW, after) = when (align) { "right" -> 0f to S * 0.6f; "center" -> 0f to S * 0.6f; else -> S * 3f to 0f }
            rows(box, ctx, host, style, S, fg, align, shown.map { (_, t, summary) ->
                SpannableStringBuilder().apply {
                    append(t); setSpan(TimeSpan(dim, minW, after), 0, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    append(short(PaneText.collapse(summary)))
                }
            })
        }

        /** One line per event: the name (cut with "…" when too long), then the time .8em and dim; spread puts them at the two edges. */
        private fun afterRows(list: List<Pair<String, String>>) {
            box.removeAllViews()
            val gap = Math.round(S * 0.1f)
            list.forEachIndexed { i, (name, t) ->
                val nm = PaneWidgets.text(ctx, host, style, S, fg, 1.35f, "left").apply { text = name; setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END }
                val tt = PaneWidgets.text(ctx, host, style, S * 0.8f, color("dim"), 1.35f, "left").apply { text = t; setSingleLine(true) }
                val row = AfterRow(ctx, nm, tt, Math.round(S * 0.8f * 0.45f), if (opts.bool("spread")) "spread" else align)
                box.addView(row, LinearLayout.LayoutParams(LP_FILL, LP_WRAP).apply { topMargin = gap; if (i == list.size - 1) bottomMargin = gap })
            }
        }

        /** The name, then its time on a smaller line under it (.72em, dim, .05em below). */
        private fun belowRows(list: List<Pair<String, String>>) {
            box.removeAllViews()
            val gap = Math.round(S * 0.1f)
            list.forEachIndexed { i, (name, t) ->
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                row.addView(PaneWidgets.text(ctx, host, style, S, fg, 1.35f, align).apply { text = name }, LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
                row.addView(PaneWidgets.text(ctx, host, style, S * 0.72f, color("dim"), 1.35f, align).apply { text = t },
                    LinearLayout.LayoutParams(LP_FILL, LP_WRAP).apply { topMargin = Math.round(S * 0.72f * 0.05f) })
                box.addView(row, LinearLayout.LayoutParams(LP_FILL, LP_WRAP).apply { topMargin = gap; if (i == list.size - 1) bottomMargin = gap })
            }
        }
    }

    /**
     * An agenda row with the time after the name, like the player's flex row: the time keeps its width, the name gets what is left (and
     * is cut with "…"), both on one baseline; packed left, right, or spread to the two edges.
     */
    class AfterRow(ctx: Context, private val name: PaneView.CssTextView, private val time: PaneView.CssTextView, private val gap: Int, private val mode: String?) :
        android.view.ViewGroup(ctx) {
        init { addView(name); addView(time) }
        override fun onMeasure(ws: Int, hs: Int) {
            val w = MeasureSpec.getSize(ws)
            time.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val left = maxOf(0, w - time.measuredWidth - gap)
            name.measure(MeasureSpec.makeMeasureSpec(left, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            setMeasuredDimension(w, maxOf(name.measuredHeight, time.measuredHeight))
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val nw = name.measuredWidth; val tw = time.measuredWidth
            val (nx, tx) = when (mode) {
                "spread" -> 0 to (w - tw)
                "right" -> (w - tw - gap - nw) to (w - tw)
                "center" -> ((w - nw - gap - tw) / 2).let { it to it + nw + gap }
                else -> 0 to (nw + gap)
            }
            name.layout(nx, 0, nx + nw, name.measuredHeight)
            // align-items: baseline
            val base = name.baseline + name.translationY - time.translationY
            val ty = Math.round(base - time.baseline)
            time.layout(tx, ty, tx + tw, ty + time.measuredHeight)
        }
    }

    // ------------------------------------------------------------------------------------------------ to-do

    class Todo(spec: Map<String, Any?>, ctx: Context, host: PaneView) : Fetching<List<String>>(spec, LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }, host) {
        private val box = view as LinearLayout
        private val ctx = ctx
        override val every = 300_000L
        private var shownKey: String? = null
        private var lastState: Any? = null

        override fun isEmpty() = box.childCount == 0

        override fun fetch(now: Long, zone: String?): List<String> {
            val entity = host.entityOf(id, "list") ?: return emptyList()
            val res = host.io.service("todo", "get_items", mapOf("entity_id" to entity, "status" to "needs_action")) ?: throw IllegalStateException("no answer")
            val list = res["service_response"].obj()[entity] ?: throw IllegalStateException("the list could not be read")   // unavailable or refused
            return list.obj()["items"].list().map { jsString(it.obj()["summary"]) }
        }

        override fun render(now: Long, zone: String?) {
            // the list's own entity changes (its count) when an item is added or done: fetch again
            val entity = host.entityOf(id, "list")
            val st = entity?.let { host.io.state(it) }
            if (st != lastState) { lastState = st; refetchSoon() }
            super.render(now, zone)
        }

        override fun draw(now: Long, zone: String?) {
            val o = opts
            // a bound list that could not be read: say so in one dim line (notes.js), never an empty space with no reason
            if (failed && host.entityOf(id, "list") != null) {
                val k = "unavailable" + style.hashCode()
                if (k != shownKey) { shownKey = k; rows(box, ctx, host, style, S, color("dim"), align, listOf("To-do list unavailable")) }
                return
            }
            val items = data ?: return
            val shown = items.take((o.num("max_items") ?: 3.0).toInt().let { if (it == 0) 3 else it })
            val key = shown.toString() + style.hashCode()
            if (key == shownKey) return
            shownKey = key
            if (shown.isEmpty()) { box.removeAllViews(); return }
            rows(box, ctx, host, style, S, fg, align, shown.map { PaneText.collapse((if (o["bullets"] == false) "" else "•\u00A0\u00A0") + it) })
        }
    }

    // ------------------------------------------------------------------------------------------------ sports

    /**
     * sports (widgets.js sports): Team Tracker states, parsed like parseGame. Layouts: line (one game per line), rows (logo, score,
     * logo and a headline; "Next" lines under) and box (two rows per game: logo, team, score).
     */
    open class Sports(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }, host) {
        private val box = view as LinearLayout
        protected val ctx = ctx

        // what a build may change
        /** Who won: true, false, or null when not known (the sensor's own team_winner here). */
        protected open fun winner(a: Map<String, Any?>): Boolean? = a["team_winner"] as? Boolean
        /** The addresses to try for a logo, in turn. */
        protected open fun logoTries(url: String): List<String> = listOf(url)
        /** Box layout: a team's name as shown (with its record, say). [mine]: this row is the widget's own team. */
        protected open fun boxName(g: Game, k: Int): CharSequence = if (k == 0) g.name else g.opp
        /** Box layout: how a name lines up in its column (the player's text-align, the widget's alignment). */
        protected open fun boxNameAlign(): String? = align
        /** Box layout: pack logo, name and score against the right edge (columns as wide as their contents). */
        protected open val boxPacked: Boolean get() = false
        private var shownKey: String? = null
        private val logos = HashMap<String, android.graphics.Bitmap?>()
        /** Logos that failed: how often, and when (SystemClock.elapsedRealtime, which a wrong clock can't upset) to ask again. */
        private val logoTried = HashMap<String, Int>()
        private val logoAgainAt = HashMap<String, Long>()
        /** Logos already shrunk to the size they are drawn at ("<address>@<px>"), so a re-render does not shrink them again (#28). */
        private val shrunk = HashMap<String, android.graphics.Bitmap>()

        override fun isEmpty() = box.childCount == 0

        class Game(val kind: String, val name: String, val opp: String, val ts: String, val os: String, val win: Boolean, val t: Long,
                   val period: String, val logo: String?, val ologo: String?, val abbr: String, val oabbr: String,
                   val color: String?, val ocolor: String?, val home: Boolean, val won: Boolean?, val rec: String, val orec: String,
                   val series: String = "")

        /** widgets.js parseGame: is this team's game live, a final from today, later today, or next? */
        private fun game(s: Map<String, Any?>?, now: Long, zone: String?, dayOnly: Boolean): Game? {
            if (s == null || bad(s["state"]?.let { jsString(it) })) return null
            val a = s["attributes"].obj()
            val t = a.str("date")?.let { PaneFormat.parseIso(it) } ?: return null
            val st = jsString(s["state"]); val h = 3_600_000L
            val kind = when {
                st == "IN" -> "live"
                st == "POST" && GameFinal.kept(t, now, zone) && (!dayOnly || PaneText.sameDay(t, now, zone)) -> "final"
                st == "PRE" && t - now < 18 * h && t > now - 3 * h && PaneText.sameDay(t, now, zone) -> "tonight"
                !dayOnly && st == "PRE" && t - now < 7 * 24 * h && t > now -> "next"
                else -> return null
            }
            val won = winner(a)
            // a missing abbreviation stays empty, so a logo that fails shows "?" like the web (ab || '?'), never the word "null"
            return Game(kind, jsString(a["team_name"]), jsString(a["opponent_name"]), jsString(a["team_score"]), jsString(a["opponent_score"]),
                won == true, t, periodText(a["quarter"] ?: a["period"], a.str("clock")), a.str("team_logo"), a.str("opponent_logo"),
                (a["team_abbr"]?.let { jsString(it) } ?: ""), (a["opponent_abbr"]?.let { jsString(it) } ?: ""), a["team_colors"].list().firstOrNull() as? String,
                a["opponent_colors"].list().firstOrNull() as? String, a.str("team_homeaway") == "home", won,
                (a["team_record"] as? String) ?: "", (a["opponent_record"] as? String) ?: "",
                ((a["series_summary"] as? String) ?: "").trim())    // playoffs only ("NE wins series 2-1"); null in the regular season
        }

        /** The playoff series line, when Team Tracker has one and show_series is not off (widgets.js series). */
        private fun series(g: Game) = if (opts["show_series"] != false) g.series else ""

        private fun periodText(period: Any?, clock: String?) = GamePeriod.text(period, clock)

        // widgets.js liveText: just the period or break ("3rd", "End of 2nd"); "Live" only when there is neither (#26)
        private fun liveText(g: Game) = g.period.ifEmpty { "Live" }
        private fun todayWord(t: Long, zone: String?) = if (PaneText.parts(t, zone).h >= 17) "Tonight" else "Today"

        override fun render(now: Long, zone: String?) {
            retryLogos()
            val o = opts
            val teams = (host.slotValue(id, "teams") as? List<*>)?.mapNotNull { it as? String } ?: listOfNotNull(host.slotValue(id, "teams") as? String)
            // wait for the first states, but a team that never arrives (removed, renamed) or has no game (Team Tracker's NOT_FOUND in the
            // off-season) is skipped like the player's parseGame does: it never blanks the other teams
            if (teams.isNotEmpty() && teams.none { host.io.hasState(it) }) return
            val order = mapOf("live" to 0, "final" to 1, "tonight" to 2, "next" to 3)
            val games = teams.mapNotNull { t ->
                try { game(host.io.state(t), now, zone, o["game_day_only"] == true) } catch (e: Exception) { null }   // an odd sensor: skipped, never the whole pane
            }.sortedWith(compareBy<Game>({ order[it.kind] }, { it.t }))
            val current = games.filter { it.kind != "next" }
            val nexts = games.filter { it.kind == "next" }
            val max = (o.num("max_games") ?: 3.0).toInt().let { if (it == 0) 3 else it }
            val layout = o.str("layout") ?: "rows"
            val key = layout + games.joinToString { it.kind + it.name + it.ts + it.os + it.period + it.t + it.series } + logos.keys + logos.values.count { it != null } + style.hashCode()
            if (key == shownKey) return
            shownKey = key
            box.removeAllViews()
            when (layout) {
                "line" -> line(current.take(max), zone)
                "box" -> boxes((current + nexts.filter { it.t - now < 24 * 3_600_000L }).take(max), now, zone)
                else -> rows(current.take(max), nexts, zone)
            }
        }

        private fun line(list: List<Game>, zone: String?) {
            val lines = list.map { g ->
                SpannableStringBuilder().apply {
                    when (g.kind) {
                        "final" -> {
                            append(g.name + " ")
                            val s0 = length; append(if (g.win) "W " else "L "); setSpan(ForegroundColorSpan(color(if (g.win) "good" else "dim")), s0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            append(g.ts + "–" + g.os + " " + g.opp)
                        }
                        "live" -> {
                            val s0 = length; append("● "); setSpan(ForegroundColorSpan(color("bad")), s0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            append(PaneText.collapse(g.name + " " + g.ts + "–" + g.os + " " + g.opp + if (g.period.isNotEmpty()) "  ·  " + g.period else ""))
                        }
                        else -> append(g.name + " play at " + PaneText.shortTime(g.t, zone))
                    }
                    if (series(g).isNotEmpty()) { val s0 = length; append("  ·  " + series(g)); setSpan(ForegroundColorSpan(color("dim")), s0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                }
            }
            if (lines.isNotEmpty()) rows(box, ctx, host, style, S, fg, align, lines)
        }

        /** A team logo at [size] px: the picture from its address, or (none, or not loaded) a disc in the team colour with its letters. */
        private fun logo(url: String?, abbr: String, colorHex: String?, size: Int, gray: Boolean): android.view.View {
            val bmp = url?.let { u -> if (!logos.containsKey(u)) load(u); logos[u] }?.let { b ->
                // shrunk once to its drawn size with smoothing; drawing a 250 px logo at 46 px in one go looks jagged (#28)
                shrunk.getOrPut(url + "@" + size) { Shrink.contain(b.width, b.height, size).let { (w, h) -> PaneMedia.smoothScale(b, w, h) } }
            }
            val fill = colorHex?.takeIf { Regex("^#\\w{3,6}$").matches(it) }?.let { PaneLook.parse(it) } ?: PaneLook.parse("#555555")!!
            return PaneMedia.Logo(ctx, bmp, abbr, fill, gray).apply { layoutParams = LinearLayout.LayoutParams(size, size) }
        }

        private fun load(url: String) {
            logos[url] = null
            logoAgainAt.remove(url)
            kotlin.concurrent.thread(name = "pane-logo", isDaemon = true) {
                var bmp: android.graphics.Bitmap? = null
                for (u in logoTries(url)) { bmp = PaneMedia.loadBitmap(u, 200, 200); if (bmp != null) break }
                view.post {
                    if (bmp != null) { logos[url] = bmp; shownKey = null; render(com.nimrod.mirrorkiosk.ClockFix.now(), host.io.zone) }
                    else {      // the badge stays up; right after a start the network or the clock may just not be ready yet
                        val n = logoTried[url] ?: 0
                        logoTried[url] = n + 1
                        logoAgainAt[url] = android.os.SystemClock.elapsedRealtime() + LogoRetry.wait(n)
                    }
                }
            }
        }

        /** Asks again for the logos that failed, when their wait is over (called every tick). */
        private fun retryLogos() {
            if (logoAgainAt.isEmpty()) return
            val t = android.os.SystemClock.elapsedRealtime()
            logoAgainAt.filterValues { it <= t }.keys.forEach { load(it) }
        }

        private fun rows(list: List<Game>, nexts: List<Game>, zone: String?) {
            val extra = PaneLook.extra(host.theme)
            val stack = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val tight = list.isNotEmpty() && list.all { it.kind == "tonight" }
            val o = opts
            val top = o.bool("head_top")
            val mids = ArrayList<LinearLayout>()
            for (g in list) {
                val barColor = g.color?.let { PaneLook.parse(it) } ?: extra.getValue("line")
                // head_top: no bar, no padding, the row packed to the right under its headline
                val row = PaneMedia.LeftBar(ctx, if (top) 0 else barColor, if (top) 0 else Math.round(S * 0.2f)).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL or (if (top) Gravity.END else Gravity.START)
                    if (!top) setPadding(Math.round(S * 0.8f) + Math.round(S * 0.2f), 0, 0, 0)
                }
                val logoSize = Math.round(S * 2.4f)
                if (o["show_logos"] != false) row.addView(logo(g.logo, g.abbr, g.color, logoSize, false))
                val mid = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; minimumWidth = if (top) 0 else Math.round(S * if (tight) 3.6f else 9.5f) }
                val scS = S * if (top) 1.7f else 2f
                fun sc(t: String, dim: Boolean) = PaneWidgets.text(ctx, host, style, scS, if (dim) color("dim") else fg, lh, "center", weight = 200)
                    .apply { text = t; minWidth = Math.round(scS * 1.1f) }
                fun dash(t: String) = PaneWidgets.text(ctx, host, style, S * 1.4f, extra.getValue("line"), lh, "center").apply { text = t }
                fun scLp() = LinearLayout.LayoutParams(LP_WRAP, LP_WRAP).apply { leftMargin = Math.round(scS * 0.3f); rightMargin = Math.round(scS * 0.3f) }
                fun dashLp() = LinearLayout.LayoutParams(LP_WRAP, LP_WRAP).apply { leftMargin = Math.round(S * 0.42f); rightMargin = Math.round(S * 0.42f) }
                if (g.kind == "tonight") mid.addView(dash(if (g.home) "vs" else "@"), dashLp())
                else {
                    mid.addView(sc(g.ts, g.kind == "final" && !g.win), scLp())
                    mid.addView(dash("–"), dashLp())
                    mid.addView(sc(g.os, g.kind == "final" && g.win), scLp())
                }
                row.addView(mid, LinearLayout.LayoutParams(LP_WRAP, LP_WRAP))
                mids.add(mid)
                if (o["show_logos"] != false) row.addView(logo(g.ologo, g.oabbr, g.ocolor, logoSize, false))
                val head = if (o.bool("verbose_text")) when (g.kind) {
                    "final" -> (if (g.win) g.name + " win" else g.name + " lose") + " · Final"
                    "live" -> liveText(g)
                    else -> g.name + " play at " + PaneText.shortTime(g.t, zone)
                } else when (g.kind) {
                    "final" -> "Final"
                    "live" -> liveText(g)
                    else -> todayWord(g.t, zone) + " · " + PaneFormat.ampm(g.t, zone)
                }
                val hb = SpannableStringBuilder()
                if (g.kind == "live") { hb.append("● "); hb.setSpan(ForegroundColorSpan(color("bad")), 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                hb.append(head)
                if (series(g).isNotEmpty()) { val s0 = hb.length; hb.append(" · " + series(g)); hb.setSpan(ForegroundColorSpan(color("dim")), s0, hb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                if (top) {
                    // .gp-gtop: the headline (.95em, strong, the widget's alignment, .2em under it), then the row; .6em under the block
                    val blk = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                    blk.addView(PaneWidgets.text(ctx, host, style + ("weight" to 400.0), S * 0.95f, extra.getValue("strong"), lh, align).apply { text = hb },
                        LinearLayout.LayoutParams(LP_FILL, LP_WRAP).apply { bottomMargin = Math.round(S * 0.95f * 0.2f) })
                    blk.addView(row, LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
                    // every block as wide as the widest (the stack wraps the widest; .gp-gtop is a block in a fit-content stack), so each
                    // row packs against the same right edge whatever the length of its headline (#27)
                    stack.addView(blk, LinearLayout.LayoutParams(LP_FILL, LP_WRAP).apply { bottomMargin = Math.round(S * 0.6f) })
                    continue
                }
                row.addView(PaneWidgets.text(ctx, host, style + ("weight" to 400.0), S * 0.9f * 1.07f, extra.getValue("strong"), 1.35f, "left").apply { text = hb },
                    LinearLayout.LayoutParams(LP_WRAP, LP_WRAP).apply { leftMargin = Math.round(S * 0.9f) })
                stack.addView(row, LinearLayout.LayoutParams(LP_WRAP, LP_WRAP).apply { bottomMargin = Math.round(S * 0.45f) })
            }
            // head_top rows are packed to the right: a "vs" middle narrower than a score middle would pull its left logo out of line,
            // so every middle gets the width of the widest (widgets.js measures the same way)
            if (top && !tight && mids.size > 1) {
                val unspecified = android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)
                val widest = mids.maxOf { it.measure(unspecified, unspecified); it.measuredWidth }
                mids.forEach { it.minimumWidth = widest }
            }
            box.addView(stack, LinearLayout.LayoutParams(LP_WRAP, LP_WRAP).apply { gravity = PaneWidgets.gravityOf(align) })
            if (o["show_next"] != false) nexts.take(2).forEach { g ->
                box.addView(PaneWidgets.text(ctx, host, style, S * 0.95f, color("dim"), 1.5f, align).apply {
                    text = "Next: " + g.name + " " + (if (g.home) "vs" else "@") + " " + g.opp + " · " + dayTime(g.t, zone)
                }, LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
            }
        }

        /** util.js time.dayTime: "7 pm" today, "Wed 7 pm" another day. */
        private fun dayTime(t: Long, zone: String?) =
            if (PaneText.sameDay(t, com.nimrod.mirrorkiosk.ClockFix.now(), zone)) PaneFormat.ampm(t, zone) else PaneText.parts(t, zone).wd.take(3) + " " + PaneFormat.ampm(t, zone)

        private fun boxes(list: List<Game>, now: Long, zone: String?) {
            val o = opts
            val logosOn = o["show_logos"] != false
            val packed = boxPacked && align == "right"
            for (g in list) {
                val played = g.kind == "final" || g.kind == "live"
                val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                fun scoreOf(k: Int) = if (played) (if (k == 0) g.ts else g.os) else if (k == 0) (if (PaneText.sameDay(g.t, now, zone)) todayWord(g.t, zone) else PaneText.parts(g.t, zone).wd.take(3)) else PaneFormat.ampm(g.t, zone)
                // packed: grid columns as wide as their widest entry (both rows), the whole grid against the right edge
                val names = (0..1).map { PaneWidgets.text(ctx, host, style, S, fg, 1.3f, "left").apply { text = boxName(g, it) } }
                val scores = (0..1).map { PaneWidgets.text(ctx, host, style, S, fg, 1.3f, "right", weight = 700).apply { text = scoreOf(it) } }
                val nameW = names.maxOf { Math.ceil(android.text.Layout.getDesiredWidth(it.text, it.paint).toDouble()).toInt() }
                val scoreW = scores.maxOf { Math.ceil(android.text.Layout.getDesiredWidth(it.text, it.paint).toDouble()).toInt() }
                for (k in 0..1) {
                    val url = if (k == 0) g.logo else g.ologo
                    val name = if (k == 0) g.name else g.opp
                    val pts = if (k == 0) g.ts else g.os
                    val bright = g.kind != "final" || (if (k == 0) g.win else !g.win)
                    val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL or (if (packed) Gravity.END else Gravity.START) }
                    if (logosOn) {
                        val cell = android.widget.FrameLayout(ctx)
                        cell.addView(logo(url, if (k == 1) g.oabbr else g.abbr, if (k == 1) g.ocolor else g.color, Math.round(S * 1.2f), true),
                            android.widget.FrameLayout.LayoutParams(Math.round(S * 1.2f), Math.round(S * 1.2f), Gravity.CENTER_VERTICAL))
                        row.addView(cell, LinearLayout.LayoutParams(Math.round(S * 1.3f), LP_WRAP).apply { rightMargin = Math.round(S * 0.4f) })
                    }
                    val nm = names[k].apply { setTextColor(if (bright) fg else color("dim")); gravity = PaneWidgets.gravityOf(if (packed) "left" else boxNameAlign()) or Gravity.TOP }
                    row.addView(nm, if (packed) LinearLayout.LayoutParams(nameW, LP_WRAP).apply { rightMargin = Math.round(S * 0.4f) }
                                    else LinearLayout.LayoutParams(0, LP_WRAP, 1f).apply { rightMargin = Math.round(S * 0.4f) })
                    row.addView(scores[k].apply { setTextColor(if (bright) fg else color("dim")) },
                        LinearLayout.LayoutParams(if (packed) scoreW else LP_WRAP, LP_WRAP))
                    card.addView(row, LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
                }
                val gridW = (if (logosOn) Math.round(S * 1.3f) + Math.round(S * 0.4f) else 0) + nameW + Math.round(S * 0.4f) + scoreW
                val liveLeft = (if (packed) maxOf(0, width - gridW) else 0) + (if (logosOn) Math.round(S * 1.7f) else 0)
                if (g.kind == "live") card.addView(PaneWidgets.text(ctx, host, style, S * 0.8f, color("dim"), 1.3f, "left", spacingEm = 0.1f, upper = true)
                    .apply { text = "● " + liveText(g) }, LinearLayout.LayoutParams(LP_FILL, LP_WRAP).apply { leftMargin = liveLeft })
                if (series(g).isNotEmpty()) card.addView(PaneWidgets.text(ctx, host, style, S * 0.8f, color("dim"), 1.3f, "left")
                    .apply { text = series(g) }, LinearLayout.LayoutParams(LP_FILL, LP_WRAP).apply { leftMargin = liveLeft })
                box.addView(card, LinearLayout.LayoutParams(LP_FILL, LP_WRAP).apply { topMargin = Math.round(S * 0.35f); bottomMargin = Math.round(S * 0.65f) })
            }
        }
    }
}

/** widgets.js periodText: "3rd", "OT", "End of 2nd", "Halftime"... never the running clock. */
internal object GamePeriod {
    // A break comes first: Team Tracker keeps the period number through it ("End of 2nd", "Halftime"), public issue #26.
    private val BREAK = Regex("""^\s*(end of \w+|half ?time|(?:\d+(?:st|nd|rd|th) )?intermission)""", RegexOption.IGNORE_CASE)
    private val IN_CLOCK = Regex("""(\d+(?:st|nd|rd|th)|OT|overtime|half(?:time)?|end of \w+|(?:top|bot(?:tom)?|mid) \d+\w*)""", RegexOption.IGNORE_CASE)

    fun text(period: Any?, clock: String?): String {
        BREAK.find(clock ?: "")?.let { return it.groupValues[1] }
        val n = (period as? Double)?.toInt() ?: jsString(period).trim().toIntOrNull() ?: 0
        if (n > 0) { val v = n % 100; val s = listOf("th", "st", "nd", "rd"); return n.toString() + (s.getOrNull((v - 20) % 10).takeIf { (v - 20) % 10 >= 0 } ?: s.getOrNull(v) ?: s[0]) }
        return IN_CLOCK.find(clock ?: "")?.groupValues?.get(1) ?: ""
    }
}

/** widgets.js finalKept: a final stays until noon (the display's zone) the day after the game's day, or 18 hours after the start
 *  if that is later. Public issue #30: Team Tracker's `date` is the START, so 18 hours from it lost afternoon games by breakfast. */
internal object GameFinal {
    fun kept(start: Long, now: Long, zone: String?): Boolean {
        if (now - start < 18 * 3_600_000L) return true
        if (PaneText.sameDay(start, now, zone)) return true
        val tz = zone?.let { java.util.TimeZone.getTimeZone(it) }?.takeIf { it.id == zone } ?: java.util.TimeZone.getDefault()
        val next = java.util.Calendar.getInstance(tz).apply { timeInMillis = start; add(java.util.Calendar.DAY_OF_MONTH, 1) }.timeInMillis
        return PaneText.sameDay(next, now, zone) && PaneText.parts(now, zone).h < 12
    }
}

/** How long a team logo that would not load waits before it is asked for again: 15 s, doubling, never more than 15 minutes. */
internal object LogoRetry {
    fun wait(tries: Int): Long = minOf(15_000L shl tries.coerceIn(0, 6), 15 * 60_000L)
}
