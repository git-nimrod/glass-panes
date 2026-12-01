package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View

/**
 * fun.js's ascii_art drawn natively: text art (a library piece, your own, the time in big '#' digits, or an ASCII weather picture) in
 * JetBrains Mono, as a green or amber terminal with a soft glow, optional scanlines and a blinking cursor. The words and sizes come from
 * the player's own rules (ported below, checked against the player in pane/fun.cases.json); the library is the player's, copied into
 * assets/ascii-art.json (the same test checks the copy).
 */
object PaneAscii {
    private val DIGITS = mapOf(
        '0' to listOf("###", "# #", "# #", "# #", "###"), '1' to listOf(" # ", "## ", " # ", " # ", "###"), '2' to listOf("###", "  #", "###", "#  ", "###"),
        '3' to listOf("###", "  #", " ##", "  #", "###"), '4' to listOf("# #", "# #", "###", "  #", "  #"), '5' to listOf("###", "#  ", "###", "  #", "###"),
        '6' to listOf("###", "#  ", "###", "# #", "###"), '7' to listOf("###", "  #", " # ", " # ", " # "), '8' to listOf("###", "# #", "###", "# #", "###"),
        '9' to listOf("###", "# #", "###", "  #", "###"), ':' to listOf(" ", "#", " ", "#", " "), ' ' to listOf(" ", " ", " ", " ", " "),
    )

    /** Big ASCII digits for a time such as "9:05": five lines of '#' blocks, one space between characters. */
    fun bigDigits(text: String): List<String> {
        val rows = Array(5) { StringBuilder() }
        text.forEachIndexed { i, c -> val g = DIGITS[c] ?: DIGITS.getValue(' '); g.forEachIndexed { k, r -> rows[k].append(if (i > 0) " " else "").append(r) } }
        return rows.map { it.toString() }
    }

    private val WX = mapOf(
        "sun" to listOf("   \\ | /", " -- ( ) --", "   / | \\"),
        "cloud" to listOf("    .--.", " .-(    ).", "(___.__)__)"),
        "partly" to listOf("  \\ /  .--.", " -( )-(    ).", "  / (___.__)"),
        "rain" to listOf("    .--.", " .-(    ).", "(___.__)__)", "  ' ' ' '", " ' ' ' '"),
        "snow" to listOf("    .--.", " .-(    ).", "(___.__)__)", "  *  *  *", "   *  *"),
        "storm" to listOf("    .--.", " .-(    ).", "(___.__)__)", "    /_  /_", "     /   /"),
        "fog" to listOf(" _ - _ - _ -", "  _ - _ - _", " _ - _ - _ -"),
        "night" to listOf("    _..", "   /  .'", "  |  (", "   \\  '._", "    `-..-'"),
        "wind" to listOf("  ~~~~~~>", " ~~~~~>", "   ~~~~~~~>"),
    )
    private val WX_OF = mapOf(
        "sunny" to "sun", "clear-night" to "night", "cloudy" to "cloud", "partlycloudy" to "partly", "rainy" to "rain", "pouring" to "rain", "snowy" to "snow",
        "snowy-rainy" to "snow", "hail" to "snow", "lightning" to "storm", "lightning-rainy" to "storm", "fog" to "fog", "windy" to "wind", "windy-variant" to "wind",
        "exceptional" to "storm",
    )
    private val WX_WORDS = mapOf("partlycloudy" to "partly cloudy", "clear-night" to "clear", "snowy-rainy" to "sleet", "lightning-rainy" to "thunderstorms", "windy-variant" to "windy")

    /** JavaScript's Number(v) for a state or an attribute (NaN when it is not a number). */
    private fun jsNumber(v: Any?): Double = when (v) {
        is Double -> v
        is Boolean -> if (v) 1.0 else 0.0
        is String -> v.trim().let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() ?: Double.NaN }
        else -> Double.NaN
    }

    /** The ASCII weather picture for a condition, with the temperature line under it. */
    fun asciiWeather(condition: String?, temp: Any?, unit: String?): List<String> {
        val art = WX.getValue(WX_OF[condition] ?: "cloud")
        val n = jsNumber(temp)
        val t = if (temp == null || temp == "" || n.isNaN()) "--" else PaneFormat.jsRound(n).toString()
        val words = WX_WORDS[condition] ?: (condition ?: "").replace('-', ' ')
        return art + listOf("", "  " + t + (unit?.takeIf { it.isNotEmpty() } ?: "°") + "  " + words)
    }

    /** The lines to draw: your own text, or a library piece (unknown names fall back to the first one). */
    fun asciiLines(o: Map<String, Any?>, library: Map<String, Any?>): List<String> {
        val art = o.str("art")
        val text = o["text"]
        if (art == "custom" || (art.isNullOrEmpty() && text != null && text != "" && text != false)) {
            val lines = (text as? String ?: "").replace("\t", "    ").replace("\r", "").split("\n").toMutableList()
            while (lines.isNotEmpty() && lines.last().trim().isEmpty()) lines.removeAt(lines.size - 1)
            return lines.take(60).map { if (it.length > 160) it.substring(0, 160) else it }
        }
        return (library[art ?: ""] ?: library["coffee"]).list().map { it as String }
    }

    /** The font size (px) that fits `lines` in a w x h box: monospace characters are about 0.6 em wide, lines 1.15 em apart. */
    fun asciiFit(lines: List<String>, w: Double, h: Double): Int {
        val cols = maxOf(1, lines.maxOfOrNull { it.length } ?: 0); val rows = maxOf(1, lines.size)
        return maxOf(6, Math.floor(minOf(w / (cols * 0.61), h / (rows * 1.15))).toInt())
    }

    private val TERMINAL = mapOf("green" to "#3dff7a", "amber" to "#ffb000")

    /** Draws the lines like the player's <pre>: a block centred in the box (or at its left or right), lines 1.15 em apart, each line
     *  placed in the block by the widget's text alignment, a glow in a terminal look, and a blinking "_" after the last character. */
    class ArtView(ctx: Context, private val host: PaneView) : View(ctx) {
        var lines: List<String> = emptyList()
        var size = 24f
        var align: String? = null
        var ink: Int? = null
        var color = 0xFFFFFFFF.toInt()
        var cursor = false
        var scanlines = false
        var typeface: Typeface = Typeface.MONOSPACE
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val lineShade: Paint by lazy {
            // repeating-linear-gradient: 2 px clear, then to 35% black at 3 px and back to clear at 4 px (pixel centres: 0, 0, 17.5%, 17.5%)
            val b = Bitmap.createBitmap(1, 4, Bitmap.Config.ARGB_8888)
            b.setPixel(0, 2, 0x2D000000); b.setPixel(0, 3, 0x2D000000)
            Paint().apply { shader = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
        }
        private var blink = 0.0
        private var last = -1L

        override fun onDraw(c: Canvas) {
            paint.typeface = typeface; paint.textSize = size
            val col = ink ?: color
            paint.color = col
            if (ink != null) {
                // text-shadow: 0 0 .35em <ink>88. CSS blurs with a sigma of half the radius; Skia takes a radius it turns into a sigma
                val sigma = size * 0.35f / 2f
                paint.setShadowLayer(maxOf(0.1f, (sigma - 0.5f) / 0.57735f), 0f, 0f, (col and 0x00FFFFFF) or 0x88000000.toInt())
            } else paint.clearShadowLayer()
            val fm = paint.fontMetrics
            val box = size * 1.15f
            val widths = lines.map { paint.measureText(it) }
            val curW = if (cursor) paint.measureText("_") else 0f
            val lastW = (widths.lastOrNull() ?: 0f) + curW
            val blockW = maxOf(widths.maxOrNull() ?: 0f, lastW)
            val blockH = maxOf(1, lines.size) * box
            val left = when (align) { "left" -> 0f; "right" -> width - blockW; else -> (width - blockW) / 2f }
            val top = (height - blockH) / 2f
            val base = PaneLook.halfLeading(box, -fm.ascent, fm.descent) - fm.ascent
            fun lineX(w: Float) = left + when (align) { "center" -> (blockW - w) / 2f; "right" -> blockW - w; else -> 0f }
            lines.forEachIndexed { i, l -> c.drawText(l, lineX(if (i == lines.size - 1) lastW else widths[i]), top + i * box + base, paint) }
            if (cursor) {
                val moving = !host.isStill
                if (moving) { val now = SystemClock.uptimeMillis(); if (last >= 0) blink += (now - last) / 1000.0; last = now } else last = -1L
                val phase = blink % 1.1
                if (phase < 0.55) {                       // gp-blink 1.1 s: shown for the first half, hidden for the second
                    val i = maxOf(0, lines.size - 1)
                    c.drawText("_", lineX(lastW) + (widths.lastOrNull() ?: 0f), top + i * box + base, paint)
                }
                if (moving) postInvalidateDelayed(Math.max(16L, ((if (phase < 0.55) 0.55 - phase else 1.1 - phase) * 1000).toLong() + 1))
            }
            if (scanlines && ink != null) c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), lineShade)
        }
    }

    class AsciiArt(spec: Map<String, Any?>, private val ctx: Context, host: PaneView) : PaneWidgets.Base(spec, ArtView(ctx, host), host) {
        private val v = view as ArtView
        private val library: Map<String, Any?> by lazy {
            try { Json.parse(ctx.assets.open("ascii-art.json").use { it.readBytes().toString(Charsets.UTF_8) }).obj()["art"].obj() } catch (e: Exception) { emptyMap() }
        }

        override fun render(now: Long, zone: String?) {
            val o = opts
            val lines: List<String> = when (o.str("show") ?: "art") {
                "clock" -> {
                    val p = PaneText.parts(now, zone)
                    val h = if (o.str("format") == "24h") p.h.toString().padStart(2, '0') else (p.h % 12).let { if (it == 0) 12 else it }.toString()
                    bigDigits(h + ":" + p.mi.toString().padStart(2, '0'))
                }
                "weather" -> {
                    val e = host.entityOf(id, "weather")
                    if (e == null) asciiWeather("sunny", null, null)
                    else if (!host.io.hasState(e)) emptyList()
                    else host.io.state(e).let { s -> val a = s?.get("attributes").obj(); asciiWeather(s?.get("state") as? String, a["temperature"], a.str("temperature_unit")) }
                }
                else -> asciiLines(o, library)
            }
            val ink = TERMINAL[o.str("look") ?: "green"]?.let { PaneLook.parse(it) }
            val cursor = o.bool("cursor")
            val size = if (o["fit"] == false) (style.num("size") ?: 24.0).toFloat()
                else asciiFit(if (cursor) lines + "_" else lines, width.toDouble().takeIf { it > 0 } ?: 400.0, spec.num("h")?.takeIf { it > 0 } ?: 300.0).toFloat()
            val face = host.typefaceFor(MONO).first
            redrawIf(listOf(lines, size, ink, fg, align, cursor, System.identityHashCode(face)).toString()) {
                v.lines = lines; v.size = size; v.ink = ink; v.color = fg; v.align = align; v.cursor = cursor
                v.scanlines = o.bool("scanlines"); v.typeface = face
                v.invalidate()
            }
        }
    }

    /** The font the player's <pre> asks for (JetBrains Mono 400), whatever the widget's own font. */
    val MONO: Map<String, Any?> = mapOf("font" to "jetbrains-mono", "weight" to 400.0)
}
