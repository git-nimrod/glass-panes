package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import dev.glassworks.engine.vitro.ui.MdiIcons

/**
 * The decorations of fun.js, drawn natively: sparkles (twinkles and stars, optionally twinkling, new every day), petals (falling
 * and swaying, or scattered still) and weather particles (rain, snow, hail, fog and wind, with the ground, frost and the sway). The layouts are the player's own (the seeded generator `rng` and sparkleLayout / petalLayout,
 * ported exactly and checked against the player's answers in pane/fun.cases.json); the motion follows the player's keyframes
 * (gp-twinkle, gp-fall, gp-sway). One view draws the whole decoration and animates only while the pane is not in "still" mode.
 */
object PaneFun {
    // ---------------------------------------------------------------- the player's seeded generator (fun.js rng)

    private fun imul(a: Int, b: Int): Int = a * b                     // 32-bit wrap, like Math.imul

    /** fun.js rng: the same text always gives the same sequence of numbers in [0, 1). */
    fun rng(text: String): () -> Double {
        var h = 1779033703 xor text.length
        for (ch in text) { h = imul(h xor ch.code, -862048943); h = (h shl 13) or (h ushr 19) }   // 3432918353 as a signed 32-bit int
        var a = h
        return {
            a += 0x6D2B79F5
            var t = a
            t = imul(t xor (t ushr 15), t or 1)
            t = t xor (t + imul(t xor (t ushr 7), t or 61))
            ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL) / 4294967296.0
        }
    }

    private val HEX = Regex("^#[0-9a-fA-F]{6}$")
    fun paletteOf(name: String?, own: Any?, palettes: Map<String, List<String>>, fallback: String): List<String> {
        val mine = (own as? List<*>)?.mapNotNull { it as? String }?.filter { HEX.matches(it) } ?: emptyList()
        if (mine.isNotEmpty() && (name == "custom" || name == null)) return mine
        return palettes[name] ?: palettes.getValue(fallback)
    }

    val SPARKLE_PALETTES = mapOf(
        "pastel" to listOf("#ffb3d1", "#d8c6ff", "#bfe8ff", "#b8f0d0", "#ffe3b3", "#ffc9a8", "#ff9fa8"),
        "rainbow" to listOf("#ff5c8a", "#ffd93d", "#6bcb77", "#4d96ff", "#ff9f43", "#9b5de5", "#00e5d0"),
        "gold" to listOf("#ffd76a", "#f5c542", "#ffe9a8", "#e8b04a", "#fff3c4"),
        "silver" to listOf("#ffffff", "#e6ecf2", "#cfd8e3", "#b8c4d4"),
        "ice" to listOf("#bfe8ff", "#9fd6ff", "#e0f4ff", "#c8d8ff"),
    )
    const val TWINKLE4 = "M12 0C13 7 17 11 24 12C17 13 13 17 12 24C11 17 7 13 0 12C7 11 11 7 12 0Z"
    const val KIRA = "M12 0L13.2 10.8L24 12L13.2 13.2L12 24L10.8 13.2L0 12L10.8 10.8Z"
    const val STAR5 = "M12 1.2L14.9 8.6L22.8 9L16.6 13.9L18.7 21.6L12 17.3L5.3 21.6L7.4 13.9L1.2 9L9.1 8.6Z"
    const val PETAL = "M12 23C7 19 4.4 13 7.3 7.2C8.4 5 10 3.7 11 3.2L12 5.2L13 3.2C14 3.7 15.6 5 16.7 7.2C19.6 13 17 19 12 23Z"
    val PETAL_PALETTES = mapOf(
        "sakura" to listOf("#ffc4d6", "#ffb0c8", "#ffd9e4", "#f9a8c0", "#ffe4ec"),
        "plum" to listOf("#f48fb1", "#e57399", "#f8bbd0", "#d81b60"),
        "white" to listOf("#ffffff", "#f6f1f3", "#fbe9ee"),
        "autumn" to listOf("#ff9f43", "#e8b04a", "#d9453d", "#f5c542", "#c0602a"),
    )
    private val PETAL_SPEED = mapOf("slow" to 18.0, "medium" to 12.0, "fast" to 8.0)

    /** JavaScript's Math.round. */
    private fun round(v: Double) = Math.floor(v + 0.5).toInt()
    /** +(v).toFixed(1) */
    private fun fixed1(v: Double) = Math.round(v * 10) / 10.0

    data class Sparkle(val x: Int, val y: Int, val s: Int, val star: Boolean, val color: String, val tilt: Int)

    /** fun.js sparkleLayout: where each sparkle goes in a w x h box. */
    fun sparkleLayout(o: Map<String, Any?>, w: Double, h: Double, seed: String): List<Sparkle> {
        val r = rng(seed); val out = ArrayList<Sparkle>()
        fun inMiddle(x: Int, y: Int, s: Int) = o["keep_middle"] == true && x + s > w * 0.25 && x < w * 0.75 && y + s > h * 0.15 && y < h * 0.7
        val colors = paletteOf(o.str("palette") ?: "pastel", o["colors"], SPARKLE_PALETTES, "pastel")
        val scol = paletteOf(o.str("star_palette") ?: "rainbow", o["star_colors"], SPARKLE_PALETTES, "rainbow")
        val n = maxOf(0, minOf(60, (o.num("count") ?: 10.0).toInt())); val ns = maxOf(0, minOf(60, (o.num("stars") ?: 0.0).toInt()))
        val lo = o.num("min_size")?.takeIf { it != 0.0 } ?: 12.0; val hi = maxOf(lo, o.num("max_size")?.takeIf { it != 0.0 } ?: 34.0)
        val slo = o.num("star_min_size")?.takeIf { it != 0.0 } ?: 14.0; val shi = maxOf(slo, o.num("star_max_size")?.takeIf { it != 0.0 } ?: 30.0)
        fun put(i: Int, count: Int, a: Double, b: Double, list: List<String>, star: Boolean) {
            val s = round(a + r() * (b - a))
            val y = round(((i + r() * 0.8) / count) * maxOf(0.0, h - s))
            var x = round(r() * maxOf(0.0, w - s))
            if (inMiddle(x, y, s)) x = if (r() < 0.5) round(r() * maxOf(0.0, w * 0.25 - s)) else round(w * 0.75 + r() * maxOf(0.0, w * 0.25 - s))
            out.add(Sparkle(x, y, s, star, list[Math.floor(r() * list.size).toInt()], if (star) round((r() - 0.5) * 50) else 0))
        }
        for (i in 0 until n) put(i, n, lo, hi, colors, false)
        for (i in 0 until ns) put(i, ns, slo, shi, scol, true)
        return out
    }

    data class Petal(val x: Int, val y: Int, val s: Int, val color: String, val dur: Double, val delay: Double, val dx: Int, val spin: Int, val sway: Int, val swayDur: Double)

    /** fun.js petalLayout: each petal in a w x h box. */
    fun petalLayout(o: Map<String, Any?>, w: Double, h: Double, seed: String): List<Petal> {
        val r = rng(seed); val out = ArrayList<Petal>()
        val colors = paletteOf(o.str("palette") ?: "sakura", o["colors"], PETAL_PALETTES, "sakura")
        val n = maxOf(0, minOf(40, (o.num("count") ?: 14.0).toInt()))
        val lo = o.num("min_size")?.takeIf { it != 0.0 } ?: 16.0; val hi = maxOf(lo, o.num("max_size")?.takeIf { it != 0.0 } ?: 30.0)
        val base = PETAL_SPEED[o.str("speed")] ?: 18.0
        for (i in 0 until n) {
            val s = round(lo + r() * (hi - lo)); val dur = fixed1(base * (0.8 + r() * 0.5))
            val x = round(((i + r()) / n) * maxOf(0.0, w - s)); val y = round(r() * maxOf(0.0, h - s))
            val color = colors[Math.floor(r() * colors.size).toInt()]
            val delay = -fixed1(r() * dur); val dx = round((r() - 0.3) * 120)
            val spinMag = round(180 + r() * 360); val spin = spinMag * if (r() < 0.5) -1 else 1
            val sway = round(8 + r() * 16); val swayDur = fixed1(3 + r() * 3)
            out.add(Petal(x, y, s, color, dur, delay, dx, spin, sway, swayDur))
        }
        return out
    }

    /** The day in the display's zone (YYYY-MM-DD), so a "new every day" decoration turns over at midnight. */
    fun today(zone: String?): String = PaneText.parts(com.nimrod.mirrorkiosk.ClockFix.now(), zone).let { "%d-%02d-%02d".format(it.y, it.mo, it.d) }

    /** A shape (24 x 24 path) scaled to s px once, so the hardware renderer never stretches a small cached picture of it. */
    // keyed by the path's (cached) hash and the size: building "$d@$s" every frame copied the whole path text for every sparkle
    private val shapes = HashMap<Long, Path>()
    private fun shape(d: String, s: Int) = shapes.getOrPut((d.hashCode().toLong() shl 32) or (s.toLong() and 0xffffffffL)) {
        Path(MdiIcons.parseSvgPath(d, Path.FillType.WINDING)).apply { transform(android.graphics.Matrix().apply { setScale(s / 24f, s / 24f) }) }
    }

    /** CSS ease-in-out (cubic-bezier(.42, 0, .58, 1)) at x, from a table: solving the curve 20 steps deep for every petal on every
     *  frame was a good part of a busy pane's frame time on the mirror. Within 1e-4 of [easeExact]. */
    fun ease(x: Float): Float {
        val f = x.coerceIn(0f, 1f) * EASE_STEPS
        val i = f.toInt().coerceAtMost(EASE_STEPS - 1)
        return EASE[i] + (EASE[i + 1] - EASE[i]) * (f - i)
    }
    private const val EASE_STEPS = 512
    private val EASE = FloatArray(EASE_STEPS + 1) { easeExact(it / EASE_STEPS.toFloat()) }

    /** CSS ease-out (cubic-bezier(0, 0, .58, 1)) at x, from a table like [ease]. */
    fun easeOut(x: Float): Float {
        val f = x.coerceIn(0f, 1f) * EASE_STEPS
        val i = f.toInt().coerceAtMost(EASE_STEPS - 1)
        return EASE_OUT[i] + (EASE_OUT[i + 1] - EASE_OUT[i]) * (f - i)
    }
    private val EASE_OUT = FloatArray(EASE_STEPS + 1) { easeExact(it / EASE_STEPS.toFloat(), 0f) }

    /** CSS ease-in-out (cubic-bezier(.42, 0, .58, 1)), or another curve with y control points 0 and 1 ([x1] 0: ease-out), solved for y at x. */
    fun easeExact(x: Float, x1: Float = 0.42f): Float {
        val t0 = x.coerceIn(0f, 1f)
        var lo = 0f; var hi = 1f; var t = t0
        repeat(20) {
            val bx = 3 * (1 - t) * (1 - t) * t * x1 + 3 * (1 - t) * t * t * 0.58f + t * t * t
            if (bx < t0) lo = t else hi = t
            t = (lo + hi) / 2
        }
        return 3 * (1 - t) * t * t + t * t * t     // y control points 0 and 1
    }

    /**
     * A canvas that redraws while [animating], at most [frameMs] apart: 30 a second, 20 for one as big as the screen (a whole-screen
     * layer makes Android draw the whole pane again each time). Petals and twinkles move slowly, so this looks the same, and a pane
     * with several of them no longer drops to half speed (Nov 29 stress test: 35 fps with 64% slow frames at 60 a second).
     * In update style "still" the clock stops where it is, like the player's paused CSS animations, and nothing is redrawn until it
     * moves again.
     */
    abstract class Animated(ctx: Context, private val host: PaneView) : View(ctx) {
        var animating = false
        private var clock = 0.0
        private var last = -1L
        protected val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val moving = animating && !host.isStill
            if (moving) { val now = SystemClock.uptimeMillis(); if (last >= 0) clock += (now - last) / 1000.0; last = now } else last = -1L
            c.save(); c.clipRect(0, 0, width, height)                // overflow: hidden
            draw(c, clock)
            c.restore()
            if (moving) postInvalidateDelayed(frameMs)
        }
        // counted from inside onDraw, and the redraw then waits for the next vsync: 25 ms lands at about 30 a second, 40 at about 20
        private val frameMs: Long get() = if (width.toLong() * height > 1_000_000L) 40L else 25L
        abstract fun draw(c: Canvas, t: Double)
    }

    // ---------------------------------------------------------------- sparkles

    class SparklesView(ctx: Context, host: PaneView) : Animated(ctx, host) {
        private var items: List<Sparkle> = emptyList()
        private var colors = IntArray(0)
        var kira = false; var twinkle = false
        fun set(list: List<Sparkle>) { items = list; colors = IntArray(list.size) { PaneLook.parse(list[it].color) ?: 0xFFFFFFFF.toInt() } }
        override fun draw(c: Canvas, t: Double) {
            items.forEachIndexed { i, s ->
                val base = if (s.star) 0.92f else 0.8f
                var op = base
                if (twinkle) {
                    // gp-twinkle: (3 + i % 5) s, starting (i % 7) * .6 s late; full, 35% at the middle, full again, eased each half
                    val dur = 3 + (i % 5); val start = Math.round((i % 7) * 0.6 * 10) / 10.0
                    if (t >= start) {
                        val x = (((t - start) % dur) / dur).toFloat()
                        op = if (x < 0.5f) base + (base * 0.35f - base) * ease(x * 2) else base * 0.35f + (base - base * 0.35f) * ease((x - 0.5f) * 2)
                    }
                }
                p.color = colors[i]; p.alpha = Math.round(op * 255)
                c.save(); c.translate(s.x.toFloat(), s.y.toFloat())
                if (s.tilt != 0) c.rotate(s.tilt.toFloat(), s.s / 2f, s.s / 2f)
                c.drawPath(shape(if (s.star) STAR5 else if (kira) KIRA else TWINKLE4, s.s), p)
                c.restore()
            }
        }
    }

    class Sparkles(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, SparklesView(ctx, host), host) {
        private val v = view as SparklesView
        private var day: String? = null
        /** whole_screen: drawn on a layer over the whole pane, behind every widget, wherever the widget's own box is. */
        override val fullScreen: Boolean get() = opts.bool("whole_screen")
        override fun applyStyle(style: Map<String, Any?>, tokens: Map<String, String>) {
            super.applyStyle(style, tokens)
            if (fullScreen) view.alpha = 1f        // the player's layer sits outside the widget's box, so the widget's opacity skips it
        }
        override fun render(now: Long, zone: String?) {
            val d = if (opts.str("change") == "never") "" else today(zone)
            if (d == day) return
            day = d
            val w = if (fullScreen) 1080.0 else width.toDouble().takeIf { it > 0 } ?: 200.0
            val h = if (fullScreen) 1920.0 else spec.num("h")?.takeIf { it > 0 } ?: 600.0
            v.set(sparkleLayout(opts, w, h, "sparkles" + host.paneId + id + d))
            v.kira = opts.str("shape") == "kira"
            v.twinkle = opts.bool("twinkle"); v.animating = v.twinkle
            v.invalidate()
        }
    }

    // ---------------------------------------------------------------- petals

    class PetalsView(ctx: Context, host: PaneView) : Animated(ctx, host) {
        private var items: List<Petal> = emptyList()
        private var colors = IntArray(0)
        var opacity = 0.85f; var still = false; var boxH = 800f
        fun set(list: List<Petal>) { items = list; colors = IntArray(list.size) { PaneLook.parse(list[it].color) ?: 0xFFFFFFFF.toInt() } }
        override fun draw(c: Canvas, t: Double) {
            items.forEachIndexed { i, pt ->
                p.color = colors[i]; p.alpha = Math.round(opacity * 255)
                c.save()
                if (still) {
                    c.translate(pt.x.toFloat(), pt.y.toFloat()); c.rotate(pt.spin.toFloat(), pt.s / 2f, pt.s / 2f)
                } else {
                    // gp-fall (linear; the negative delay means it is already part way down at the start) moves and turns the outer box,
                    // gp-sway moves the petal side to side inside it
                    val fall = boxH + pt.s * 2 + 8
                    val prog = (((t - pt.delay) % pt.dur) / pt.dur).toFloat()
                    val sp = (((t - pt.delay) % pt.swayDur) / pt.swayDur).toFloat()
                    val swayX = if (sp < 0.5f) -pt.sway + 2 * pt.sway * ease(sp * 2) else pt.sway - 2 * pt.sway * ease((sp - 0.5f) * 2)
                    c.translate(pt.x + pt.dx * prog, -pt.s - 4 + fall * prog)
                    c.rotate(pt.spin * prog, pt.s / 2f, pt.s / 2f)
                    c.translate(swayX, 0f)
                }
                c.drawPath(shape(PETAL, pt.s), p)
                c.restore()
            }
        }
    }

    class Petals(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, PetalsView(ctx, host), host) {
        private val v = view as PetalsView
        private var day: String? = null
        override fun render(now: Long, zone: String?) {
            val still = opts.str("motion") == "still"
            val d = if (still) today(zone) else ""
            if (d == day) return
            day = d
            val w = width.toDouble().takeIf { it > 0 } ?: 400.0
            val h = spec.num("h")?.takeIf { it > 0 } ?: 800.0
            v.set(petalLayout(opts, w, h, "petals" + host.paneId + id + d))
            v.opacity = ((opts.num("opacity") ?: 85.0) / 100).toFloat()
            v.still = still; v.boxH = h.toFloat()
            v.animating = !still
            v.invalidate()
        }
    }

    // ---------------------------------------------------------------- weather particles (fun.js weatherParticles)

    /** Weather conditions and the effect each shows (fun.js FX_OF_CONDITION). */
    val FX_OF_CONDITION = mapOf("rainy" to "rain", "pouring" to "downpour", "lightning-rainy" to "storm", "lightning" to "lightning", "snowy" to "snow",
        "snowy-rainy" to "sleet", "hail" to "hail", "fog" to "fog", "windy" to "wind", "windy-variant" to "wind")

    /** Per effect (fun.js FX): how many of each particle at medium amount, in the player's order, and lightning, mist or wind. */
    class FxSpec(val counts: Map<String, Int> = emptyMap(), val flash: Boolean = false, val mist: Boolean = false, val wind: Int = 0) {
        val rain get() = "rain" in counts
        val snow get() = "snow" in counts
        val hail get() = "hail" in counts
    }
    val FX: Map<String, FxSpec> = mapOf(
        "rain" to FxSpec(linkedMapOf("rain" to 55)), "downpour" to FxSpec(linkedMapOf("rain" to 100)),
        "storm" to FxSpec(linkedMapOf("rain" to 85), flash = true), "lightning" to FxSpec(flash = true),
        "snow" to FxSpec(linkedMapOf("snow" to 45)), "sleet" to FxSpec(linkedMapOf("rain" to 35, "snow" to 18)),
        "hail" to FxSpec(linkedMapOf("hail" to 40, "rain" to 15)), "fog" to FxSpec(mist = true), "wind" to FxSpec(wind = 2),
    )
    private val FX_AMOUNT = mapOf("light" to 0.5, "medium" to 1.0, "heavy" to 1.6)
    const val FX_MAX = 160
    /** On the mirror (the player's own cap there, Dec 6 2026 stress test). */
    const val FX_MAX_MIRROR = 90
    private val FX_COLOR = mapOf("rain" to "#b8d0ff", "snow" to "#ffffff", "hail" to "#e6f2ff")

    /** fun.js fxEffect: the effect to draw, null for nothing. [cond]: the bound weather entity's state (null: none). */
    fun fxEffect(o: Map<String, Any?>, cond: String?): String? {
        val e = o.str("effect") ?: "auto"
        if (e != "auto") return if (e in FX) e else null
        return FX_OF_CONDITION[cond]
    }

    private val MPH = mapOf("mph" to 1.0, "km/h" to 0.6214, "m/s" to 2.237, "kn" to 1.151, "ft/s" to 0.6818)
    private fun jsNumber(v: Any?): Double = when (v) { null -> Double.NaN; is Number -> v.toDouble(); is Boolean -> if (v) 1.0 else 0.0
        is String -> v.trim().let { t -> if (t.isEmpty()) 0.0 else t.toDoubleOrNull() ?: Double.NaN }; else -> Double.NaN }

    /** fun.js fxWindMph: the wind in mph from a weather entity's attributes (0 when it gives none). */
    fun fxWindMph(attrs: Map<String, Any?>?): Double {
        val a = attrs ?: emptyMap(); val v = jsNumber(a["wind_speed"])
        return if (v > 0) v * (MPH[a["wind_speed_unit"] as? String] ?: MPH.getValue("km/h")) else 0.0
    }

    /** fun.js fxTempC: the temperature in °C from a weather entity's attributes, or null. */
    fun fxTempC(attrs: Map<String, Any?>?): Double? {
        val a = attrs ?: emptyMap(); val t = jsNumber(a["temperature"])
        if (a["temperature"] == null || t.isNaN()) return null
        return if (((a["temperature_unit"] as? String) ?: "").contains('F')) (t - 32) * 5 / 9 else t
    }

    /** fun.js fxWindBand: 0 under 13 mph, 1 up to 24, 2 up to 38, 3 from 39. */
    fun fxWindBand(mph: Double): Int = if (mph >= 39) 3 else if (mph >= 25) 2 else if (mph >= 13) 1 else 0

    /** fun.js fxSlant: the rain's slant in degrees: the option, or with effect auto, from the wind (at most 25). */
    fun fxSlant(o: Map<String, Any?>, attrs: Map<String, Any?>?): Double {
        (o["slant"] as? Number)?.let { return maxOf(-30.0, minOf(30.0, it.toDouble())) }
        val mph = fxWindMph(attrs)
        if ((o.str("effect") ?: "auto") != "auto" || !(mph > 0)) return 0.0
        return round(minOf(25.0, (mph * 1.609) / 2)).toDouble()
    }

    /** fun.js fxSeason: meteorological seasons, swapped in the south. [month]: 0 = January. */
    fun fxSeason(month: Int, hemisphere: String?): String {
        val north = listOf("winter", "winter", "spring", "spring", "spring", "summer", "summer", "summer", "autumn", "autumn", "autumn", "winter")[month]
        if (hemisphere != "south") return north
        return mapOf("winter" to "summer", "summer" to "winter", "spring" to "autumn", "autumn" to "spring").getValue(north)
    }

    private val BLOW = mapOf(
        "leaves" to listOf("#d9622b", "#e8a23a", "#b8432a", "#c9862f"), "leaves_green" to listOf("#5f9e3a", "#7cb342", "#4c8a2e"),
        "leaves_dry" to listOf("#8a6a45", "#a0805a", "#6f5538"), "petals" to listOf("#ffd1dc", "#ffe4ec", "#f7b6c8"), "snow" to listOf("#ffffff"),
    )

    /** fun.js fxBlowing: what the wind blows across (null: nothing). */
    fun fxBlowing(o: Map<String, Any?>, season: String, snowy: Boolean): String? {
        val b = o.str("blowing") ?: "seasonal"
        if (b == "off") return null
        if (b != "seasonal") return if (b in BLOW) b else null
        return mapOf("autumn" to "leaves", "spring" to "petals", "summer" to "leaves_green")[season] ?: if (snowy) "snow" else "leaves_dry"
    }

    /** fun.js groundStep: the ground ([snow], [water], 0 to 1 each) after [min] minutes of weather [cond] at [tempC]. */
    fun groundStep(snow0: Double, water0: Double, cond: String?, tempC: Double?, min: Double): Pair<Double, Double> {
        val c = cond ?: ""; val t = tempC ?: 10.0; val m = maxOf(0.0, minOf(min, 24.0 * 60))
        var snow = snow0; var water = water0
        val snowing = c == "snowy" || c == "snowy-rainy" || c == "hail"
        val raining = c in setOf("rainy", "pouring", "lightning-rainy") || (c == "snowy-rainy" && t > 1)
        val sunny = c == "sunny" || c == "clear-night"
        if (snowing && t <= 1) snow += m / (if (c == "snowy") 120 else 240)
        else {
            val hours = if (t <= 0) 48 else if (t <= 5) 6 else 2
            snow -= (m / (hours * 60)) * (if (raining) 2 else 1) * (if (sunny && t > 0) 1.5 else 1.0)
        }
        if (raining) water += m / (mapOf("pouring" to 15, "lightning-rainy" to 20)[c] ?: 40)
        else if (t > 0) water -= m / ((if (sunny) 1 else 2) * 60)
        return maxOf(0.0, minOf(1.0, snow)) to maxOf(0.0, minOf(1.0, water))
    }

    /** fun.js depthLevel: a snow depth sensor's state as a pile from 0 to 1 (20 cm is full), or null. */
    fun depthLevel(st: Map<String, Any?>?): Double? {
        if (st == null) return null
        val raw = st["state"]; val v = jsNumber(raw)
        if (v.isNaN() || raw == "unavailable" || raw == "unknown") return null
        val unit = st["attributes"].obj().str("unit_of_measurement") ?: "cm"
        val cm = v * (mapOf("in" to 2.54, "\"" to 2.54, "mm" to 0.1, "m" to 100.0, "ft" to 30.48)[unit] ?: 1.0)
        return maxOf(0.0, minOf(1.0, cm / 20))
    }

    private fun fixed2(v: Double) = Math.round(v * 100) / 100.0

    data class Drop(val kind: String, val x: Int, val s: Int, val len: Int, val dur: Double, val delay: Double, val dx: Int, val sway: Int, val swayDur: Double, val op: Double)

    /** fun.js fxLayout: each falling particle in a w x h box, at most [max]. */
    fun fxLayout(o: Map<String, Any?>, effect: String?, w: Double, h: Double, slant: Double, seed: String, max: Int = FX_MAX): List<Drop> {
        val r = rng(seed); val out = ArrayList<Drop>(); val spec = FX[effect] ?: FxSpec()
        val amount = FX_AMOUNT[o.str("amount")] ?: 1.0; val area = maxOf(0.35, minOf(1.6, (w * h) / (1000 * 1200)))
        val speed = mapOf("slow" to 1.4, "medium" to 1.0, "fast" to 0.7)[o.str("speed")] ?: 1.0
        val tan = Math.tan((slant * Math.PI) / 180); val shift = round((h + 120) * tan)
        val left = minOf(0, -shift); val span = w + Math.abs(shift)
        var budget = minOf(FX_MAX, max)
        for ((kind, count) in spec.counts) {
            val n = minOf(budget, round(count * amount * area))
            budget -= n
            val rain = kind == "rain"; val snow = kind == "snow"
            for (i in 0 until n) {
                val s = if (rain) (if (r() < 0.3) 3 else 2) else if (snow) round(6 + r() * 10) else round(5 + r() * 4)
                val base = (if (rain) 0.55 + r() * 0.45 else if (snow) 8 + r() * 6 else 1 + r() * 0.5) * speed * (if (effect == "downpour") 0.8 else 1.0)
                val dur = fixed2(base)
                val x = round(left + ((i + r()) / n) * span)
                val len = if (rain) round(36 + r() * 50) else s
                val delay = -fixed2(r() * dur)
                val dx = if (snow) round((r() - 0.5) * 60 + shift * 0.3) else shift
                val sway = if (snow) round(6 + r() * 14) else 0
                val swayDur = fixed1(2.5 + r() * 3)
                val op = fixed2(if (rain) 0.5 + r() * 0.45 else 0.6 + r() * 0.4)
                out.add(Drop(kind, x, s, len, dur, delay, dx, sway, swayDur, op))
            }
        }
        return out
    }

    data class Blow(val x0: Int, val y: Int, val dy: Int, val s: Int, val dur: Double, val delay: Double, val spin: Int, val color: String, val w: Int)

    /** fun.js blowLayout: what the wind blows across in wind band [band] (1 to 3), at most 18. */
    fun blowLayout(kind: String?, band: Int, w: Double, h: Double, seed: String): List<Blow> {
        val colors = BLOW[kind]
        if (band == 0 || colors == null) return emptyList()
        val r = rng(seed); val n = listOf(0, 4, 10, 18)[band]; val out = ArrayList<Blow>()
        val (lo, hi) = listOf(0.0 to 0.0, 10.0 to 15.0, 5.0 to 8.0, 2.4 to 4.0)[band]
        for (i in 0 until n) {
            val dur = fixed1(lo + r() * (hi - lo))
            val s = if (kind == "snow") round(4 + r() * 5) else round(18 + r() * 16)
            val y = round((if (kind == "snow") 0.55 + r() * 0.45 else 0.08 + r() * 0.84) * h)
            val dy = round((r() - 0.3) * 260)
            val delay = -fixed2((i.toDouble() / n) * dur + r() * 0.5)
            val sign = if (r() < 0.5) -1 else 1
            val spin = round(sign * (180 + r() * 540))
            val color = colors[Math.floor(r() * colors.size).toInt()]
            out.add(Blow(-s * 2, y, dy, s, dur, delay, spin, color, round(w + s * 4)))
        }
        return out
    }

    /** fun.js pileProfile: the drifts along the top of a pile [ph] px high: (x, y below the pile's top) every eighth of the width. */
    fun pileProfile(w: Double, ph: Int, seed: String): List<Pair<Int, Int>> {
        val r = rng(seed)
        return (0..8).map { i -> round((i / 8.0) * w) to round(ph * (0.25 + r() * 0.35)) }
    }

    /** fun.js pileSurface: how far below the pile's top its surface is at x. */
    fun pileSurface(pts: List<Pair<Int, Int>>, x: Double): Int {
        if (x <= pts[0].first) return pts[0].second
        for (i in 1 until pts.size) {
            if (x <= pts[i].first) {
                val (x0, y0) = pts[i - 1]; val (x1, y1) = pts[i]
                return round(y0 + ((x - x0) / (if (x1 - x0 == 0) 1 else x1 - x0)) * (y1 - y0))
            }
        }
        return pts.last().second
    }

    /** fun.js pileHeight: a pile's height in px for a level from 0 to 1 in a box [h] high (0: none). */
    fun pileHeight(level: Double, h: Double): Int = if (level > 0) round(level * minOf(150.0, h * 0.08)) + 6 else 0

    /** fun.js pilePath: the pile's outline, [ph] px high across [w], with soft drifts (quadratic curves through the drift points). */
    fun pilePath(w: Float, ph: Int, pts: List<Pair<Int, Int>>): Path = Path().apply {
        moveTo(0f, ph.toFloat()); lineTo(0f, pts[0].second.toFloat())
        for (i in 1 until pts.size) {
            val mx = round((pts[i - 1].first + pts[i].first) / 2.0)
            quadTo(pts[i - 1].first.toFloat(), pts[i - 1].second.toFloat(), mx.toFloat(), round((pts[i - 1].second + pts[i].second) / 2.0).toFloat())
        }
        lineTo(w, pts.last().second.toFloat()); lineTo(w, ph.toFloat()); close()
    }

    /** How much the pane's other widgets rock in each wind band (fun.js SWAY): degrees, px sideways, seconds a gust takes. */
    private val SWAY = listOf(null, Triple(0.25f, 1.5f, 6f), Triple(0.5f, 3f, 4.2f), Triple(0.8f, 5f, 3f))

    /** gp-gust at x (0 to 1 of a gust): (rotation, shift) as fractions of the band's, eased in and out between its keyframes. */
    fun gust(x: Float): Pair<Float, Float> {
        val keys = floatArrayOf(0f, 0.35f, 0.55f, 0.75f, 1f)
        val rot = floatArrayOf(0f, 1f, -0.35f, 0.6f, 0f); val sh = floatArrayOf(0f, 1f, 0f, 0.5f, 0f)
        var k = 0; while (k < 3 && x > keys[k + 1]) k++
        val f = ease(((x - keys[k]) / (keys[k + 1] - keys[k])).coerceIn(0f, 1f))
        return (rot[k] + (rot[k + 1] - rot[k]) * f) to (sh[k] + (sh[k + 1] - sh[k]) * f)
    }

    /** gp-flash at x (0 to 1 of its loop): the flash's opacity. */
    fun flashAt(x: Float): Float {
        val keys = floatArrayOf(0.88f, 0.89f, 0.90f, 0.915f, 0.94f); val op = floatArrayOf(0f, 0.5f, 0.08f, 0.38f, 0f)
        if (x <= keys[0] || x >= keys[4]) return 0f
        var k = 0; while (x > keys[k + 1]) k++
        return op[k] + (op[k + 1] - op[k]) * (x - keys[k]) / (keys[k + 1] - keys[k])
    }

    /** gp-hop at x: (rise in px, opacity), eased out between its keyframes. */
    fun hopAt(x: Float): Pair<Float, Float> {
        val keys = floatArrayOf(0f, 0.55f, 0.6f, 0.75f, 0.95f, 1f)
        // the transform's own keyframes are 55% (0), 75% (-34) and 95% (0); at 60% it is part way up
        val y = when { x <= 0.55f -> 0f; x <= 0.75f -> -34f * easeOut((x - 0.55f) / 0.2f); x <= 0.95f -> -34f + 34f * easeOut((x - 0.75f) / 0.2f); else -> 0f }
        val ops = floatArrayOf(0f, 0f, 0.9f, 0.8f, 0f, 0f)
        var k = 0; while (k < 4 && x > keys[k + 1]) k++
        val op = ops[k] + (ops[k + 1] - ops[k]) * easeOut(((x - keys[k]) / (keys[k + 1] - keys[k])).coerceIn(0f, 1f))
        return y to op
    }

    private fun loop(t: Double, delay: Double, dur: Double): Float = if (dur <= 0) 0f else ((((t - delay) % dur) + dur) % dur / dur).toFloat()

    /** '#rrggbb' at opacity [op] as an Android colour. */
    private fun argb(hex: String, op: Double): Int = ((Math.round(op.coerceIn(0.0, 1.0) * 255).toInt()) shl 24) or ((PaneLook.parse(hex) ?: -1) and 0xFFFFFF)

    /**
     * The whole weather picture of one widget on one canvas: falling rain, snow and hail (each landing on the pile), lightning, mist,
     * frost, what the wind blows, and the ground (puddles with rings, the pile, hopping hail). The layouts are the player's own; the
     * motion follows the player's keyframes. Layers are rebuilt only when what they show changes, like the player's.
     */
    class WeatherView(ctx: Context, host: PaneView) : Animated(ctx, host) {
        var fade = 0.8f
        var boxW = 1080f; var boxH = 1920f
        private class Fall(val d: Drop, val color: Int, val fall: Float, val dx: Float, val dur: Double, val delay: Double, val land: Boolean, val shader: Shader)
        private var falls: List<Fall> = emptyList()
        private var flashEvery = 0.0
        private var flashShader: Shader? = null
        private var mist = false
        private var frost = false
        private class Leaf(val b: Blow, val color: Int, val shape: Path, val flutter: Double)
        private var leaves: List<Leaf> = emptyList()
        private var blowKind: String? = null
        private class Puddle(val rect: RectF, val fill: Int, val rim: Int)
        private class Ring(val rect: RectF, val dur: Double, val delay: Double)
        private class Hail(val x: Float, val bottom: Float, val s: Int, val dur: Double, val delay: Double, val shader: Shader)
        private var puddles: List<Puddle> = emptyList(); private var rings: List<Ring> = emptyList(); private var hail: List<Hail> = emptyList()
        private var pile: Path? = null; private var pileTop = 0f; private var pileColor = 0
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        fun setFall(drops: List<Drop>, color: String?, slantDeg: Double, pile: Int, pts: List<Pair<Int, Int>>?) {
            falls = drops.map { p ->
                val c = argb(color ?: FX_COLOR.getValue(p.kind), p.op)
                val full = boxH + p.len + 16
                val land = if (pts != null) boxH - pile + pileSurface(pts, (p.x + p.dx).toDouble()) + 8 else full
                val k = land / full
                val shader: Shader = if (p.kind == "rain") LinearGradient(0f, 0f, 0f, p.len.toFloat(), c and 0xFFFFFF, c, Shader.TileMode.CLAMP)
                    else RadialGradient(p.s / 2f, p.s / 2f, p.s * 0.7071f, intArrayOf(c, c, c and 0xFFFFFF), floatArrayOf(0f, 0.35f, 0.72f), Shader.TileMode.CLAMP)
                Fall(p, c, land, Math.round(p.dx * (if (pts != null) k else 1f)).toFloat(), fixed2(p.dur * k), fixed2(p.delay * k), pts != null, shader)
            }
            slant = slantDeg.toFloat()
        }
        private var slant = 0f
        fun setFlash(every: Double) { flashEvery = every; flashShader = null }
        fun setMist(on: Boolean) { mist = on; mistShader = null }
        fun setFrost(on: Boolean) { frost = on }
        fun setBlow(kind: String?, list: List<Blow>) {
            blowKind = kind
            leaves = list.map { b ->
                val h = if (kind == "snow") b.s.toFloat() else Math.round(b.s * 0.6f).toFloat()
                val r = RectF(0f, 0f, b.s.toFloat(), h)
                val shape = Path().apply {
                    when (kind) {
                        "snow" -> addOval(r, Path.Direction.CW)
                        "petals" -> addRoundRect(r, floatArrayOf(b.s * .5f, h * .6f, b.s * .5f, h * .6f, b.s * .5f, h * .4f, b.s * .5f, h * .4f), Path.Direction.CW)
                        else -> addRoundRect(r, floatArrayOf(0f, 0f, b.s * .8f, h * .8f, 0f, 0f, b.s * .8f, h * .8f), Path.Direction.CW)
                    }
                }
                Leaf(b, argb(b.color, 0.85), shape, fixed1(0.8 + (b.s % 5) * 0.2))
            }
        }

        /** The ground (fun.js drawGround): [sq] the pile in twentieths, [wq] the puddles in twentieths. */
        fun setGround(sq: Int, wq: Int, icy: Boolean, slush: Boolean, rainingNow: Boolean, hailing: Boolean, seed: String) {
            val r = rng(seed + "ground"); val W = boxW.toDouble(); val H = boxH.toDouble()
            val ps = ArrayList<Puddle>(); val rs = ArrayList<Ring>(); val hs = ArrayList<Hail>()
            if (wq > 0) {
                val n = 2 + Math.floor(r() * 3).toInt()
                for (i in 0 until n) {
                    val pw = round((0.35 + 0.65 * wq / 20) * W * (0.2 + r() * 0.14)); val ph = maxOf(8, round(pw * 0.09))
                    val cx = round(((i + 0.2 + r() * 0.6) / n) * W); val bottom = round(H * (0.005 + r() * 0.02))
                    val rect = RectF((cx - pw / 2.0).toFloat(), (H - bottom - ph).toFloat(), (cx - pw / 2.0 + pw).toFloat(), (H - bottom).toFloat())
                    ps.add(if (icy) Puddle(rect, argb("#d6e8ff", 0.34), argb("#ffffff", 0.5)) else Puddle(rect, argb("#96b4eb", 0.36), argb("#cddeff", 0.5)))
                    if (rainingNow && !icy) for (k in 0 until 2) {
                        val rw = round(pw * (0.25 + r() * 0.3)); val left = round(cx - pw / 2.0 + r() * (pw - rw)); val rh = maxOf(4, round(rw * 0.28))
                        val b = bottom + round(ph * 0.2)
                        rs.add(Ring(RectF(left.toFloat(), (H - b - rh).toFloat(), (left + rw).toFloat(), (H - b).toFloat()), fixed1(1.1 + r() * 0.9), -fixed1(r() * 2)))
                    }
                }
            }
            if (sq > 0) {
                val ph = pileHeight(sq / 20.0, H)
                pile = pilePath(boxW, ph, pileProfile(W, ph, seed + "pile")); pileTop = boxH - ph
                pileColor = if (slush) argb("#b9c3cf", 0.7) else argb("#f3f7ff", 0.92)
            } else pile = null
            if (hailing) for (i in 0 until 12) {
                val s = round(5 + r() * 4); val x = round(r() * W)
                val bottom = round(H * 0.01 + (sq / 20.0) * minOf(150.0, H * 0.08) * 0.4)
                val c = argb("#eef6ff", 1.0)
                hs.add(Hail(x.toFloat(), bottom.toFloat(), s, fixed2(0.9 + r() * 0.6), -fixed2(r() * 1.5),
                    RadialGradient(s / 2f, s / 2f, s * 0.7071f, intArrayOf(c, c, c and 0xFFFFFF), floatArrayOf(0f, 0.4f, 0.75f), Shader.TileMode.CLAMP)))
            }
            puddles = ps; rings = rs; hail = hs
        }

        /** Whether anything moves (else the view draws once and rests). */
        val moving: Boolean get() = falls.isNotEmpty() || flashEvery > 0 || mist || leaves.isNotEmpty() || rings.isNotEmpty() || hail.isNotEmpty()

        override fun draw(c: Canvas, t: Double) {
            val a = fade
            if (frost) drawFrost(c, a)
            if (mist) drawMist(c, t, a)
            for (f in falls) {
                val p = f.d
                val prog = loop(t, f.delay, f.dur)
                c.save()
                var sc = 1f
                c.translate(p.x + f.dx * prog, -p.len - 8 + f.fall * prog)
                if (f.land && prog > 0.86f) sc = 1f - 0.85f * (prog - 0.86f) / 0.14f
                if (p.kind == "snow" && p.sway > 0) {
                    val sp = loop(t, p.delay, p.swayDur * 2) * 2
                    val e = if (sp < 1) ease(sp) else ease(2 - sp)
                    c.translate(-p.sway + 2 * p.sway * e, 0f)
                }
                if (sc != 1f) c.scale(sc, sc, p.s / 2f, p.len / 2f)
                fill.shader = f.shader; fill.alpha = Math.round(a * 255)
                if (p.kind == "rain") { c.rotate(-slant, p.s / 2f, p.len / 2f); c.drawRect(0f, 0f, p.s.toFloat(), p.len.toFloat(), fill) }
                else c.drawCircle(p.s / 2f, p.s / 2f, p.s / 2f, fill)
                c.restore()
            }
            fill.shader = null
            if (flashEvery > 0) {
                val op = flashAt(loop(t, 0.0, flashEvery))
                if (op > 0f) {
                    val sh = flashShader ?: RadialGradient(width / 2f, height * 0.1f, maxOf(1f, width * 0.7071f), intArrayOf(Color.WHITE, Color.argb(64, 255, 255, 255)),
                        floatArrayOf(0f, 0.7f), Shader.TileMode.CLAMP).apply { setLocalMatrix(Matrix().apply { setScale(1f, (height * 1.2728f) / maxOf(1f, width * 0.7071f), width / 2f, height * 0.1f) }) }.also { flashShader = it }
                    fill.shader = sh; fill.alpha = Math.round(op * a * 255)
                    c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill); fill.shader = null
                }
            }
            for (l in leaves) {
                val b = l.b; val prog = loop(t, b.delay, b.dur)
                val h = if (blowKind == "snow") b.s.toFloat() else Math.round(b.s * 0.6f).toFloat()
                c.save()
                c.translate(b.x0 + b.w * prog, b.y + b.dy * prog)
                c.rotate(b.spin * prog, b.s / 2f, h / 2f)
                if (blowKind != "snow") {
                    val fp = loop(t, 0.0, l.flutter); val e = if (fp < 0.5f) ease(fp * 2) else 1 - ease((fp - 0.5f) * 2)
                    c.rotate(-30f + 60f * e, b.s / 2f, h / 2f); c.scale(1f - 0.45f * e, 1f, b.s / 2f, h / 2f)
                }
                fill.color = l.color; fill.alpha = Math.round(0.85f * a * 255)
                c.drawPath(l.shape, fill)
                c.restore()
            }
            for (p in puddles) {
                fill.color = p.fill; fill.alpha = Math.round(Color.alpha(p.fill) * a); c.drawOval(p.rect, fill)
                line.color = p.rim; line.alpha = Math.round(Color.alpha(p.rim) * a); line.strokeWidth = 2f
                c.drawArc(p.rect, 180f, 180f, false, line)
            }
            for (r in rings) {
                val x = easeOut(loop(t, r.delay, r.dur)); val sc = 0.15f + 0.85f * x
                // the ring's own colour is 55 % opaque, and the ripple fades it from 70 % to nothing
                line.color = argb("#d2e1ff", 1.0); line.alpha = Math.round(0.55f * 0.7f * (1 - x) * a * 255).coerceIn(0, 255); line.strokeWidth = 1.5f
                c.save(); c.scale(sc, sc, r.rect.centerX(), r.rect.centerY()); c.drawOval(r.rect, line); c.restore()
            }
            pile?.let { path ->
                fill.color = pileColor; fill.alpha = Math.round(Color.alpha(pileColor) * a)
                c.save(); c.translate(0f, pileTop); c.drawPath(path, fill); c.restore()
            }
            for (hb in hail) {
                val (y, op) = hopAt(loop(t, hb.delay, hb.dur))
                if (op <= 0f) continue
                c.save(); c.translate(hb.x, boxH - hb.bottom - hb.s + y)
                fill.shader = hb.shader; fill.alpha = Math.round(op * a * 255)
                c.drawCircle(hb.s / 2f, hb.s / 2f, hb.s / 2f, fill); c.restore()
            }
            fill.shader = null
        }

        private var mistShader: Shader? = null

        private fun drawMist(c: Canvas, t: Double, a: Float) {
            val bw = boxW * 1.6f; val bh = Math.round(boxH * 0.24f).toFloat()
            // one soft band, the same for all three: a radial gradient squeezed to the band's shape (made once)
            val sh = mistShader ?: RadialGradient(bw / 2f, bh / 2f, bw / 2f * 1.4142f,
                intArrayOf(Color.argb(41, 230, 236, 245), Color.argb(15, 230, 236, 245), Color.argb(0, 230, 236, 245)), floatArrayOf(0f, 0.45f, 0.7f), Shader.TileMode.CLAMP)
                .apply { setLocalMatrix(Matrix().apply { setScale(1f, bh / bw, bw / 2f, bh / 2f) }) }.also { mistShader = it }
            fill.shader = sh; fill.alpha = Math.round(a * 255)
            listOf(0.18f, 0.48f, 0.78f).forEachIndexed { i, y ->
                val top = Math.round(y * boxH - boxH * 0.12f).toFloat()
                // gp-drift: -25 % to +5 % of the band's width, eased, there and back (alternate), 70, 95 and 120 s, started 0, 20 and 40 s ago
                val prog = loop(t, -(i * 20.0), (70.0 + i * 25) * 2) * 2
                val e = if (prog < 1) ease(prog) else ease(2 - prog)
                c.save(); c.translate(bw * (-0.25f + 0.30f * e), top); c.drawRect(0f, 0f, bw, bh, fill); c.restore()
            }
            fill.shader = null
        }

        private var frostShaders: List<Pair<Shader, RectF>> = emptyList()
        private var frostSize = 0L

        /** Pale ice in the corners and an inset glow along the edges (fun.js drawFrost), still: its shaders are made once per size. */
        private fun drawFrost(c: Canvas, a: Float) {
            val w = width.toFloat(); val h = height.toFloat()
            if (frostSize != (width.toLong() shl 32 or height.toLong())) {
                frostSize = width.toLong() shl 32 or height.toLong()
                val diag = Math.hypot(w.toDouble(), h.toDouble()).toFloat()
                // each corner's glow fills only the square its circle reaches, not the whole box: four full-screen gradients on every
                // frame of falling rain would be a lot of pixels for the mirror's GPU
                val corners = listOf(Triple(0f, 0f, 0.42f) to 0.22f, Triple(w, 0f, 0.36f) to 0.18f, Triple(0f, h, 0.36f) to 0.20f, Triple(w, h, 0.42f) to 0.24f).map { (k, pct) ->
                    val r = maxOf(1f, diag * pct)
                    RadialGradient(k.first, k.second, r, Color.argb(Math.round(k.third * 255), 225, 238, 255), Color.argb(0, 225, 238, 255), Shader.TileMode.CLAMP) to
                        RectF(maxOf(0f, k.first - r), maxOf(0f, k.second - r), minOf(w, k.first + r), minOf(h, k.second + r))
                }
                val blur = maxOf(1f, minOf(w, h) * 0.06f); val edge = Color.argb(97, 215, 232, 255); val none = Color.argb(0, 215, 232, 255)
                frostShaders = corners + listOf(
                    LinearGradient(0f, 0f, 0f, blur, edge, none, Shader.TileMode.CLAMP) to RectF(0f, 0f, w, blur),
                    LinearGradient(0f, h, 0f, h - blur, edge, none, Shader.TileMode.CLAMP) to RectF(0f, h - blur, w, h),
                    LinearGradient(0f, 0f, blur, 0f, edge, none, Shader.TileMode.CLAMP) to RectF(0f, 0f, blur, h),
                    LinearGradient(w, 0f, w - blur, 0f, edge, none, Shader.TileMode.CLAMP) to RectF(w - blur, 0f, w, h))
            }
            fill.alpha = Math.round(a * 255)
            for ((sh, r) in frostShaders) { fill.shader = sh; c.drawRect(r, fill) }
            fill.shader = null
        }
    }

    /**
     * weather_particles drawn natively (fun.js weatherParticles): `effect: auto` follows the bound weather entity (its condition picks
     * the effect, its wind slants the rain and blows leaves, its temperature freezes puddles and brings frost); the ground grows and
     * melts with time (kept across restarts, like the player's browser storage) unless a snow depth sensor is bound. In wind, the pane's
     * other widgets sway (option sway). Capped at the player's mirror count (FX_MAX_MIRROR).
     */
    /** A widget that rocks in the wind: not the weather itself, and nothing a browser or video surface draws (those can't turn). */
    private fun swayable(n: PaneView.Native): Boolean =
        n !is PaneIsland.Island && n.spec.str("type") !in setOf("weather_particles", "ha_dashboard", "ha_card", "camera")

    class Weather(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, WeatherView(ctx, host), host) {
        private val v = view as WeatherView
        private val prefs = com.nimrod.mirrorkiosk.Kiosk.prefs(ctx)
        private val key = "gp-ground:" + host.paneId + ":" + id
        private val seed = "fx" + host.paneId + id
        private var shownKey: String? = null
        private var lastStep = 0L
        private var band = 0
        private var swayStart = 0L

        private fun load(): Triple<Double, Double, Long>? = try {
            val t = prefs.getString(key, null)?.split(',') ?: emptyList()
            if (t.size == 3) Triple(t[0].toDouble(), t[1].toDouble(), t[2].toLong()) else null
        } catch (e: Exception) { null }
        private fun save(snow: Double, water: Double, at: Long) = try { prefs.edit().putString(key, "$snow,$water,$at").apply() } catch (e: Exception) { }

        override fun render(now: Long, zone: String?) {
            val o = opts
            val entity = host.entityOf(id, "weather"); val depthId = host.entityOf(id, "snow_depth")
            val s = entity?.let { host.io.state(it) }
            val stateText = s?.get("state") as? String
            val cond = stateText?.takeIf { it != "unavailable" && it != "unknown" }
            val attrs = s?.get("attributes").obj().takeIf { s != null }
            val depth = depthId?.let { depthLevel(host.io.state(it)) }
            val since = (s?.get("last_changed") as? Double)?.let { (it * 1000).toLong() }
            // what it shows changes with the weather, or once a minute (the ground grows and melts with time)
            val k = listOf(cond, attrs?.get("temperature"), attrs?.get("wind_speed"), attrs?.get("humidity"), depth, now / 60_000).joinToString("|")
            if (k == shownKey) return
            shownKey = k
            show(o, fxEffect(o, cond), attrs, cond, since, depth, now)
        }

        private fun show(o: Map<String, Any?>, effect: String?, attrs: Map<String, Any?>?, cond: String?, since: Long?, depth: Double?, now: Long) {
            val W = v.width.toDouble().takeIf { it > 0 } ?: spec.num("w")?.takeIf { it > 0 } ?: 1080.0
            val H = spec.num("h")?.takeIf { it > 0 } ?: 1920.0
            v.boxW = W.toFloat(); v.boxH = H.toFloat()
            v.fade = ((o.num("opacity") ?: 80.0) / 100).toFloat()
            val auto = (o.str("effect") ?: "auto") == "auto"; val fx = FX[effect] ?: FxSpec()
            val tempC = if (auto) fxTempC(attrs) else null
            band = if (auto) (if (effect == "wind") maxOf(1, fxWindBand(fxWindMph(attrs))) else fxWindBand(fxWindMph(attrs))) else fx.wind
            var snow = 0.0; var water = 0.0
            if (o["ground"] != false) {
                if (auto && cond == null) {
                    load()?.let { snow = it.first; water = it.second }          // nothing bound, or unavailable: keep what lies there
                } else if (auto) {
                    val was = load()
                    val g = if (was != null && now - was.third < 6 * 3_600_000L) groundStep(was.first, was.second, cond, tempC, (now - was.third) / 60_000.0)
                        else groundStep(0.0, 0.0, cond, tempC, if (since == null) 0.0 else minOf(600.0, (now - since) / 60_000.0))
                    save(g.first, g.second, now)
                    snow = g.first; water = g.second
                } else { snow = if (fx.snow) 0.5 else 0.0; water = if (fx.rain) 0.5 else 0.0 }
                if (depth != null) snow = depth
            }
            val slant = fxSlant(o, attrs)
            val pile = if (o["ground"] != false) pileHeight(Math.round(snow * 10) / 10.0, H) else 0
            val color = (o["color"] as? String)?.takeIf { Regex("^#[0-9a-fA-F]{6}$").matches(it) }
            v.setFall(fxLayout(o, effect, W, H, slant, seed + effect, FX_MAX_MIRROR), color, slant, pile, if (pile > 0) pileProfile(W, pile, seed + "pile") else null)
            v.setFlash(if (fx.flash && o["lightning"] != false) 9 + rng("flash$id")() * 7 else 0.0)
            v.setMist(fx.mist)
            v.setFrost(o["frost"] != false && tempC != null && tempC <= 0 && jsNumber((attrs ?: emptyMap())["humidity"]) >= 60)
            val month = java.util.Calendar.getInstance().apply { timeInMillis = com.nimrod.mirrorkiosk.ClockFix.now() }.get(java.util.Calendar.MONTH)   // Home Assistant's time when Android's is wrong (#62)
            val kind = fxBlowing(o, fxSeason(month, o.str("hemisphere")), snow > 0.1 || fx.snow)
            v.setBlow(kind, if (kind != null && band > 0) blowLayout(kind, band, W, H, seed + kind) else emptyList())
            val sq = Math.round(snow * 10).toInt() * 2; val wq = if (snow >= 0.15) 0 else Math.round(water * 20).toInt()
            v.setGround(sq, wq, tempC != null && tempC <= 0, effect == "sleet", fx.rain, effect == "hail", seed)
            v.animating = v.moving || (band > 0 && o["sway"] != false)
            v.invalidate()
            swayOthers()
        }

        /** In wind, the pane's other widgets rock gently from their bottom middle (fun.js gp-gust; off with sway: false). */
        private fun swayOthers() {
            val on = band > 0 && opts["sway"] != false
            val others = host.widgetViews { swayable(it) }
            if (!on) { others.forEach { it.rotation = 0f; it.translationX = 0f }; swayStart = 0L; return }
            if (swayStart == 0L) { swayStart = SystemClock.uptimeMillis(); v.post(swayFrame) }
        }

        private val swayFrame = object : Runnable {
            override fun run() {
                val sw = SWAY.getOrNull(band)
                if (swayStart == 0L || sw == null || opts["sway"] == false) return
                val moving = !host.isStill && host.isShown                     // a hidden kept pane used to keep swaying, 20 times a second
                if (moving) {
                    val t = (SystemClock.uptimeMillis() - swayStart) / 1000.0
                    host.widgetViews { swayable(it) }.forEachIndexed { i, w ->
                        val delay = when (i % 3) { 0 -> 1.7; 1 -> 3.1; else -> 0.0 }      // nth-child(3n+1) and (3n+2), counted from 1
                        val (rot, sh) = gust(loop(t, -delay, sw.third.toDouble()))
                        w.pivotX = w.width / 2f; w.pivotY = w.height.toFloat()
                        w.rotation = rot * sw.first; w.translationX = sh * sw.second
                    }
                }
                v.postDelayed(this, if (moving) 50L else 1000L)      // still or hidden: nothing moves, look again now and then
            }
        }

        override fun destroy() {
            swayStart = 0L
            v.removeCallbacks(swayFrame)
            host.widgetViews { swayable(it) }.forEach { it.rotation = 0f; it.translationX = 0f }
        }
    }
}
