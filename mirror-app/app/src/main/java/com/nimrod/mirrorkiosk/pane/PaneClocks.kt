package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.FrameLayout
import java.util.TimeZone

/**
 * The clock looks and the flip-card date, drawn natively: the round faces (clockface.js analog, alarm, bars), the word clock and the
 * second time zone (timebits.js), the stacked, sideways and two-line clocks (fun.js), and the flip cards (flip.js). The sums (hand
 * angles, the time in words, the second zone's line, the card layout, the stacked and sideways sizes) are the player's, ported exactly
 * and checked against it in pane/clocks.cases.json.
 */
object PaneClocks {
    // ---------------------------------------------------------------- the player's sums

    private fun pad(v: Int) = v.toString().padStart(2, '0')

    data class Pieces(val h: String, val m: String, val s: String, val ap: String)
    /** widgets.js clockPieces. */
    fun clockPieces(p: PaneText.Parts, o: Map<String, Any?>) = Pieces(
        if (o.str("format") == "24h") pad(p.h) else (p.h % 12).let { if (it == 0) 12 else it }.toString(), pad(p.mi),
        if (o.bool("show_seconds")) pad(p.s) else "",
        if (o.str("format") != "24h" && o["hide_meridiem"] == false) (if (p.h < 12) "AM" else "PM") else "")
    fun clockLine(pc: Pieces) = pc.h + ":" + pc.m + (if (pc.s.isNotEmpty()) ":" + pc.s else "") + (if (pc.ap.isNotEmpty()) " " + pc.ap else "")

    /** widgets.js clockAngles: degrees clockwise from 12. */
    fun clockAngles(h: Int, mi: Int, s: Int) = Triple(((h % 12) + mi / 60.0 + s / 3600.0) * 30, (mi + s / 60.0) * 6, s * 6.0)

    private val HOURS = listOf("twelve", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven")
    private val PAST = mapOf(5 to "five past", 10 to "ten past", 15 to "quarter past", 20 to "twenty past", 25 to "twenty-five past", 30 to "half past",
        35 to "twenty-five to", 40 to "twenty to", 45 to "quarter to", 50 to "ten to", 55 to "five to")
    /** timebits.js timeInWords. */
    fun timeInWords(h: Int, mi: Int): String {
        var m = Math.floor(mi / 5.0 + 0.5).toInt() * 5; var hour = h
        if (m == 60) { m = 0; hour = (hour + 1) % 24 }
        if (m > 30) hour = (hour + 1) % 24
        if (m == 0 && hour == 0) return "It's midnight"
        if (m == 0 && hour == 12) return "It's noon"
        val name = HOURS[hour % 12]
        return if (m == 0) "It's $name o'clock" else "It's " + PAST.getValue(m) + " " + name
    }

    /** timebits.js zoneName: "New York" from "America/New_York". */
    fun zoneName(tz: String?) = (tz ?: "").split("/").last().replace('_', ' ')
    /** timebits.js secondLine. */
    fun secondLine(here: PaneText.Parts, there: PaneText.Parts, o: Map<String, Any?>, label: String): String {
        val h = there.h; val mi = if (there.mi < 10) "0" + there.mi else there.mi.toString()
        val t = if (o.str("format") == "24h") (if (h < 10) "0" else "") + h + ":" + mi else (h % 12).let { if (it == 0) 12 else it }.toString() + ":" + mi + (if (h < 12) " AM" else " PM")
        val otherDay = if (there.d != here.d) " " + there.wd.take(3) else ""
        return label + "  " + t + otherDay
    }

    private const val DIGIT_W = 0.62; private const val LINE_H = 1.0; private const val SMALL = 0.4; private const val ROOM = 1.08
    /** fun.js stackedSizes: [big, small]. */
    fun stackedSizes(w: Double, h: Double, hasSmall: Boolean): Pair<Int, Int> {
        val rows = 2 * LINE_H + (if (hasSmall) SMALL * 1.15 else 0.0)
        val big = maxOf(8, Math.floor(minOf(h / (rows * ROOM), w / (2 * DIGIT_W + 0.04))).toInt())
        return big to (if (hasSmall) maxOf(8, Math.floor(big * SMALL + 0.5).toInt()) else 0)
    }
    /** fun.js sidewaysSize. */
    fun sidewaysSize(w: Double, h: Double, chars: Int) = maxOf(8, Math.floor(minOf(w / (LINE_H * 1.35), h / (maxOf(1, chars) * DIGIT_W))).toInt())

    data class Card(val key: String, val kind: String, val x: Double, val y: Double, val w: Double, val h: Double, val font: Double, val align: String? = null)
    private const val CHAR_EM = 0.66; private const val DIGIT_EM = 0.58
    /** flip.js flipLayout. */
    fun flipLayout(mode: String?, w: Double, h: Double, seconds: Boolean = false): List<Card> {
        val gap = maxOf(4.0, Math.floor(minOf(w, h) * 0.035 + 0.5))
        fun words(cw: Double, ch: Double, letters: Int) = minOf(ch * 0.56, (cw * 0.86) / (letters * CHAR_EM))
        fun nums(cw: Double, ch: Double, digits: Int) = minOf(ch * 0.8, (cw * 0.84) / (digits * DIGIT_EM))
        fun shift(dx: Double, dy: Double, cards: List<Card>) = cards.map { it.copy(x = it.x + dx, y = it.y + dy) }
        when (mode) {
            "stack" -> {
                val unit = (h - 2 * gap) / 5
                return listOf(Card("day", "word", 0.0, 0.0, w, unit, words(w, unit, 9)), Card("date", "num", 0.0, unit + gap, w, unit * 3, nums(w, unit * 3, 2)),
                    Card("month", "word", 0.0, unit * 4 + 2 * gap, w, unit, words(w, unit, 9)))
            }
            "big" -> {
                val top = maxOf(12.0, h * 0.16); val font = minOf(top * 0.8, w / 2 / (3 * CHAR_EM) * 0.9)
                return listOf(Card("day3", "label", 0.0, 0.0, w / 2, top, font, "left"), Card("month3", "label", w / 2, 0.0, w / 2, top, font, "right"),
                    Card("date", "num", 0.0, top + gap, w, h - top - gap, nums(w, h - top - gap, 2)))
            }
            "row" -> {
                var unit = (w - 2 * gap) / 3.25; val ch = minOf(h, unit * 1.4)
                unit = minOf(unit, ch * 1.6)
                val ox = (w - (unit * 3.25 + 2 * gap)) / 2; val oy = (h - ch) / 2
                return shift(ox, oy, listOf(Card("day3", "word", 0.0, 0.0, unit, ch, words(unit, ch, 3)),
                    Card("date", "num", unit + gap, 0.0, unit * 1.25, ch, nums(unit * 1.25, ch, 2)),
                    Card("month3", "word", unit * 2.25 + 2 * gap, 0.0, unit, ch, words(unit, ch, 3))))
            }
        }
        val n = if (seconds) 3 else 2
        var cw = (w - (n - 1) * gap) / n
        val ch = minOf(h, cw * 1.4)
        cw = minOf(cw, ch * 1.6)
        val ox = (w - (n * cw + (n - 1) * gap)) / 2; val oy = (h - ch) / 2
        return shift(ox, oy, listOf("hh", "mm", "ss").take(n).mapIndexed { i, k -> Card(k, "num", i * (cw + gap), 0.0, cw, ch, nums(cw, ch, 2)) })
    }

    private val WD = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
    /** flip.js flipValues. */
    fun flipValues(p: PaneText.Parts, o: Map<String, Any?>): Map<String, String> {
        val wd = WD.firstOrNull { it == p.wd } ?: WD[0]
        val h12 = (p.h % 12).let { if (it == 0) 12 else it }
        return mapOf("day" to wd.uppercase(), "day3" to wd.take(3).uppercase(), "date" to p.d.toString(), "month" to PaneText.FULL_MONTHS[p.mo - 1].uppercase(),
            "month3" to PaneText.MONTHS[p.mo - 1].uppercase(), "hh" to (if (o.str("format") == "24h") pad(p.h) else h12.toString()), "mm" to pad(p.mi),
            "ss" to pad(p.s), "ampm" to (if (p.h < 12) "AM" else "PM"))
    }

    /** A clock's own zone when it names a real one, else the display's (widgets.js zoneTime). */
    fun zoneOf(o: Map<String, Any?>, zone: String?): String? {
        val tz = o.str("timezone")?.trim()
        return if (!tz.isNullOrEmpty() && TimeZone.getTimeZone(tz).id == tz) tz else zone
    }

    // ---------------------------------------------------------------- shared drawing bits

    /** The baseline that puts a line of [p]'s text in the middle of a line box [box] tall starting at [top] (CSS half-leading). */
    private fun baseline(p: Paint, top: Float, box: Float): Float { val fm = p.fontMetrics; return top + PaneLook.halfLeading(box, -fm.ascent, fm.descent) - fm.ascent }

    // ---------------------------------------------------------------- round faces

    class RoundView(ctx: Context) : View(ctx) {
        var style = "analog"; var dark = false; var seconds = false; var align: String? = null
        var ink = 0xFFF2F2F2.toInt(); var dim = 0xFF8A8A8A.toInt(); var body = 0xFFD9453D.toInt()
        var angles = Triple(0.0, 0.0, 0.0)
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val numeral = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)

        override fun onDraw(c: Canvas) {
            val vw = 200f; val vh = if (style == "alarm") 234f else 200f
            val s = minOf(width / vw, height / vh)
            val ox = when (align) { "left" -> 0f; "right" -> width - vw * s; else -> (width - vw * s) / 2 }
            val oy = (height - vh * s) / 2
            c.save(); c.translate(ox, oy); c.scale(s, s)
            when (style) {
                "bars" -> { drawBars(c, 100f, 100f, 92f) }
                "alarm" -> {
                    val metal = if (dark) 0xFF9A9A9A.toInt() else 0xFF7D7D7D.toInt()
                    for (sign in listOf(-1, 1)) {
                        stroke(body, 10f, true); c.drawLine(100f + sign * 50, 196f, 100f + sign * 62, 224f, p)
                        fill(body)
                        c.save(); c.translate(100f + sign * 52, 48f); c.rotate(sign * 34f)
                        c.drawPath(Path().apply { arcTo(RectF(-34f, -34f, 34f, 34f), 180f, 180f); close() }, p); c.restore()
                    }
                    fill(metal); c.drawRoundRect(RectF(72f, 12f, 128f, 18f), 3f, 3f, p)
                    stroke(metal, 5f, true); c.drawLine(100f, 18f, 100f, 40f, p)
                    fill(body); c.drawCircle(100f, 128f, 86f, p)
                    drawFace(c, 100f, 128f, 72f, false, alarmHand = true)
                }
                else -> { fill(0xFF2B2B2B.toInt()); c.drawCircle(100f, 100f, 98f, p); drawFace(c, 100f, 100f, 89f, true) }
            }
            c.restore()
        }

        private fun fill(color: Int) { p.style = Paint.Style.FILL; p.color = color; p.shader = null }
        private fun stroke(color: Int, w: Float, round: Boolean) { p.style = Paint.Style.STROKE; p.color = color; p.strokeWidth = w; p.strokeCap = if (round) Paint.Cap.ROUND else Paint.Cap.BUTT }
        private fun at(cx: Float, cy: Float, r: Float, deg: Double) =
            floatArrayOf((cx + r * Math.sin(Math.toRadians(deg))).toFloat(), (cy - r * Math.cos(Math.toRadians(deg))).toFloat())

        /** clockface.js drawFace: the face, 60 ticks, the numerals, the hands (and the alarm clock's small gold hand under them). */
        private fun drawFace(c: Canvas, cx: Float, cy: Float, R: Float, allNumerals: Boolean, alarmHand: Boolean = false) {
            val ink = if (dark) 0xFFECECEC.toInt() else 0xFF1C1C1C.toInt(); val face = if (dark) 0xFF151515.toInt() else 0xFFF7F7F3.toInt(); val k = R / 88
            fill(face); c.drawCircle(cx, cy, R, p)
            for (i in 0 until 60) {
                val major = i % 5 == 0; val a = at(cx, cy, R - (if (major) 13 else 7) * k, i * 6.0); val b = at(cx, cy, R - 3 * k, i * 6.0)
                stroke(ink, (if (major) 3f else 1.1f) * k, true); c.drawLine(a[0], a[1], b[0], b[1], p)
            }
            fill(ink); p.typeface = numeral; p.textSize = (if (allNumerals) 21 else 24) * k; p.textAlign = Paint.Align.CENTER
            val fm = p.fontMetrics
            for (n in 1..12) {
                if (!allNumerals && n % 3 != 0) continue
                val pt = at(cx, cy, R * 0.73f, n * 30.0)
                c.drawText(n.toString(), pt[0], pt[1] - (fm.ascent + fm.descent) / 2, p)          // dominant-baseline: central
            }
            p.textAlign = Paint.Align.LEFT
            if (alarmHand) {
                val a = Math.toRadians(245.0)
                stroke(0xFFE0A73A.toInt(), 3 * k, true); c.drawLine(cx, cy, (cx + 38 * k * Math.sin(a)).toFloat(), (cy - 38 * k * Math.cos(a)).toFloat(), p)
            }
            fun bar(len: Float, tail: Float, w: Float, deg: Double) {
                c.save(); c.rotate(deg.toFloat(), cx, cy); fill(ink); c.drawRoundRect(RectF(cx - w / 2, cy - len, cx + w / 2, cy + tail), w / 2, w / 2, p); c.restore()
            }
            bar(50 * k, 12 * k, 7 * k, angles.first); bar(74 * k, 12 * k, 5 * k, angles.second)
            if (seconds) {
                c.save(); c.rotate(angles.third.toFloat(), cx, cy)
                stroke(0xFFD9382C.toInt(), 2 * k, true); c.drawLine(cx, cy + 18 * k, cx, cy - 78 * k, p)
                fill(face); c.drawCircle(cx, cy, 5.5f * k, p); stroke(0xFFD9382C.toInt(), 2.2f * k, false); c.drawCircle(cx, cy, 5.5f * k, p)
                c.restore()
            } else { fill(ink); c.drawCircle(cx, cy, 4.5f * k, p) }
        }

        /** clockface.js drawBars: twelve bars, block hands, a square pin, in the text colour. */
        private fun drawBars(c: Canvas, cx: Float, cy: Float, R: Float) {
            val k = R / 88
            for (i in 0 until 12) {
                val quarter = i % 3 == 0; val w = (if (quarter) 8 else 5) * k; val len = (if (quarter) 26 else 15) * k
                c.save(); c.rotate(i * 30f, cx, cy); fill(ink); c.drawRect(cx - w / 2, cy - R, cx + w / 2, cy - R + len, p); c.restore()
            }
            fun block(len: Float, tail: Float, w: Float, deg: Double, color: Int) { c.save(); c.rotate(deg.toFloat(), cx, cy); fill(color); c.drawRect(cx - w / 2, cy - len, cx + w / 2, cy + tail, p); c.restore() }
            block(52 * k, 12 * k, 10 * k, angles.first, ink); block(80 * k, 12 * k, 7 * k, angles.second, ink)
            if (seconds) { c.save(); c.rotate(angles.third.toFloat(), cx, cy); fill(dim); c.drawRect(cx - 1 * k, cy - 82 * k, cx + 1 * k, cy + 18 * k, p); c.restore() }
            fill(ink); c.drawRect(cx - 6 * k, cy - 6 * k, cx + 6 * k, cy + 6 * k, p)
        }
    }

    class Round(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, RoundView(ctx), host) {
        private val v = view as RoundView
        override fun render(now: Long, zone: String?) {
            val o = opts
            val p = PaneText.parts(now, zoneOf(o, zone))
            v.style = o.str("style") ?: "analog"; v.dark = o.str("face") == "dark"; v.seconds = o["show_seconds"] == true; v.align = align
            v.ink = fg; v.dim = color("dim")
            v.body = style.str("color")?.takeIf { Regex("^#[0-9a-fA-F]{6}$").matches(it) }?.let { PaneLook.parse(it) } ?: 0xFFD9453D.toInt()
            val a = clockAngles(p.h, p.mi, if (v.seconds) p.s else p.s)
            if (a != v.angles) { v.angles = a; v.invalidate() }
        }
    }

    // ---------------------------------------------------------------- the word clock

    /** "It's" in the dim colour and the time, as big as fits the box, wrapped at words with balanced lines (text-wrap: balance). */
    class WordsView(ctx: Context) : View(ctx) {
        var text: CharSequence = ""; var paint = TextPaint(Paint.ANTI_ALIAS_FLAG); var align: String? = null; var maxSize = 96f
        private var layout: StaticLayout? = null; private var builtFor = ""
        private fun lay(size: Float, w: Int): StaticLayout {
            paint.textSize = size
            @Suppress("DEPRECATION")
            return StaticLayout(text, paint, maxOf(1, w), Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false)
        }
        private fun fits(size: Float): Boolean {
            val l = lay(size, width)
            // words never split: a word wider than the box overflows (scrollWidth)
            val wordsFit = text.split(' ').all { paint.measureText(it) <= width + 1 }
            return wordsFit && l.lineCount * size * 1.08f <= height + 1
        }
        override fun onDraw(c: Canvas) {
            if (width == 0 || text.isEmpty()) return
            var lo = 6f; var hi = maxOf(8f, maxSize)
            if (!fits(hi)) { while (hi - lo > 0.5f) { val mid = (lo + hi) / 2; if (fits(mid)) lo = mid else hi = mid } } else lo = hi
            val size = lo
            var l = lay(size, width)
            // balance: the narrowest width that keeps the same number of lines
            val lines = l.lineCount
            if (lines > 1) {
                var a = 1; var b = width
                while (b - a > 1) { val m = (a + b) / 2; val t = lay(size, m); if (t.lineCount <= lines && text.split(' ').all { paint.measureText(it) <= m }) b = m else a = m }
                l = lay(size, b)
            }
            val box = size * 1.08f
            for (i in 0 until l.lineCount) {
                val s = l.getLineStart(i); val e = l.getLineEnd(i)
                val sub = text.subSequence(s, e).toString().trimEnd()
                val lw = l.getLineWidth(i)
                val x = when (align) { "center" -> (width - lw) / 2; "right" -> width - lw; else -> 0f }
                val y = baseline(paint, i * box, box)
                // the dim "It's" is the first four characters of the first line
                var dx = x
                if (i == 0 && sub.startsWith("It's")) {
                    val c0 = paint.color; paint.color = dimColor; c.drawText("It's ", dx, y, paint); dx += paint.measureText("It's "); paint.color = c0
                    c.drawText(sub.removePrefix("It's").trimStart(), dx, y, paint)
                } else c.drawText(sub, dx, y, paint)
            }
        }
        var dimColor = 0xFF8A8A8A.toInt()
    }

    class Words(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, WordsView(ctx), host) {
        private val v = view as WordsView
        override fun render(now: Long, zone: String?) {
            val p = PaneText.parts(now, zoneOf(opts, zone))
            val t = timeInWords(p.h, p.mi)
            redrawIf(listOf(t, style, fg).toString()) {
                v.text = t; v.align = align; v.maxSize = style.num("size")?.takeIf { it != 0.0 }?.toFloat() ?: 96f
                v.paint.typeface = host.typefaceFor(style).first; v.paint.color = fg; v.dimColor = color("dim")
                v.paint.letterSpacing = 0f
                v.invalidate()
            }
        }
    }

    // ---------------------------------------------------------------- stacked, sideways and two-line clocks

    class LinesView(ctx: Context) : View(ctx) {
        class Line(val text: String, val size: Float, val face: Typeface, val color: Int, val spacingEm: Float, val alpha: Float, val gapAbove: Float, val box: Float)
        var lines: List<Line> = emptyList(); var align: String? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val total = lines.sumOf { (it.gapAbove + it.box).toDouble() }.toFloat()
            var y = (height - total) / 2                                   // flex column, justify-content: center
            for (l in lines) {
                y += l.gapAbove
                p.typeface = l.face; p.textSize = l.size; p.color = l.color; p.alpha = Math.round(l.alpha * android.graphics.Color.alpha(l.color))
                p.letterSpacing = l.spacingEm; p.fontFeatureSettings = "tnum"
                val w = p.measureText(l.text)
                val x = when (align) { "left" -> 0f; "right" -> width - w; else -> (width - w) / 2 }
                c.drawText(l.text, x, baseline(p, y, l.box), p)
                y += l.box
            }
        }
    }

    class Stacked(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, LinesView(ctx), host) {
        private val v = view as LinesView
        override fun render(now: Long, zone: String?) {
            val o = opts
            val pc = clockPieces(PaneText.parts(now, zoneOf(o, zone)), o)
            val hasSmall = o.bool("show_seconds") || (o.str("format") != "24h" && o["hide_meridiem"] == false)
            val wide = if (style.str("font") == "galactic") 1.35 else 1.0
            val (big, small) = stackedSizes((width.toDouble().takeIf { it > 0 } ?: 200.0) / wide, spec.num("h")?.takeIf { it > 0 } ?: 400.0, hasSmall)
            val face = host.typefaceFor(style).first
            redrawIf(listOf(pc, style, fg, big).toString()) {
                val l = arrayListOf(LinesView.Line(pc.h, big.toFloat(), face, fg, 0f, 1f, 0f, big * 1f), LinesView.Line(pc.m, big.toFloat(), face, fg, 0f, 1f, 0f, big * 1f))
                if (hasSmall) l.add(LinesView.Line(listOf(pc.s, pc.ap).filter { it.isNotEmpty() }.joinToString(" "), small.toFloat(), face, fg, 0.08f, 0.8f,
                    Math.round(small * 0.15f).toFloat(), small * 1f))
                v.lines = l; v.align = align; v.invalidate()
            }
        }
    }

    /** plain_line: the time, and under it the same time small in ordinary digits (system-ui), for a clock in an alien alphabet. */
    class TwoLine(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, LinesView(ctx), host) {
        private val v = view as LinesView
        override fun render(now: Long, zone: String?) {
            val o = opts
            val t = clockLine(clockPieces(PaneText.parts(now, zoneOf(o, zone)), o))
            redrawIf(listOf(t, style, fg).toString()) {
                val sm = S * 0.28f
                v.lines = listOf(LinesView.Line(t, S, host.typefaceFor(style).first, fg, (style.num("letter_spacing")?.toFloat() ?: 0f) / S, 1f, 0f, S * lh),
                    LinesView.Line(t, sm, host.typefaceFor(style + ("font" to "system-sans")).first, fg, 0.12f, 0.7f, sm * 0.15f, sm * lh))
                v.align = align; v.invalidate()
            }
        }
    }

    /** The one-line time turned a quarter to the right, reading top to bottom; the box sets the size. */
    class SidewaysView(ctx: Context) : View(ctx) {
        var text = ""; var size = 32f; var face: Typeface = Typeface.DEFAULT; var color = 0xFFFFFFFF.toInt(); var align: String? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            p.typeface = face; p.textSize = size; p.color = color; p.fontFeatureSettings = "tnum"
            val len = p.measureText(text)
            // along the height: start (left) = top, end (right) = bottom; across: centred
            val along = when (align) { "left" -> 0f; "right" -> height - len; else -> (height - len) / 2 }
            c.save(); c.translate(width / 2f, along); c.rotate(90f)
            c.drawText(text, 0f, baseline(p, -size / 2, size), p)
            c.restore()
        }
    }

    class Sideways(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, SidewaysView(ctx), host) {
        private val v = view as SidewaysView
        override fun render(now: Long, zone: String?) {
            val o = opts
            val t = clockLine(clockPieces(PaneText.parts(now, zoneOf(o, zone)), o))
            val wide = if (style.str("font") == "galactic") 1.35 else 1.0
            val size = sidewaysSize(width.toDouble().takeIf { it > 0 } ?: 120.0, (spec.num("h")?.takeIf { it > 0 } ?: 600.0) / wide, t.length)
            redrawIf(listOf(t, size, style, fg).toString()) {
                v.text = t; v.size = size.toFloat(); v.face = host.typefaceFor(style).first; v.color = fg; v.align = align; v.invalidate()
            }
        }
    }

    // ---------------------------------------------------------------- flip cards

    class CardView(ctx: Context, val card: Card, val shade: String?, private val face: Typeface, private val labelColor: Int) : View(ctx) {
        var value: String = ""; var mer: String? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // a split-flap turn in progress: the old value, the new one, and how far through (0..1); -1 when still
        private var from = ""; private var to = ""; private var t = -1f
        private var anim: android.animation.ValueAnimator? = null

        override fun onDraw(c: Canvas) {
            val fs = card.font.toFloat()
            p.typeface = face; p.textSize = fs
            if (shade == null) {
                // a label: bold, -.02em, the text colour, at the left or right, centred top to bottom
                p.color = labelColor; p.letterSpacing = -0.02f
                val w = p.measureText(value)
                c.drawText(value, if (card.align == "right") width - w else 0f, baseline(p, (height - fs) / 2, fs), p)
                return
            }
            val W = width.toFloat(); val H = height.toFloat(); val mid = H / 2
            if (t < 0f) {
                half(c, value, true); half(c, value, false)
            } else if (t < 0.5f) {
                // the old top half falls forward on the hinge (ease in), showing the new top behind it; the old bottom stays
                half(c, to, true); half(c, from, false)
                val k = ease(t / 0.5f, true)
                flap(c, from, true, Math.cos(k * Math.PI / 2).toFloat(), 0.55f * k)
            } else {
                // the new bottom half swings down from the hinge into place (ease out, a little past and back)
                half(c, to, true); half(c, from, false)
                val k = ease((t - 0.5f) / 0.5f, false)
                flap(c, to, false, k.coerceIn(0f, 1.08f), 0.45f * (1 - minOf(1f, k)))
            }
            mer?.let { m ->
                val light = shade == "light"
                p.textSize = fs * 0.14f; p.letterSpacing = 0.05f; p.style = Paint.Style.FILL
                p.color = if (light) 0xFF111111.toInt() else 0xFFF2F2F2.toInt()
                c.drawText(m, fs * 0.5f, H - fs * 0.35f - p.fontMetrics.descent, p)
            }
            // the seam across the middle
            val light = shade == "light"
            p.style = Paint.Style.FILL; p.color = if (light) 0x8C000000.toInt() else 0xFF000000.toInt()
            val th = maxOf(2f, fs * 0.025f)
            c.drawRect(0f, mid - th / 2, W, mid + th / 2, p)
        }

        /** The fall: slow start, fast at the end (like flip.js's ease-in). The landing: ease-out-back, a touch past and back (its .35,1.15). */
        private fun ease(x: Float, falling: Boolean): Float {
            if (falling) return x * x * x
            val c1 = 0.6f; val c3 = c1 + 1; val u = x - 1
            return 1 + c3 * u * u * u + c1 * u * u
        }

        /** One half of the card face showing [v]: the card (with its corners on that side), its edge and its text, clipped to that half. */
        private fun half(c: Canvas, v: String, top: Boolean) {
            val W = width.toFloat(); val H = height.toFloat(); val mid = H / 2
            c.save()
            c.clipRect(0f, if (top) 0f else mid, W, if (top) mid else H)
            face(c, v)
            c.restore()
        }

        /** The moving flap: half of [v], squashed towards the seam by [k] (1 = flat open, 0 = edge-on), darkened by [shadeAmt]. */
        private fun flap(c: Canvas, v: String, top: Boolean, k: Float, shadeAmt: Float) {
            if (k <= 0.001f) return
            val W = width.toFloat(); val H = height.toFloat(); val mid = H / 2
            c.save()
            c.scale(1f, k, W / 2, mid)                                               // hinged at the seam
            c.clipRect(0f, if (top) 0f else mid, W, if (top) mid else H)
            face(c, v)
            p.style = Paint.Style.FILL; p.color = android.graphics.Color.argb(Math.round(shadeAmt * 255), 0, 0, 0)
            c.drawRect(0f, if (top) 0f else mid, W, if (top) mid else H, p)
            c.restore()
        }

        /** The whole card with [v] on it (the halves and flaps clip this). */
        private fun face(c: Canvas, v: String) {
            val fs = card.font.toFloat(); val W = width.toFloat(); val H = height.toFloat()
            val light = shade == "light"
            val r = fs * 0.08f
            p.style = Paint.Style.FILL; p.color = if (light) 0xFFF2F2F0.toInt() else 0xFF1C1C1C.toInt(); p.letterSpacing = 0f
            c.drawRoundRect(RectF(0f, 0f, W, H), r, r, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = if (light) 0x1F000000 else 0xFF333333.toInt()
            c.drawRoundRect(RectF(0.5f, 0.5f, W - 0.5f, H - 0.5f), r, r, p)
            p.style = Paint.Style.FILL; p.color = if (light) 0xFF111111.toInt() else 0xFFF2F2F2.toInt(); p.letterSpacing = -0.04f
            p.typeface = face; p.textSize = fs
            val w = p.measureText(v)
            c.drawText(v, (W - w) / 2, baseline(p, (H - fs) / 2, fs), p)
        }

        /** Turn over to show [v] as a split-flap does (flip.js flipStep, 0.36 s); the first value just shows. A change that comes while a
         *  flap is still falling waits for it, so the card always ends on the newest value. */
        fun show(v: String, animate: Boolean) {
            if (v == value && v.isNotEmpty()) return
            val first = value.isEmpty()
            if (first || !animate || shade == null) { value = v; anim?.cancel(); t = -1f; invalidate(); return }
            if (t >= 0f) { value = v; return }                                      // the running turn picks it up when it lands
            from = value; to = v; value = v
            anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 360
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { t = it.animatedValue as Float; invalidate() }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        t = -1f; invalidate()
                        if (value != to) { val next = value; value = to; show(next, true) }
                    }
                })
                start()
            }
        }
    }

    class Flip(spec: Map<String, Any?>, private val ctx: Context, host: PaneView, private val clock: Boolean) : PaneWidgets.Base(spec, FrameLayout(ctx), host) {
        private val box = view as FrameLayout
        private var cards: Map<String, CardView>? = null
        private var built: String? = null
        private fun shadeOf(kind: String): String? = if (kind == "label") null else when (opts.str("card_colors")) {
            "light" -> "light"; "dark" -> "dark"; else -> if (kind == "num") "light" else "dark" }

        override fun render(now: Long, zone: String?) {
            val o = opts
            val seconds = clock && o["show_seconds"] == true
            val key = listOf(style, fg, o).toString()
            if (key != built) {
                built = key
                box.removeAllViews(); box.clipChildren = true
                val face = host.typefaceFor(if (style.str("font") == null) style + ("font" to "arimo") + ("weight" to 700.0) else style + ("weight" to 700.0)).first
                val h = spec.num("h")?.takeIf { it > 0 } ?: 200.0
                val list = flipLayout(if (clock) "clock" else o.str("cards"), width.toDouble(), h, seconds)
                cards = list.associate { c ->
                    val cv = CardView(ctx, c, shadeOf(c.kind), face, fg)
                    box.addView(cv, FrameLayout.LayoutParams(c.w.toInt(), c.h.toInt()).apply { leftMargin = c.x.toInt(); topMargin = c.y.toInt() })
                    c.key to cv
                }
            }
            val off = if (clock) 0L else ((o.num("day_offset") ?: 0.0) * 86_400_000).toLong()
            val v = flipValues(PaneText.parts(now + off, zoneOf(o, zone)), o)
            val cs = cards ?: return
            cs.forEach { (k, cv) -> v[k]?.let { cv.show(it, !host.isStill) } }
            if (clock && o.str("format") != "24h" && o["hide_meridiem"] == false) cs["hh"]?.let { if (it.mer != v["ampm"]) { it.mer = v["ampm"]; it.invalidate() } }
        }
    }

    // ---------------------------------------------------------------- the second time zone

    /** timebits.js secondZone: the clock in the top of the box, the second zone's line in the bottom fifth (at least 14 px). */
    class SecondZone(spec: Map<String, Any?>, private val ctx: Context, host: PaneView) : PaneWidgets.Base(spec, FrameLayout(ctx), host) {
        private val box = view as FrameLayout
        private val H = spec.num("h")?.takeIf { it > 0 } ?: 200.0
        private val lineH = maxOf(14, Math.floor(H * 0.2 + 0.5).toInt())
        private val inner: PaneView.Native? = PaneView.Native.make(ctx, spec + ("h" to H - lineH) + ("options" to (opts - "second_timezone")), host)
        private val line = android.widget.TextView(ctx).apply { includeFontPadding = false; setSingleLine(true); gravity = android.view.Gravity.CENTER_VERTICAL }
        init {
            inner?.let { box.addView(it.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, (H - lineH).toInt())) }
            box.addView(line, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, lineH).apply { topMargin = (H - lineH).toInt() })
        }
        override fun applyStyle(style: Map<String, Any?>, tokens: Map<String, String>) {
            inner?.applyStyle(style, tokens)
            super.applyStyle(style, tokens)
        }
        override fun tick(now: Long, zone: String?) { inner?.tick(now, zone); render(now, zone) }
        override fun destroy() { inner?.destroy() }
        override fun render(now: Long, zone: String?) {
            val o = opts
            val tz = o.str("second_timezone")
            if (tz == null || TimeZone.getTimeZone(tz).id != tz) { line.text = ""; return }
            val label = o.str("second_label") ?: zoneName(tz)
            // the web line is plain page text, which shows runs of spaces as one
            val text = secondLine(PaneText.parts(now, zoneOf(o, zone)), PaneText.parts(now, tz), o, label).replace(Regex(" {2,}"), " ")
            val round = o.str("style") in setOf("analog", "alarm", "bars", "words")
            line.gravity = android.view.Gravity.CENTER_VERTICAL or (if (round || o.str("style") == "flip") android.view.Gravity.CENTER_HORIZONTAL else PaneWidgets.gravityOf(align))
            if (text == line.text.toString()) return
            line.text = text
            line.typeface = host.typefaceFor(style).first; line.setTextColor(color("dim")); line.letterSpacing = 0.02f
            var f = Math.floor(lineH * 0.62 + 0.5).toFloat()
            line.paint.textSize = f
            while (line.paint.measureText(text) > width + 1 && f > 8) { f -= 1; line.paint.textSize = f }
            line.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, f)
        }
    }

    /** The clock widget in one of its other looks, or null for the plain digital line (PaneView's own). */
    fun clock(w: Map<String, Any?>, ctx: Context, host: PaneView): PaneView.Native? {
        val o = w["options"].obj()
        if (o.str("second_timezone") != null) return SecondZone(w, ctx, host)
        return when (o.str("style")) {
            "words" -> Words(w, ctx, host)
            "analog", "alarm", "bars" -> Round(w, ctx, host)
            "flip" -> Flip(w, ctx, host, clock = true)
            else -> when {
                o.str("orientation") == "stacked" -> Stacked(w, ctx, host)
                o.str("orientation") == "sideways" -> Sideways(w, ctx, host)
                o.bool("plain_line") -> TwoLine(w, ctx, host)
                else -> null
            }
        }
    }
}
