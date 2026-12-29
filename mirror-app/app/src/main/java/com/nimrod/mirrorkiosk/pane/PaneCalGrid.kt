package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.view.View

/**
 * calgrid.js drawn natively: the calendar agenda's month, two-week and week grids, the poster face and the today column beside
 * them. The sums (the days a grid covers, which days an event covers, how the grid and the column fit their box) are the player's,
 * ported exactly and checked against it in pane/calgrid.cases.json; the drawing follows calgrid.js's styles on one canvas.
 */
object PaneCalGrid {
    private val WD_INDEX = mapOf("Sunday" to 0, "Monday" to 1, "Tuesday" to 2, "Wednesday" to 3, "Thursday" to 4, "Friday" to 5, "Saturday" to 6)
    private val WD_LETTERS = listOf("S", "M", "T", "W", "T", "F", "S")
    private val WD_THREE = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
    private val WD_FULL = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
    private val CAL_COLORS = listOf("#7fb3ff", "#ff9f7f", "#8fdc9a", "#d7a8ff", "#ffd27f", "#7fe0dc", "#ff8fb8", "#c8c8a0")
    private val CAL_COLORS_DARK_TEXT = listOf("#1f5fbf", "#b4441c", "#2c7a3c", "#7a3fb0", "#8a6200", "#137a75", "#b0306a", "#5c5c3a")

    /** calgrid.js ROLLING_BACK: a week or two-week grid that starts this many days before today and rolls with the date. */
    val ROLLING_BACK = mapOf("today" to 0, "yesterday" to 1, "two_days_ago" to 2)
    fun rolling(view: String?, weekStart: String?) = view != "month" && weekStart in ROLLING_BACK

    /** calgrid.js gridDays: midnights (display zone), one more than the cells. */
    fun gridDays(now: Long, zone: String?, view: String?, weekStart: String?): List<Long> {
        val p = PaneText.parts(now, zone); val wd = WD_INDEX[p.wd] ?: 0; val ws = if (weekStart == "mon") 1 else 0
        val intoWeek = (wd - ws + 7) % 7
        var back = if (rolling(view, weekStart)) ROLLING_BACK.getValue(weekStart!!) else intoWeek; var cells = if (view == "week") 7 else 14
        if (view == "month") {
            val firstWd = (((wd - (p.d - 1)) % 7) + 7) % 7; val lead = (firstWd - ws + 7) % 7
            val inMonth = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { clear(); set(p.y, p.mo - 1, 1) }.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
            back = p.d - 1 + lead
            cells = Math.ceil((lead + inMonth) / 7.0).toInt() * 7
        }
        return (0..cells).map { PaneText.dayStart(now, it - back, zone) }
    }

    private fun ymd(ms: Long, zone: String?) = PaneText.parts(ms + 3_600_000, zone).let { "%d-%02d-%02d".format(it.y, it.mo, it.d) }

    /** calgrid.js eventCells: which cells an event covers (all-day: its dates, the end exclusive; timed: its start and end). */
    fun eventCells(ev: Map<String, Any?>, days: List<Long>, zone: String?): List<Int> {
        val out = ArrayList<Int>()
        val start = ev["start"].obj(); val end = ev["end"].obj()
        start.str("date")?.let { s ->
            val e = end.str("date") ?: s
            for (i in 0 until days.size - 1) { val k = ymd(days[i], zone); if (k >= s && (k < e || k == s)) out.add(i) }
            return out
        }
        val s = start.str("dateTime")?.let { PaneFormat.parseIso(it) } ?: return out
        var e = end.str("dateTime")?.let { PaneFormat.parseIso(it) } ?: (s + 1)
        if (e <= s) e = s + 1
        for (i in 0 until days.size - 1) if (s < days[i + 1] && e > days[i]) out.add(i)
        return out
    }

    data class Em(val head: Double, val wd: Double, val gap: Double, val num: Double, val dots: Double, val line: Double, val pad: Double, val minCell: Double)
    val GRID_EM = Em(1.6, 0.95, 0.12, 1.25, 0.45, 0.68, 0.12, 1.9)
    val POSTER_EM = Em(0.6, 0.92, 0.0, 0.92, 0.0, 0.6, 0.04, 1.3)

    data class Layout(val font: Double, val cellW: Double, val rowH: Double, val useTitles: Boolean, val lines: Int, val showTimes: Boolean,
                      val maxDots: Int, val longDays: Boolean, val wdLong: Boolean)

    /** calgrid.js gridLayout. */
    fun gridLayout(boxW: Double, boxH: Double, size: Double, view: String?, rows: Int, titles: Boolean, want: Int = 2, E: Em = GRID_EM, namesFrom: Double = Double.MAX_VALUE): Layout {
        val top = (if (view == "month") E.head else 0.0) + E.wd
        fun fit(rowEm: Double, minCell: Double) = maxOf(6.0, minOf(size, boxH / (top + rows * rowEm + rows * E.gap), (boxW - 6 * E.gap * size) / 7 / minCell))
        var font = fit(E.num + E.pad + E.dots, E.minCell); var useTitles = false
        if (titles) {
            val f = fit(E.num + E.pad + maxOf(1, want) * E.line, maxOf(3.2, E.minCell))
            if (f >= minOf(0.6 * font, namesFrom)) { font = f; useTitles = true }
        }
        val cellW = (boxW - 6 * E.gap * font) / 7
        val rowH = (boxH - top * font - rows * E.gap * font) / rows
        val lines = Math.floor((rowH - (E.num + E.pad) * font) / (E.line * font) + 0.01).toInt()
        useTitles = useTitles && lines >= 1
        return Layout(font, cellW, rowH, useTitles, if (useTitles) lines else 0, cellW >= 9 * 0.52 * font,
            maxOf(1, Math.floor((cellW - 0.2 * font) / (0.4 * font)).toInt()), cellW >= 2.6 * font, E != POSTER_EM && view != "month" && cellW >= 1.8 * font)
    }

    data class Agenda(val w: Int, val gap: Int, val gridW: Int, val font: Double, val lines: Int)
    /** calgrid.js agendaLayout. */
    fun agendaLayout(boxW: Double, boxH: Double, size: Double, side: String?, pct: Double?): Agenda? {
        if (side != "left" && side != "right") return null
        val share = minOf(60.0, maxOf(25.0, pct?.takeIf { it != 0.0 } ?: 38.0)) / 100
        val gap = Math.floor(maxOf(12.0, boxW * 0.03) + 0.5).toInt()
        val w = Math.floor(boxW * share + 0.5).toInt(); val gridW = (boxW - w - gap).toInt()
        val font = maxOf(8.0, minOf(size * 0.62, w / 14.0, boxH / 8))
        return Agenda(w, gap, gridW, font, Math.floor((boxH / font - 1.35 - 0.5) / 1.4).toInt())
    }

    data class Side(val A: Agenda?, val L: Layout, val wk: Int)
    private const val NAMES_FROM = 16.8

    /** calgrid.js sideLayout: the grid and the today column together. */
    fun sideLayout(o: Map<String, Any?>, boxW: Double, boxH: Double, styleSize: Double?, rows: Int): Side {
        val view = o.str("view"); val poster = o.str("face") == "poster"; val titles = o.str("cell") == "titles"
        val text = styleSize?.takeIf { it != 0.0 } ?: 32.0; val size = if (poster) 4000.0 else text
        val cap = (o.num("cell_items")?.takeIf { it != 0.0 } ?: 3.0).toInt(); val numbered = o.bool("week_numbers") && !rolling(view, o.str("week_start"))
        fun at(pct: Double, namesFrom: Double = Double.MAX_VALUE): Side {
            val A = agendaLayout(boxW, boxH, text, o.str("agenda_side"), pct); val w = A?.gridW?.toDouble() ?: boxW
            val wk = if (numbered) Math.floor(w * 0.07 + 0.5).toInt() else 0
            return Side(A, gridLayout(w - wk, boxH, size, view, rows, titles, minOf(2, cap), if (poster) POSTER_EM else GRID_EM, namesFrom), wk)
        }
        var pct = o.num("agenda_width")?.takeIf { it != 0.0 } ?: 38.0; var got = at(pct)
        while (got.A != null && got.L.font < got.A!!.font * 0.9 && pct > 25) { pct -= 5; got = at(pct) }
        if (got.A == null || !titles || got.L.useTitles) return got
        while (pct > 25) { pct -= 5; val more = at(pct); if (more.L.useTitles) return more }
        if (poster) return got
        val last = at(25.0, NAMES_FROM)
        return if (last.L.useTitles) last else got
    }

    private fun luminance(c: Int) = (0.2126 * ((c shr 16) and 255) + 0.7152 * ((c shr 8) and 255) + 0.0722 * (c and 255)) / 255

    class Ev(val ev: Map<String, Any?>, val allDay: Boolean, val at: Long, val s: String, val c: String, val t: String = "")

    // ---------------------------------------------------------------- drawing

    class GridView(ctx: Context) : View(ctx) {
        var draw: ((Canvas) -> Unit)? = null
        /** The height a growing week wants (calgrid.js grow: auto height, every name whole); 0 = the box's own height. */
        var wantH = 0; var boxH = 0
        override fun onDraw(c: Canvas) { draw?.invoke(c) }
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            if (MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY) { super.onMeasure(widthSpec, heightSpec); return }
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), maxOf(boxH, wantH))
        }
    }

    class Grid(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneData.Fetching<List<Pair<Int, Map<String, Any?>>>>(spec, GridView(ctx), host) {
        private val v = view as GridView
        override val every = 300_000L
        private var shownDay = ""
        private var drawnSig: String? = null
        private val cals: List<String> get() = (host.slotValue(id, "calendars") as? List<*>)?.mapNotNull { it as? String } ?: listOfNotNull(host.slotValue(id, "calendars") as? String)

        override fun retryAfter(tries: Int, e: Exception): Long? =
            if (tries >= 4 || (e.message ?: "").contains(" answered 4")) null else 15_000L shl tries

        override fun fetch(now: Long, zone: String?): List<Pair<Int, Map<String, Any?>>> {
            val days = gridDays(now, zone, opts.str("view"), opts.str("week_start"))
            val side = opts.str("agenda_side") == "left" || opts.str("agenda_side") == "right"
            val to = if (side) maxOf(days.last(), PaneText.dayStart(now, 2, zone)) else days.last()
            val out = ArrayList<Pair<Int, Map<String, Any?>>>(); var problem: Exception? = null
            cals.forEachIndexed { ci, cal -> try { host.io.calendar(cal, days.first(), to).forEach { out.add(ci to it) } } catch (e: Exception) { problem = e } }
            problem?.let { if (out.isEmpty()) throw it }
            return out
        }

        override fun render(now: Long, zone: String?) {
            val p = PaneText.parts(now, zone); val d = "${p.y}-${p.mo}-${p.d}"
            if (shownDay.isNotEmpty() && d != shownDay) refetchSoon()        // today moves at midnight
            super.render(now, zone)
        }

        override fun draw(now: Long, zone: String?) {
            val list = data ?: return
            val p = PaneText.parts(now, zone); shownDay = "${p.y}-${p.mo}-${p.d}"
            val sig = shownDay + list.hashCode() + style + tokens + (now / 60_000)
            if (sig == drawnSig) return
            drawnSig = sig
            val o = opts
            val W = width.toDouble(); val H = spec.num("h")?.takeIf { it > 0 } ?: 400.0
            val view = o.str("view"); val poster = o.str("face") == "poster"
            val cap = (o.num("cell_items")?.takeIf { it != 0.0 } ?: 3.0).toInt()
            val days = gridDays(now, zone, view, o.str("week_start"))
            val rows = (days.size - 1) / 7
            val (A, L, wk) = sideLayout(o, W, H, style.num("size"), rows)
            val lightText = luminance(fg) > 0.5
            val palette = if (lightText) CAL_COLORS else CAL_COLORS_DARK_TEXT
            val mine = o["calendar_colors"].list()
            val perCal = o.str("color_mode") == "per_calendar"
            fun colorOf(i: Int) = if (perCal) ((mine.getOrNull(i) as? String) ?: palette[i % palette.size]) else ""
            val stampOf: (Long) -> String = { t -> when (o.str("time_style")) { "24h" -> PaneText.time24(t, zone); "ampm" -> PaneFormat.ampm(t, zone); else -> PaneText.shortTime(t, zone) } }
            val events = ArrayList<Ev>(); val seen = HashSet<String>()
            for ((ci, ev) in list) {
                val start = ev["start"].obj(); val allDay = start.str("date") != null
                if (allDay && o["show_all_day"] == false) continue
                val key = jsString(ev["summary"]) + "|" + (if (allDay) start.str("date") else start.str("dateTime"))
                if (!seen.add(key)) continue
                val at = if (allDay) 0L else start.str("dateTime")?.let { PaneFormat.parseIso(it) } ?: continue
                events.add(Ev(ev, allDay, at, (ev["summary"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: "Busy", colorOf(ci)))
            }
            val byDay = List(days.size - 1) { ArrayList<Ev>() }
            for (e in events) for (i in eventCells(e.ev, days, zone)) byDay[i].add(Ev(e.ev, e.allDay, e.at, e.s, e.c,
                if (e.allDay || !L.showTimes || !PaneText.sameDay(e.at, days[i], zone)) "" else stampOf(e.at)))
            byDay.forEach { l -> l.sortBy { if (it.allDay) 0L else it.at } }
            val grid = L; val agenda = A; val wkW = wk
            v.draw = { c -> paint(c, now, zone, days, byDay, events, grid, agenda, wkW, poster, view, cap, lightText, rows) }
            v.invalidate()
        }

        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private fun face(weight: Double, poster: Boolean) =
            host.typefaceFor((if (poster && style.str("font") == null) style + ("font" to "arimo") else style) + ("weight" to weight)).first

        /** Text cut with "…" to [w] px. */
        private fun cut(t: String, w: Float) = TextUtils.ellipsize(t, android.text.TextPaint(p), maxOf(0f, w), TextUtils.TruncateAt.END).toString()

        /** A wrapped name (calgrid.js wrapnames): laid out to [w] px at size [es] (a long word breaks), [lineH] px a line, at most [maxLines]. */
        private fun wrapped(t: String, w: Float, es: Float, tf: Typeface?, lineH: Float, maxLines: Int = Int.MAX_VALUE): android.text.StaticLayout {
            val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = es; typeface = tf }
            val fm = tp.fontMetrics
            val extra = lineH - (fm.descent - fm.ascent)
            @Suppress("DEPRECATION")
            val l = android.text.StaticLayout(t, tp, maxOf(1, w.toInt()), android.text.Layout.Alignment.ALIGN_NORMAL, 1f, extra, false)
            if (l.lineCount <= maxLines) return l
            @Suppress("DEPRECATION")
            return android.text.StaticLayout(TextUtils.ellipsize(t, tp, w * maxLines * 0.98f, TextUtils.TruncateAt.END), tp, maxOf(1, w.toInt()),
                android.text.Layout.Alignment.ALIGN_NORMAL, 1f, extra, false)
        }
        private fun text(c: Canvas, t: String, x: Float, top: Float, box: Float, size: Float, color: Int, alpha: Float = 1f) {
            p.textSize = size; p.color = color; p.alpha = Math.round(alpha * android.graphics.Color.alpha(color))
            val fm = p.fontMetrics
            c.drawText(t, x, top + PaneLook.halfLeading(box, -fm.ascent, fm.descent) - fm.ascent, p)
        }

        private fun paint(c: Canvas, now: Long, zone: String?, days: List<Long>, byDay: List<List<Ev>>, events: List<Ev>, L: Layout, A: Agenda?, wk: Int,
                          poster: Boolean, view: String?, cap: Int, lightText: Boolean, rows: Int) {
            val o = opts; val today = PaneText.parts(now, zone)
            val H = v.height.toFloat()
            val gridX = if (A != null && o.str("agenda_side") == "left") (A.w + A.gap).toFloat() else 0f
            val gridW = (A?.gridW ?: width).toFloat()
            val f = L.font.toFloat(); val gap = (if (poster) 0f else 0.12f * f)
            val dim = color("dim"); val line = PaneLook.extra(host.theme).getValue("line"); val line2 = PaneLook.extra(host.theme).getValue("line2")
            val invert = if (lightText) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            var y = 0f
            c.save(); c.translate(gridX, 0f); c.clipRect(0f, 0f, gridW, H)
            // the month and year
            if (view == "month") {
                if (poster) {
                    val hh = 0.52f * f
                    p.style = Paint.Style.FILL; p.color = fg; c.drawRect(0f, 0f, gridW, 0.06f * f, p)
                    p.typeface = face(400.0, true); p.letterSpacing = 0f
                    val ts = 0.3f * f; p.textSize = ts
                    val month = PaneText.FULL_MONTHS[today.mo - 1]; val yr = today.y.toString()
                    val mw = p.measureText(month); val yw = p.measureText(yr)
                    text(c, month, gridW - mw, 0.06f * f + 0.1f * f, ts * 1.2f, ts, fg)
                    text(c, yr, gridW - mw - 0.35f * f - yw, 0.06f * f + 0.1f * f, ts * 1.2f, ts, fg)
                    y = hh + 0.08f * f
                } else {
                    val hs = 1.05f * f
                    p.typeface = face(style.num("weight") ?: 400.0, false); p.letterSpacing = 0.03f
                    val t = cut(PaneText.FULL_MONTHS[today.mo - 1] + " " + today.y, gridW)
                    val x = when (align) { "center" -> (gridW - p.apply { textSize = hs }.measureText(t)) / 2; "right" -> gridW - p.apply { textSize = hs }.measureText(t); else -> 0f }
                    text(c, t, x, 0f, hs * 1.2f, hs, fg)
                    y = hs * 1.26f + hs * 0.26f
                    p.letterSpacing = 0f
                }
            }
            val cols = 7; val wkf = wk.toFloat()
            val cellW = (gridW - wkf - (if (wk > 0) gap else 0f) - (cols - 1) * gap) / cols
            fun colX(i: Int) = wkf + (if (wk > 0) gap else 0f) + i * (cellW + gap)
            val ws = if (o.str("week_start") == "mon") 1 else 0
            // a rolling start (today / yesterday / two_days_ago) begins on any weekday: the headings follow the first day
            val firstWd = if (rolling(view, o.str("week_start"))) WD_INDEX[PaneText.parts(days[0] + 3_600_000, zone).wd] ?: 0 else ws
            // weekday row
            val wdH: Float
            if (poster) {
                wdH = 0.92f * f
                p.typeface = face(700.0, true); p.letterSpacing = -0.04f
                for (i in 0 until 7) text(c, WD_LETTERS[(i + firstWd) % 7], colX(i) + 0.06f * f, y, wdH, f, fg)
            } else {
                val s = 0.55f * f; wdH = s * 1.3f + s * 0.3f
                p.typeface = face(style.num("weight") ?: 400.0, false); p.letterSpacing = 0.1f
                for (i in 0 until 7) {
                    val t = (if (L.wdLong) WD_THREE else WD_LETTERS)[(i + firstWd) % 7].uppercase()
                    p.textSize = s; val tw = p.measureText(t)
                    text(c, t, colX(i) + (cellW - tw) / 2, y, s * 1.3f, s, dim)
                }
            }
            p.letterSpacing = 0f
            y += wdH + gap
            val boxH = (spec.num("h") ?: H.toDouble()).toFloat()
            val rowsH = boxH - y - (rows - 1) * gap
            val packed = poster && !L.useTitles
            val baseRowH = if (packed) (0.92f + 0.04f) * f else rowsH / rows
            // a week or two weeks of names: wrapped chips (calgrid.js wrapnames); with auto height on, the rows grow to show every name
            val wrapNames = L.useTitles && view != "month"
            val grow = wrapNames && spec.bool("auto_height") && (view == "week" || view == "two_weeks")
            val es = (if (poster) 0.5f else 0.52f) * f; val eh = es * (if (poster) 1.2f else 1.3f)
            val chipV = 0.1f * es; val chipH = 0.3f * es; val chipGap = 0.18f * es; val chipM = 0.08f * es
            val evFace = face(style.num("weight") ?: 400.0, poster)
            // calgrid.js .gp-cal-titles .gp-cal-num: a gap of .14em (of the number's .8em) under the number, so today's circle clears the first name
            val numGap = if (L.useTitles && !poster) 0.14f * 0.8f * f else 0f
            val numBlock = if (poster) 0.04f * f + 0.92f * f else 0.12f * f + 0.8f * f * 1.5f + numGap
            fun chipText(e: Ev) = (if (e.t.isNotEmpty()) e.t + " " else "") + e.s
            fun chipW(padL: Float) = cellW - padL - 2 * chipM - 2 * chipH
            fun chipHeight(l: android.text.StaticLayout) = l.lineCount * eh + 2 * chipV + chipGap
            val rowHs = FloatArray(rows) { baseRowH }
            if (grow) for (r in 0 until rows) for (col in 0 until 7) {
                val list = byDay[r * 7 + col]
                var need = numBlock
                list.take(cap).forEach { e -> need += chipHeight(wrapped(chipText(e), chipW(0f), es, evFace, eh)) }
                if (list.size > cap) need += eh
                rowHs[r] = maxOf(rowHs[r], need + 0.1f * f)
            }
            if (grow) {
                val total = Math.ceil((y + rowHs.sum() + (rows - 1) * gap).toDouble()).toInt()
                val bh = boxH.toInt()
                if (v.wantH != total || v.boxH != bh) { v.wantH = total; v.boxH = bh; v.post { v.requestLayout() } }
            } else if (v.wantH != 0) { v.wantH = 0; v.post { v.requestLayout() } }
            for (r in 0 until rows) {
                val rowH = rowHs[r]
                val top = y + (0 until r).sumOf { rowHs[it].toDouble() }.toFloat() + r * gap
                if (wk > 0) {
                    val i = r * 7
                    val mon = PaneText.parts(days[i + (if (ws == 1) 0 else 1)] + 3_600_000, zone)
                    val ts = (if (poster) 0.3f else 0.42f) * f
                    p.typeface = face(if (poster) 700.0 else 400.0, poster)
                    val t = PaneText.isoWeek(mon.y, mon.mo, mon.d).toString(); p.textSize = ts
                    text(c, t, wkf - 0.4f * ts - p.measureText(t), top + (if (poster) 0.25f else 0.3f) * ts, ts * 1.6f, ts, dim)
                }
                for (col in 0 until 7) {
                    val i = r * 7 + col
                    val x = colX(col)
                    val dp = PaneText.parts(days[i] + 3_600_000, zone)
                    val isToday = dp.y == today.y && dp.mo == today.mo && dp.d == today.d
                    val other = view == "month" && dp.mo != today.mo
                    val past = !isToday && days[i + 1] <= now
                    if (poster && other) continue                                   // visibility: hidden
                    val alpha = if (other) 0.3f else if (past) (if (poster) 0.35f else 0.5f) else 1f
                    val block = poster && view == "month"
                    c.save(); c.clipRect(x, top, x + cellW, top + rowH)
                    if (o.bool("grid_lines")) {
                        p.style = Paint.Style.FILL
                        if (!poster) { p.color = line2; c.drawRect(x, top, x + cellW, top + 1, p); if (col > 0 || wk > 0) c.drawRect(x, top, x + 1, top + rowH, p) }
                        else if (col > 0 || wk > 0) { p.color = line; c.drawRect(x, top, x + 1, top + rowH, p) }
                    } else if (L.useTitles && !poster) { p.style = Paint.Style.FILL; p.color = line2; c.drawRect(x, top, x + cellW, top + 1, p) }
                    if (isToday && block) { p.style = Paint.Style.FILL; p.color = fg; p.alpha = Math.round(alpha * 255); c.drawRect(x, top, x + cellW, top + rowH, p) }
                    // calgrid.js inverts only today's number (.gp-cal-today .gp-cal-num) and a poster month's filled today cell; today's names keep the text colour
                    val ink = if (isToday && block) invert else fg
                    val num = if (view != "month" && dp.d == 1 && L.longDays) PaneText.MONTHS[dp.mo - 1] + " 1" else dp.d.toString()
                    val padL = if (poster) 0.06f * f + (if (o.bool("grid_lines")) 0.1f * f else 0f) else 0f
                    val numTop = top + (if (poster) 0.04f else 0.12f) * f
                    val numH: Float
                    if (poster) {
                        numH = 0.92f * f
                        p.typeface = face(700.0, true); p.letterSpacing = -0.06f; p.textSize = f
                        val nw = p.measureText(num) + 0.04f * f
                        if (isToday && !block) { p.style = Paint.Style.FILL; p.color = fg; c.drawRect(x + padL, numTop, x + padL + nw, numTop + numH, p) }
                        text(c, num, x + padL, numTop, numH, f, if (isToday) invert else fg, alpha)
                        p.letterSpacing = 0f
                    } else {
                        val ns = 0.8f * f; numH = ns * 1.5f
                        p.typeface = face(if (isToday) 600.0 else (style.num("weight") ?: 400.0), false); p.textSize = ns
                        val tw = p.measureText(num); val bw = maxOf(ns * 1.5f, tw + 0.4f * ns)
                        val bx = if (L.useTitles) x else x + (cellW - bw) / 2
                        if (isToday) { p.style = Paint.Style.FILL; p.color = fg; p.alpha = Math.round(alpha * 255); c.drawRoundRect(RectF(bx, numTop, bx + bw, numTop + numH), 0.75f * ns, 0.75f * ns, p) }
                        text(c, num, bx + (bw - tw) / 2, numTop, numH, ns, if (isToday) invert else fg, alpha)
                    }
                    val evs = byDay[i]
                    var ly = numTop + numH + numGap
                    if (wrapNames) {
                        val lays = evs.take(cap).map { e -> e to wrapped(chipText(e), chipW(padL), es, evFace, eh) }
                        val bottom = top + rowH
                        // whole names that fit (every one when growing), then +N; not one whole name: the first, cut to the lines left
                        var kept = lays.size
                        if (!grow) { var n = 0; var yy = ly; for (pr in lays) { if (yy + chipHeight(pr.second) - chipGap > bottom + 0.5f) break; yy += chipHeight(pr.second); n++ }; kept = n }
                        val total = evs.size
                        fun used(n: Int) = lays.take(n).sumOf { chipHeight(it.second).toDouble() }.toFloat()
                        if (!grow && kept < total) while (kept > 1 && ly + used(kept) + eh > bottom + 0.5f) kept--
                        var clamp: android.text.StaticLayout? = null
                        if (!grow && kept == 0 && lays.isNotEmpty()) {
                            val room = Math.floor(((bottom - ly - 2 * chipV) / eh).toDouble()).toInt()
                            if (room >= 1) { clamp = wrapped(chipText(lays[0].first), chipW(padL), es, evFace, eh, room); kept = 1 }
                        }
                        for (k in 0 until kept) {
                            val e = lays[k].first
                            val l = if (k == 0 && clamp != null) clamp else lays[k].second
                            val col2 = if (e.c.isNotEmpty() && !(block && isToday)) PaneLook.parse(e.c) ?: ink else ink
                            val ch = l.lineCount * eh + 2 * chipV
                            p.style = Paint.Style.FILL; p.color = col2
                            p.alpha = Math.round(alpha * 255 * (if (e.allDay) 0.28f else 0.16f))
                            c.drawRoundRect(RectF(x + padL + chipM, ly, x + cellW - chipM, ly + ch), 0.28f * es, 0.28f * es, p)
                            l.paint.color = col2; l.paint.alpha = Math.round(alpha * 255)
                            c.save(); c.translate(x + padL + chipM + chipH, ly + chipV); l.draw(c); c.restore()
                            ly += ch + chipGap
                        }
                        p.typeface = evFace
                        if (kept < total) text(c, "+" + (total - kept), x + padL, ly, eh, es, if (block && isToday) ink else dim, alpha)
                    } else if (L.useTitles) {
                        val room = minOf(L.lines, cap)
                        val fits = if (evs.size <= room) evs.size else maxOf(1, room - 1)
                        val es = (if (poster) 0.5f else 0.52f) * f; val eh = es * (if (poster) 1.2f else 1.3f)
                        p.typeface = face(style.num("weight") ?: 400.0, poster); p.textSize = es
                        for (e in evs.take(fits)) {
                            val col2 = if (e.c.isNotEmpty() && !(block && isToday)) PaneLook.parse(e.c) ?: ink else ink
                            val padX = if (e.allDay) (if (poster) 0.2f else 0.3f) * es else 0f
                            if (e.allDay) { p.style = Paint.Style.FILL; p.color = 0x387F7F7F; c.drawRoundRect(RectF(x + padL, ly, x + cellW, ly + eh), 0.25f * es, 0.25f * es, p) }
                            text(c, cut((if (e.t.isNotEmpty()) e.t + " " else "") + e.s, cellW - padL - 2 * padX), x + padL + padX, ly, eh, es, col2, alpha)
                            ly += eh
                        }
                        if (evs.size > fits) text(c, "+" + (evs.size - fits), x + padL, ly, eh, es, if (block && isToday) ink else dim, alpha)
                    } else if (evs.isNotEmpty() && poster) {
                        val col2 = if (evs[0].c.isNotEmpty() && !(block && isToday)) PaneLook.parse(evs[0].c) ?: ink else ink
                        p.style = Paint.Style.FILL; p.color = col2; p.alpha = Math.round(alpha * 255)
                        val d = 0.1f * f
                        c.drawOval(RectF(x + cellW - 0.05f * f - d, top + 0.08f * f, x + cellW - 0.05f * f, top + 0.08f * f + d), p)
                    } else if (evs.isNotEmpty()) {
                        val most = L.maxDots
                        val fit = if (evs.size <= most) evs.size else most - 1
                        val dot = 0.26f * f; val dg = 0.12f * f; val plus = evs.size > fit
                        p.textSize = 0.4f * f
                        val rowW = fit * dot + maxOf(0, fit - 1) * dg + (if (plus) dg + p.measureText("+") else 0f)
                        var dx = x + (cellW - rowW) / 2; val dy = ly + 0.05f * f + (0.4f * f - dot) / 2
                        for (e in evs.take(fit)) {
                            p.style = Paint.Style.FILL; p.color = if (e.c.isNotEmpty() && !(block && isToday)) PaneLook.parse(e.c) ?: fg else fg; p.alpha = Math.round(alpha * 255)
                            c.drawOval(RectF(dx, dy, dx + dot, dy + dot), p); dx += dot + dg
                        }
                        if (plus) text(c, "+", dx, ly + 0.05f * f, 0.4f * f, 0.4f * f, dim, alpha)
                    }
                    c.restore()
                }
            }
            c.restore()
            if (A != null) agendaColumn(c, A, events, now, zone, poster, if (o.str("agenda_side") == "left") 0f else (width - A.w).toFloat())
        }

        /** The today column: "Tuesday 24", today's events (all-day first), then "Tomorrow" when there is room; "+N more" for the rest. */
        private fun agendaColumn(c: Canvas, A: Agenda, events: List<Ev>, now: Long, zone: String?, poster: Boolean, x0: Float) {
            val o = opts; val f = A.font.toFloat(); val dim = color("dim"); val lineColor = PaneLook.extra(host.theme).getValue("line")
            val p0 = PaneText.parts(now, zone)
            c.save(); c.translate(x0, 0f); c.clipRect(0f, 0f, A.w.toFloat(), v.height.toFloat())
            var y = 0f
            p.letterSpacing = if (poster) -0.02f else 0f; p.typeface = face(if (poster) 700.0 else (style.num("weight") ?: 400.0), poster)
            text(c, cut(WD_FULL[WD_INDEX[p0.wd] ?: 0] + " " + p0.d, A.w.toFloat()), 0f, y, 1.05f * f * 1.2f, 1.05f * f, fg)
            p.letterSpacing = 0f; p.typeface = face(style.num("weight") ?: 400.0, poster)
            y += 1.05f * f * 1.2f + 0.09f * 1.05f * f
            var left = A.lines
            fun dayList(n: Int): List<Ev> {
                val from = PaneText.dayStart(now, n, zone); val to = PaneText.dayStart(now, n + 1, zone)
                return events.filter { e ->
                    (if (e.allDay) eventCells(e.ev, listOf(from, to), zone).isNotEmpty() else e.at in from until to) ||
                        (!e.allDay && e.at < from && (e.ev["end"].obj().str("dateTime")?.let { PaneFormat.parseIso(it) } ?: 0L) > from)
                }.sortedBy { if (it.allDay) 0L else it.at }
            }
            val lineH = 1.4f * f
            val clock: (Long) -> String = { t -> if (o.str("time_style") == "24h") PaneText.time24(t, zone) else PaneFormat.ampm(t, zone) }
            fun row(label: String, name: String, color: String, done: Boolean) {
                val a = if (done) 0.45f else 1f
                p.textSize = f; p.fontFeatureSettings = "tnum"
                val tw = maxOf(3.4f * f, p.measureText(label))
                text(c, label, 0f, y, lineH, f, dim, a)
                p.fontFeatureSettings = null
                val bx = tw + 0.5f * f
                p.style = Paint.Style.FILL; p.color = PaneLook.parse(color) ?: lineColor; p.alpha = Math.round(a * android.graphics.Color.alpha(p.color))
                c.drawRect(bx, y, bx + 0.14f * f, y + lineH, p)
                text(c, cut(name, A.w - bx - 0.14f * f - 0.45f * f), bx + 0.14f * f + 0.45f * f, y, lineH, f, fg, a)
                y += lineH
            }
            fun section(label: String, list: List<Ev>, n: Int): Boolean {
                if (left < (if (label.isNotEmpty()) 3 else 2)) return false
                if (label.isNotEmpty()) {
                    val s = 0.7f * f; p.letterSpacing = 0.12f
                    text(c, label.uppercase(), 0f, y, 2 * s, s, dim); y += 2 * s; left--; p.letterSpacing = 0f
                }
                if (list.isEmpty()) { text(c, if (n == 0) "Nothing on the calendar" else "Nothing yet", 0f, y, lineH, f, dim); y += lineH; left--; return true }
                val fits = if (list.size <= left) list.size else maxOf(0, left - 1)
                val from = PaneText.dayStart(now, n, zone)
                for (e in list.take(fits)) {
                    val end = e.ev["end"].obj().str("dateTime")?.let { PaneFormat.parseIso(it) }
                    val label2 = if (e.allDay) "All day" else if (e.at < from) (end?.let { "to " + clock(it) } ?: "") else clock(e.at)
                    row(label2, e.s, e.c, n == 0 && !e.allDay && end != null && end < now)
                }
                left -= fits
                if (list.size > fits) { val s = 0.8f * f; text(c, "+" + (list.size - fits) + " more", 0f, y, 1.75f * s, s, dim); y += 1.75f * s; left--; return false }
                return true
            }
            if (section("", dayList(0), 0) && left > 2) { left--; y += lineH; section("Tomorrow", dayList(1), 1) }
            c.restore()
        }
    }
}
