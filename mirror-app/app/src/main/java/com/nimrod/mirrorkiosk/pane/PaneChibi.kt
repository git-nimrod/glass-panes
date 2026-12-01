package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import dev.glassworks.engine.vitro.ui.MdiIcons

/**
 * The weather widget's chibi icons (fun.js chibiSvg), drawn natively. The player's SVG for each condition is copied into
 * assets/chibi.json (a parity test checks the copy); the few SVG pieces they use (path, circle, ellipse, line and a
 * little text, with fill, stroke, round line caps and opacity) are drawn here on a 48 x 48 box.
 */
object PaneChibi {
    private class Shape(val tag: String, val a: Map<String, String>, val text: String)

    private val cache = HashMap<String, List<Shape>>()
    private var icons: Map<String, Any?>? = null

    private fun parse(svg: String): List<Shape> {
        val out = ArrayList<Shape>()
        val el = Regex("<(path|circle|ellipse|line|text)\\b([^>]*?)(/>|>([^<]*)</text>)")
        val at = Regex("([\\w-]+)=\"([^\"]*)\"")
        for (m in el.findAll(svg)) out.add(Shape(m.groupValues[1], at.findAll(m.groupValues[2]).associate { it.groupValues[1] to it.groupValues[2] }, m.groupValues[4]))
        return out
    }

    /** The drawing for a Home Assistant weather condition (any other condition: the plain cloud, like the player). */
    fun shapesFor(ctx: Context, cond: String?): List<Any> {
        val all = icons ?: try {
            Json.parse(ctx.assets.open("chibi.json").use { it.readBytes().toString(Charsets.UTF_8) }).obj()["icons"].obj()
        } catch (e: Exception) { emptyMap() }.also { icons = it }
        val svg = (all[cond ?: ""] ?: all["other"]) as? String ?: return emptyList()
        return cache.getOrPut(svg) { parse(svg) }
    }

    class IconView(ctx: Context) : View(ctx) {
        var shapes: List<Any> = emptyList()
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private fun f(v: String?) = v?.toFloatOrNull() ?: 0f
        override fun onDraw(c: Canvas) {
            c.save(); c.scale(width / 48f, height / 48f)
            for (any in shapes) {
                val s = any as Shape; val a = s.a
                val op = a["opacity"]?.toFloatOrNull() ?: 1f
                fun paintFill(): Boolean {
                    val fill = a["fill"] ?: "#000000"
                    if (fill == "none") return false
                    p.style = Paint.Style.FILL; p.color = PaneLook.parse(fill) ?: return false; p.alpha = Math.round(op * 255); return true
                }
                fun paintStroke(): Boolean {
                    val st = a["stroke"] ?: return false
                    p.style = Paint.Style.STROKE; p.color = PaneLook.parse(st) ?: return false; p.alpha = Math.round(op * 255)
                    p.strokeWidth = a["stroke-width"]?.toFloatOrNull() ?: 1f
                    p.strokeCap = if (a["stroke-linecap"] == "round") Paint.Cap.ROUND else Paint.Cap.BUTT
                    p.strokeJoin = Paint.Join.MITER
                    return true
                }
                when (s.tag) {
                    "path" -> {
                        val path: Path = MdiIcons.parseSvgPath(a["d"] ?: "", Path.FillType.WINDING)
                        if (paintFill()) c.drawPath(path, p)
                        if (paintStroke()) c.drawPath(path, p)
                    }
                    "circle" -> { if (paintFill()) c.drawCircle(f(a["cx"]), f(a["cy"]), f(a["r"]), p); if (paintStroke()) c.drawCircle(f(a["cx"]), f(a["cy"]), f(a["r"]), p) }
                    "ellipse" -> {
                        val r = RectF(f(a["cx"]) - f(a["rx"]), f(a["cy"]) - f(a["ry"]), f(a["cx"]) + f(a["rx"]), f(a["cy"]) + f(a["ry"]))
                        if (paintFill()) c.drawOval(r, p); if (paintStroke()) c.drawOval(r, p)
                    }
                    "line" -> if (paintStroke()) c.drawLine(f(a["x1"]), f(a["y1"]), f(a["x2"]), f(a["y2"]), p)
                    "text" -> if (paintFill()) {
                        p.textSize = a["font-size"]?.toFloatOrNull() ?: 16f
                        p.typeface = Typeface.create(Typeface.SANS_SERIF, if ((a["font-weight"]?.toIntOrNull() ?: 400) >= 600) Typeface.BOLD else Typeface.NORMAL)
                        c.drawText(s.text, f(a["x"]), f(a["y"]), p)
                    }
                }
            }
            c.restore()
        }
    }
}
