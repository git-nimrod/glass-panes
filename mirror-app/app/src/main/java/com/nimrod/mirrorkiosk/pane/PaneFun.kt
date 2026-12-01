package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.View
import dev.glassworks.engine.vitro.ui.MdiIcons

/**
 * The decorations of fun.js, drawn natively: sparkles (twinkles and stars, optionally twinkling, new every day) and petals (falling
 * and swaying, or scattered still). The layouts are the player's own (the seeded generator `rng` and sparkleLayout / petalLayout,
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
    fun today(zone: String?): String = PaneText.parts(System.currentTimeMillis(), zone).let { "%d-%02d-%02d".format(it.y, it.mo, it.d) }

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

    /** CSS ease-in-out (cubic-bezier(.42, 0, .58, 1)), solved for y at x. */
    fun easeExact(x: Float): Float {
        val t0 = x.coerceIn(0f, 1f)
        var lo = 0f; var hi = 1f; var t = t0
        repeat(20) {
            val bx = 3 * (1 - t) * (1 - t) * t * 0.42f + 3 * (1 - t) * t * t * 0.58f + t * t * t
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
}
