package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import kotlin.concurrent.thread

/**
 * sky.js's moon drawn natively: the same astronomy (Meeus, "Astronomical Algorithms", ch. 47-49, ported exactly and checked against the
 * player in pane/sky.cases.json), the same drawing (a lit part whose shadow line follows how much is lit, the faint unlit side, the soft
 * seas, or the glow and line looks, or NASA's picture for this hour) and the same words under or beside it.
 */
object PaneSky {
    private const val RAD = Math.PI / 180
    private fun sin(d: Double) = Math.sin(d * RAD)
    private fun cos(d: Double) = Math.cos(d * RAD)
    private fun norm(d: Double) = ((d % 360) + 360) % 360
    private const val DAY = 86400000.0
    private fun jdOf(ms: Double) = ms / DAY + 2440587.5
    private fun msOf(jd: Double) = (jd - 2440587.5) * DAY

    /** The moment (ms, UTC) of a principal phase (Meeus ch. 49): k whole for a new moon, + .25 first quarter, + .5 full, + .75 last quarter. */
    fun phaseTime(k: Double): Double {
        val T = k / 1236.85; val T2 = T * T; val T3 = T2 * T; val T4 = T3 * T
        val jde = 2451550.09766 + 29.530588861 * k + 0.00015437 * T2 - 0.00000015 * T3 + 0.00000000073 * T4
        val E = 1 - 0.002516 * T - 0.0000074 * T2
        val M = 2.5534 + 29.1053567 * k - 0.0000014 * T2 - 0.00000011 * T3
        val Mp = 201.5643 + 385.81693528 * k + 0.0107582 * T2 + 0.00001238 * T3 - 0.000000058 * T4
        val F = 160.7108 + 390.67050284 * k - 0.0016118 * T2 - 0.00000227 * T3 + 0.000000011 * T4
        val O = 124.7746 - 1.56375588 * k + 0.0020672 * T2 + 0.00000215 * T3
        val q = (Math.floor(norm(k * 360) / 90 + 0.5).toInt()) % 4
        var c: Double
        if (q == 0 || q == 2) {
            val n = q == 0
            c = (if (n) -0.4072 else -0.40614) * sin(Mp) + (if (n) 0.17241 else 0.17302) * E * sin(M) + (if (n) 0.01608 else 0.01614) * sin(2 * Mp) +
                (if (n) 0.01039 else 0.01043) * sin(2 * F) + (if (n) 0.00739 else 0.00734) * E * sin(Mp - M) - (if (n) 0.00514 else 0.00515) * E * sin(Mp + M) +
                (if (n) 0.00208 else 0.00209) * E * E * sin(2 * M) - 0.00111 * sin(Mp - 2 * F) - 0.00057 * sin(Mp + 2 * F) + 0.00056 * E * sin(2 * Mp + M) -
                0.00042 * sin(3 * Mp) + 0.00042 * E * sin(M + 2 * F) + 0.00038 * E * sin(M - 2 * F) - 0.00024 * E * sin(2 * Mp - M) - 0.00017 * sin(O) -
                0.00007 * sin(Mp + 2 * M) + 0.00004 * sin(2 * Mp - 2 * F) + 0.00004 * sin(3 * M) + 0.00003 * sin(Mp + M - 2 * F) + 0.00003 * sin(2 * Mp + 2 * F) -
                0.00003 * sin(Mp + M + 2 * F) + 0.00003 * sin(Mp - M + 2 * F) - 0.00002 * sin(Mp - M - 2 * F) - 0.00002 * sin(3 * Mp + M) + 0.00002 * sin(4 * Mp)
        } else {
            c = -0.62801 * sin(Mp) + 0.17172 * E * sin(M) - 0.01183 * E * sin(Mp + M) + 0.00862 * sin(2 * Mp) + 0.00804 * sin(2 * F) +
                0.00454 * E * sin(Mp - M) + 0.00204 * E * E * sin(2 * M) - 0.0018 * sin(Mp - 2 * F) - 0.0007 * sin(Mp + 2 * F) - 0.0004 * sin(3 * Mp) -
                0.00034 * E * sin(2 * Mp - M) + 0.00032 * E * sin(M + 2 * F) + 0.00032 * E * sin(M - 2 * F) - 0.00028 * E * E * sin(Mp + 2 * M) +
                0.00027 * E * sin(2 * Mp + M) - 0.00017 * sin(O) - 0.00005 * sin(Mp - M - 2 * F) + 0.00004 * sin(2 * Mp + 2 * F) - 0.00004 * sin(Mp + M + 2 * F) +
                0.00004 * sin(Mp - 2 * M) + 0.00003 * sin(Mp + M - 2 * F) + 0.00003 * sin(3 * M) + 0.00002 * sin(2 * Mp - 2 * F) + 0.00002 * sin(Mp - M + 2 * F) -
                0.00002 * sin(3 * Mp + M)
            val W = 0.00306 - 0.00038 * E * cos(M) + 0.00026 * cos(Mp) - 0.00002 * cos(Mp - M) + 0.00002 * cos(Mp + M) + 0.00002 * cos(2 * F)
            c += if (q == 1) W else -W
        }
        return msOf(jde + c)
    }

    val PHASES = listOf("new_moon", "waxing_crescent", "first_quarter", "waxing_gibbous", "full_moon", "waning_gibbous", "last_quarter", "waning_crescent")
    val PHASE_NAMES = mapOf("new_moon" to "New moon", "waxing_crescent" to "Waxing crescent", "first_quarter" to "First quarter", "waxing_gibbous" to "Waxing gibbous",
        "full_moon" to "Full moon", "waning_gibbous" to "Waning gibbous", "last_quarter" to "Last quarter", "waning_crescent" to "Waning crescent")

    data class Moon(var lit: Double, val waxing: Boolean, var phase: String, var nextNew: Double?, var nextFull: Double?)

    private const val EPOCH_NEW = 947182440000.0     // Date.UTC(2000, 0, 6, 18, 14)

    /** sky.js moonAt: how much is lit, waxing, the phase name (Home Assistant's Moon sensor names), the next new and full moons. */
    fun moonAt(ms: Double): Moon {
        val T = (jdOf(ms) - 2451545) / 36525
        val D = norm(297.8501921 + 445267.1114034 * T - 0.0018819 * T * T)
        val M = norm(357.5291092 + 35999.0502909 * T - 0.0001536 * T * T)
        val Mp = norm(134.9633964 + 477198.8675055 * T + 0.0087414 * T * T)
        val i = 180 - D - 6.289 * sin(Mp) + 2.1 * sin(M) - 1.274 * sin(2 * D - Mp) - 0.658 * sin(2 * D) - 0.214 * sin(2 * Mp) - 0.11 * sin(D)
        val lit = (1 + cos(i)) / 2; val waxing = D < 180
        val k0 = Math.floor((ms - EPOCH_NEW) / (29.530588861 * DAY)).toInt() - 1
        val events = ArrayList<Pair<Int, Double>>()
        for (k in k0..k0 + 3) for (q in 0 until 4) events.add(q to phaseTime(k + q / 4.0))
        val near = events.firstOrNull { Math.abs(it.second - ms) < 18 * 3600000.0 }
        val phase = if (near != null) PHASES[near.first * 2] else {
            val prev = events.lastOrNull { it.second <= ms }
            PHASES[(if (prev != null) prev.first * 2 + 1 else if (waxing) 1 else 7) % 8]
        }
        fun after(q: Int) = events.firstOrNull { it.first == q && it.second > ms }?.second
        return Moon(lit, waxing, phase, after(0), after(2))
    }

    private val MONTHS = PaneText.FULL_MONTHS

    /** "today", "tomorrow", "on Tuesday" (this week) or "on December 9" for a coming moment, in the display's zone. */
    fun whenText(t: Long, now: Long, zone: String?): String {
        val days = PaneFormat.jsRound((PaneText.dayStart(t, 0, zone) - PaneText.dayStart(now, 0, zone)) / DAY)
        val p = PaneText.parts(t, zone)
        return if (days <= 0) "today" else if (days == 1L) "tomorrow" else if (days < 7) "on " + p.wd else "on " + MONTHS[p.mo - 1] + " " + p.d
    }

    /** NASA's picture of the moon for the hour containing [ms] (sky.js nasaMoonUrl), or "" when that year isn't listed. */
    private val NASA_MOON = mapOf(2025 to listOf(5415, 5416), 2026 to listOf(5587, 5588))
    fun nasaMoonUrl(ms: Long, south: Boolean): String {
        val c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = ms }
        val y = c.get(java.util.Calendar.YEAR)
        val ids = NASA_MOON[y] ?: return ""
        val start = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { clear(); set(y, 0, 1) }.timeInMillis
        val id = ids[if (south) 1 else 0]; val frame = (ms - start) / 3600000 + 1
        fun pad(n: Int) = n.toString().padStart(6, '0')
        return "https://svs.gsfc.nasa.gov/vis/a000000/a" + pad(id / 100 * 100) + "/a" + pad(id) + "/frames/730x730_1x1_30p/moon." + frame.toString().padStart(4, '0') + ".jpg"
    }

    // ---------------------------------------------------------------- drawing

    /** The lit part of a disc (sky.js litPath), lit on the right: the outer half circle, back along half an ellipse (the shadow line). */
    fun litPath(cx: Float, cy: Float, r: Float, lit: Double): Path {
        val rx = (Math.abs(1 - 2 * lit) * r).toFloat()
        return Path().apply {
            moveTo(cx, cy - r)
            arcTo(RectF(cx - r, cy - r, cx + r, cy + r), -90f, 180f)
            if (rx < 0.01f) lineTo(cx, cy - r)
            else arcTo(RectF(cx - rx, cy - r, cx + rx, cy + r), 90f, if (lit > 0.5) 180f else -180f)
            close()
        }
    }

    private val MARIA = listOf(listOf(34, 30, 12, 9), listOf(55, 26, 10, 8), listOf(62, 42, 9, 11), listOf(44, 46, 8, 7), listOf(30, 52, 10, 13),
        listOf(58, 62, 7, 6), listOf(40, 70, 9, 6), listOf(72, 30, 6, 5))

    /** A Skia blur radius for a CSS/SVG Gaussian sigma. */
    private fun blurRadius(sigma: Float) = maxOf(0.1f, (sigma - 0.5f) / 0.57735f)

    /**
     * The drawn moon (sky.js moonSvg) as a picture [size] px square plus [pad] px all round for the glow. Drawn in software once each time
     * it changes, because Android 6's hardware drawing cannot blur (the seas and the glow).
     */
    fun moonBitmap(m: Moon, size: Int, look: String, south: Boolean, ink: Int): Pair<Bitmap, Int> {
        val pad = if (look == "glow") Math.round(size * 0.06f) * 3 else 0
        val bmp = Bitmap.createBitmap(size + 2 * pad, size + 2 * pad, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.translate(pad.toFloat(), pad.toFloat())
        c.scale(size / 100f, size / 100f)                    // the drawing's own 100 x 100 box
        val r = 48f
        val flip = (if (m.waxing) 1 else -1) * (if (south) -1 else 1)
        val lit = litPath(50f, 50f, r, m.lit)
        val bounds = RectF().also { lit.computeBounds(it, true) }
        if (flip < 0) lit.transform(Matrix().apply { setScale(-1f, 1f); postTranslate(100f, 0f) })
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (look == "line") {
            p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = ink; p.alpha = Math.round(0.55f * Color.alpha(ink))
            c.drawCircle(50f, 50f, r, p)
            p.style = Paint.Style.FILL; p.color = ink
            c.drawPath(lit, p)
            return bmp to pad
        }
        if (look != "glow") { p.color = 0xFF1C1F25.toInt(); c.drawCircle(50f, 50f, r, p) }       // the unlit side, faintly visible (earthshine)
        if (look == "glow") {
            // drop-shadow(0 0 <6% of the size> rgba(235, 240, 255, .55)): a blur of the lit shape behind it
            val sigma = Math.round(size * 0.06f) / 2f * (100f / size)
            p.color = 0x8CEBF0FF.toInt()
            p.maskFilter = BlurMaskFilter(blurRadius(sigma), BlurMaskFilter.Blur.NORMAL)
            c.drawPath(lit, p)
            p.maskFilter = null
        }
        // the radial gradient: centre 42% 38%, radius 70% of the lit part's own box (objectBoundingBox), flipped with it
        val g = RadialGradient(0.42f, 0.38f, 0.7f, 0xFFFBF8EE.toInt(), if (look == "glow") 0xFFE9ECF4.toInt() else 0xFFCFC8B5.toInt(), Shader.TileMode.CLAMP)
        g.setLocalMatrix(Matrix().apply {
            setScale(bounds.width(), bounds.height()); postTranslate(bounds.left, bounds.top)
            if (flip < 0) { postScale(-1f, 1f); postTranslate(100f, 0f) }
        })
        p.shader = g; p.color = 0xFFFFFFFF.toInt()
        c.drawPath(lit, p)
        p.shader = null
        if (look != "glow") {
            // the seas: the ellipses together, blurred (stdDeviation 2.2), at 30%, only on the lit part
            val s = size / 100f
            val mask = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8)
            val mc = Canvas(mask)
            mc.scale(s, s)
            if (south) mc.rotate(180f, 50f, 50f)
            val mp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt() }
            for ((x, y, rx, ry) in MARIA) mc.drawOval(RectF(x - rx * 0.85f, y - ry * 0.85f, x + rx * 0.85f, y + ry * 0.85f), mp)
            c.save()
            c.clipPath(lit)
            c.scale(1 / s, 1 / s)
            val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF8F8A7C.toInt(); alpha = Math.round(0.3f * 255)
                maskFilter = BlurMaskFilter(blurRadius(2.2f * s), BlurMaskFilter.Blur.NORMAL)
            }
            c.drawBitmap(mask, 0f, 0f, sp)
            c.restore()
            mask.recycle()
        }
        return bmp to pad
    }

    private object Color { fun alpha(c: Int) = (c ushr 24) and 0xFF }

    /** The moon's picture in its size x size box; a glow or NASA's picture (scaled 1.12 to trim its margin) may spill past it. */
    class MoonView(ctx: Context) : View(ctx) {
        var picture: Bitmap? = null; var pad = 0; var photo = false
        private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val b = picture ?: return
            if (photo) {
                // object-fit: cover in the square, then transform: scale(1.12) about the middle
                val s = maxOf(width.toFloat() / b.width, height.toFloat() / b.height) * 1.12f
                c.save(); c.translate(width / 2f, height / 2f); c.scale(s, s); c.drawBitmap(b, -b.width / 2f, -b.height / 2f, p); c.restore()
            } else c.drawBitmap(b, -pad.toFloat(), -pad.toFloat(), p)
        }
    }

    class MoonWidget(spec: Map<String, Any?>, private val ctx: Context, host: PaneView) :
        PaneWidgets.Base(spec, LinearLayout(ctx).apply { clipChildren = false; clipToPadding = false }, host) {
        private val box = view as LinearLayout
        private var photoUrl: String? = null
        private var photoBmp: Bitmap? = null
        private var photoFailed = false

        override fun render(now: Long, zone: String?) {
            val o = opts
            val entity = host.entityOf(id, "entity")
            val look = o.str("look") ?: "realistic"; val layout = o.str("layout") ?: "stacked"
            val m = moonAt(now.toDouble())
            var rise: Long? = null; var set: Long? = null
            var stKey: Any? = null
            if (entity != null) {
                if (!host.io.hasState(entity)) return                // the player waits for the sensor's state before drawing
                val st = host.io.state(entity)
                stKey = st
                val state = st?.get("state") as? String
                val ok = state != null && state !in setOf("unknown", "unavailable", "")
                val name = if (ok) state!!.lowercase().replace(Regex("\\s+"), "_") else ""
                if (name in PHASES) m.phase = name
                val a = if (ok) st?.get("attributes").obj() else emptyMap()
                val f = a["illumination_fraction"]
                val pct = when (f) { is Double -> f; is String -> f.trim().let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() ?: Double.NaN }; else -> Double.NaN }
                if (f != null && !pct.isNaN() && !pct.isInfinite()) m.lit = if (pct > 1) pct / 100 else pct
                fun t(v: Any?) = (v as? String)?.let { PaneFormat.parseIso(it) }
                m.nextFull = t(a["next_full_moon"])?.toDouble() ?: m.nextFull
                m.nextNew = t(a["next_new_moon"])?.toDouble() ?: m.nextNew
                rise = t(a["moonrise"]); set = t(a["moonset"])
            }
            val every = if (look == "photo") 30 * 60000L else 10 * 60000L
            val wantPhoto = if (look == "photo") nasaMoonUrl(now, o.str("hemisphere") == "south") else ""
            if (wantPhoto.isNotEmpty() && wantPhoto != photoUrl) fetchPhoto(wantPhoto)
            redrawIf(listOf(now / every, stKey, style, fg, System.identityHashCode(photoBmp), photoFailed).toString()) { draw(m, now, zone, look, layout, rise, set) }
        }

        private fun fetchPhoto(url: String) {
            photoUrl = url; photoFailed = false
            thread(name = "pane-moon", isDaemon = true) {
                val b = PaneMedia.loadBitmap(url, 730, 730)
                view.post { if (photoUrl == url) { if (b != null) photoBmp = b else photoFailed = true; render(com.nimrod.mirrorkiosk.ClockFix.now(), host.io.zone) } }
            }
        }

        private fun draw(m: Moon, now: Long, zone: String?, look: String, layout: String, rise: Long?, set: Long?) {
            val o = opts
            box.removeAllViews()
            val W = width.toDouble().takeIf { it > 0 } ?: 300.0; val H = spec.num("h")?.takeIf { it > 0 } ?: 300.0
            val side = layout == "side"; val only = layout == "moon"
            val lines = ArrayList<String>()
            if (!only && o["show_name"] != false) lines.add(PHASE_NAMES.getValue(m.phase))
            if (!only && o["show_percent"] != false) lines.add(PaneFormat.jsRound(m.lit * 100).toString() + "% lit")
            if (!only && o["show_next"] != false) {
                val full = m.phase == "full_moon"; val t = if (full) m.nextNew else m.nextFull
                if (t != null && t != 0.0) lines.add((if (full) "New moon " else "Full moon ") + whenText(t.toLong(), now, zone))
            }
            if (!only && o["show_rise"] != false && rise != null && set != null && rise != 0L && set != 0L)
                lines.add("Rises " + PaneFormat.ampm(rise, zone) + " · sets " + PaneFormat.ampm(set, zone))
            val fs = style.num("size")?.takeIf { it != 0.0 } ?: 28.0
            val textH = if (lines.isNotEmpty()) fs * (1.3 + (lines.size - 1) * 0.95) else 0.0
            val size = maxOf(24, Math.floor(if (only) minOf(W, H) else if (side) minOf(H, W * 0.45) else minOf(W, H - textH - fs * 0.4)).toInt())
            val right = side && align == "right"
            box.orientation = if (side) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            box.gravity = if (side) Gravity.CENTER_VERTICAL or (if (right) Gravity.END else Gravity.START) else Gravity.CENTER
            val mv = MoonView(ctx)
            val south = o.str("hemisphere") == "south"
            val photo = look == "photo" && photoBmp != null && !photoFailed
            if (photo) { mv.picture = photoBmp; mv.photo = true }
            else if (look == "photo" && photoUrl != null && !photoFailed && nasaMoonUrl(now, south).isNotEmpty()) mv.picture = null   // loading
            else { val (b, pad) = moonBitmap(m, size, if (look == "photo") "realistic" else look, south, fg); mv.picture = b; mv.pad = pad }
            val gap = Math.round(fs * 0.6).toInt()
            val text = if (lines.isEmpty()) null else LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                val ta = if (side) align else "center"
                lines.forEachIndexed { i, line ->
                    val sz = (if (i == 0) fs else fs * 0.72).toFloat()
                    val tv = PaneWidgets.text(ctx, host, style, sz, fg, 1.15f, ta)
                    tv.text = line
                    if (i > 0) tv.alpha = 0.75f
                    addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (i > 0) topMargin = Math.round(fs * 0.15).toInt()
                    })
                }
            }
            val moonLp = LinearLayout.LayoutParams(size, size)
            if (right) {
                text?.let { box.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)); moonLp.leftMargin = gap }
                box.addView(mv, moonLp)
            } else {
                box.addView(mv, moonLp)
                text?.let {
                    box.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (side) leftMargin = gap else topMargin = gap
                    })
                }
            }
        }
    }
}
