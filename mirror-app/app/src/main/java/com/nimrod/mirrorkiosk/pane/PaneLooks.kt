package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.MdiIcons

/**
 * The value widget's tile and chip looks (widgets.js entityValue with util.js tileCss) and the entity's own icon ("auto", icons.js
 * chosenIcon) for the value and icon widgets, drawn natively.
 */
object PaneLooks {
    private val NAME = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")

    /** icons.js cleanIconName: "mdi:thermometer" or "thermometer" -> "thermometer"; anything else -> "". */
    fun cleanIconName(v: Any?): String {
        val s = (v as? String)?.trim()?.removePrefix("mdi:") ?: return ""
        return if (s.length <= 64 && NAME.matches(s)) s else ""
    }

    /** icons.js chosenIcon: the widget's own icon, or "auto" for the entity's own (its icon attribute). */
    fun chosenIcon(option: String?, st: Map<String, Any?>?): String =
        if (option == "auto") cleanIconName(st?.get("attributes").obj()["icon"]) else cleanIconName(option)

    /** An icon's path at 24 x 24, or null when there is none (the player then draws nothing; Android's catalog has every MDI icon). */
    fun path(name: String): Path? = if (name.isEmpty()) null else MdiIcons.pathDataOrNull(name)?.let { MdiIcons.parseSvgPath(it, Path.FillType.WINDING) }

    /** An icon [size] px square in [color], centred in its box. */
    class Glyph(ctx: Context, private val path: Path, private val size: Float, color: Int) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        override fun onDraw(c: Canvas) {
            val q = Path(path); q.transform(Matrix().apply { setScale(size / 24f, size / 24f); postTranslate((width - size) / 2f, (height - size) / 2f) })
            c.drawPath(q, p)
        }
    }

    private fun withAlpha(color: Int, a: Float) = (color and 0x00FFFFFF) or (Math.round(((color ushr 24) and 0xFF) * a) shl 24)

    /** entity_value with look tile or chip. */
    class Tile(spec: Map<String, Any?>, private val ctx: Context, host: PaneView) : PaneWidgets.Base(spec, FrameLayout(ctx), host) {
        private val root = view as FrameLayout

        override fun render(now: Long, zone: String?) {
            val o = opts
            val chip = o.str("look") == "chip"
            val entity = host.entityOf(id, "entity")
            if (entity == null) { redrawIf("none") { root.removeAllViews() }; return }
            if (!host.io.hasState(entity)) return
            val s = host.io.state(entity)
            val a = s?.get("attributes").obj()
            var v = "-"; var unit = ""
            val state = s?.get("state")?.let { jsString(it) }
            if (state != null && state !in setOf("unknown", "unavailable", "")) {
                val raw = o.str("attribute")?.let { a[it] } ?: if (o.str("attribute") != null) null else s["state"]
                val shown = host.format.describe(raw, PaneFormat.Options(entity.substringBefore('.'), if (o.str("attribute") != null) null else a.str("device_class"),
                    o.str("format"), o.num("decimals")?.toInt(), o["thousands_separator"] as? Boolean, o.bool("raw_state"), o.str("duration_unit"), zone), now)
                v = PaneFormat.cssText(shown.text)
                unit = if (!shown.n.isNaN()) (o.str("unit") ?: if (o.str("attribute") != null) "" else (a.str("unit_of_measurement") ?: "")) else (o.str("unit") ?: "")
            }
            // a style rule's icon wins, then the widget's own, else the entity's own
            val icon = if (o["show_icon"] != false) (style.str("icon")?.let { cleanIconName(it) }?.takeIf { it.isNotEmpty() } ?: chosenIcon(o.str("icon") ?: "auto", s)) else ""
            val name = PaneFormat.cssText(o.str("label") ?: a.str("friendly_name") ?: "")
            val showName = if (chip) o["show_label"] == true else o["show_label"] != false
            val value = v + (if (unit.isNotEmpty()) (if (unit.startsWith("%") || unit.startsWith("°")) "" else " ") + unit else "")
            redrawIf(listOf(value, icon, name, showName, chip, style, tokens).toString()) { draw(chip, value, icon, if (showName) name else "") }
        }

        private fun draw(chip: Boolean, value: String, icon: String, name: String) {
            root.removeAllViews()
            val S = this.S
            fun px(k: Float) = Math.round(S * k)
            val fgTheme = color("fg"); val dim = color("dim")
            // the icon takes the widget's colour (a style rule can turn it red), else the accent; the words keep the theme's colours
            val tint = if (style["color"] != null) fg else color("accent")
            val r = if (chip) 999f else maxOf(0.0, minOf(200.0, Math.floor((opts.num("radius") ?: 28.0) + 0.5))).toFloat()
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply { cornerRadius = r; setColor(withAlpha(fgTheme, 0.08f)) }
                if (chip) setPadding(px(0.6f), px(0.25f), px(0.6f), px(0.25f)) else setPadding(px(0.6f), 0, px(0.6f), 0)
                clipToOutline = true
            }
            val glyph = path(icon)
            if (glyph != null) {
                val iconSize = px(0.9f).toFloat()
                if (chip) card.addView(Glyph(ctx, glyph, iconSize, tint), LinearLayout.LayoutParams(Math.round(iconSize), Math.round(iconSize)).apply { rightMargin = px(0.3f) })
                else {
                    val badge = FrameLayout(ctx).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(withAlpha(tint, 0.2f)) } }
                    badge.addView(Glyph(ctx, glyph, iconSize, tint), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    card.addView(badge, LinearLayout.LayoutParams(px(1.7f), px(1.7f)).apply { rightMargin = px(0.55f) })
                }
            }
            if (chip) {
                val texts = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = true }
                if (name.isNotEmpty()) texts.addView(PaneWidgets.text(ctx, host, style, px(0.6f).toFloat(), dim, lh, null).apply { text = name; setSingleLine(true) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = px(0.3f) })
                texts.addView(PaneWidgets.text(ctx, host, style, S, fgTheme, lh, null).apply { text = value; setSingleLine(true) })
                card.addView(texts)
                val holder = FrameLayout(ctx)
                holder.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER_VERTICAL or when (align) { "center" -> Gravity.CENTER_HORIZONTAL; "right" -> Gravity.END; else -> Gravity.START }))
                root.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                return
            }
            val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
            if (name.isNotEmpty()) texts.addView(PaneWidgets.text(ctx, host, style, px(0.5f).toFloat(), dim, 1.2f, align).apply { text = name },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            texts.addView(PaneWidgets.text(ctx, host, style, S, fgTheme, 1.1f, align).apply { text = value },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            card.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            root.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    // ---------------------------------------------------------------- message bubbles

    /**
     * bubble.js: a manga speech bubble (a pointed tail) or thought bubble (two little circles), white (or bubble_color) with a dark
     * outline and dark upright text, as wide as its words (at most the box less .3em), placed by the widget's alignment.
     */
    class BubbleView(ctx: Context) : View(ctx) {
        var text = ""; var think = false; var tail = "left"; var fill = 0xFFFFFFFF.toInt(); var align: String? = null
        var paint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG); var lineHeight = 1.25f
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ink = 0xFF151515.toInt()
        private fun layout(S: Float): android.text.StaticLayout {
            val maxText = maxOf(1f, width - 0.3f * S - 2 * 0.85f * S - 2 * 0.11f * S)
            val natural = minOf(maxText, android.text.Layout.getDesiredWidth(text, paint))
            @Suppress("DEPRECATION")
            return android.text.StaticLayout(text, paint, Math.ceil(natural.toDouble()).toInt().coerceAtLeast(1), android.text.Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false)
        }
        override fun onMeasure(w: Int, h: Int) {
            super.onMeasure(w, h)
            if (MeasureSpec.getMode(h) != MeasureSpec.EXACTLY && text.isNotEmpty() && measuredWidth > 0) {
                val S = paint.textSize
                @Suppress("DEPRECATION")
                val l = android.text.StaticLayout(text, paint, maxOf(1, Math.round(measuredWidth - 2.02f * S)), android.text.Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false)
                setMeasuredDimension(measuredWidth, Math.round(l.lineCount * lineHeight * S + 2 * 0.4f * S + 2 * 0.11f * S + (if (think) 1.05f else 0.6f) * S))
            }
        }
        override fun onDraw(c: Canvas) {
            if (text.isEmpty()) return                                       // .gp-bubble:empty
            val S = paint.textSize; val b = 0.11f * S
            val l = layout(S)
            val tw = (0 until l.lineCount).maxOf { l.getLineWidth(it) }
            val bw = tw + 2 * 0.85f * S + 2 * b; val bh = l.lineCount * lineHeight * S + 2 * 0.4f * S + 2 * b
            val x0 = when (align) { "center" -> (width - bw) / 2; "right" -> width - bw; else -> 0f }
            val r = (if (think) 1.6f else 1.1f) * S
            val outer = android.graphics.RectF(x0 + b / 2, b / 2, x0 + bw - b / 2, bh - b / 2)
            p.style = Paint.Style.FILL; p.color = fill; c.drawRoundRect(outer, r, r, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = b; p.color = ink; c.drawRoundRect(outer, r, r, p)
            // the padding box (inside the border): the tail is placed from it
            val padL = x0 + b; val padR = x0 + bw - b; val padB = bh - b
            if (!think && tail != "none") {
                val a = 0.8f * S; val total = a + b
                val left = if (tail == "right") padR - 1.3f * S - total else padL + 1.3f * S
                val top = padB + 0.47f * S - total
                c.save(); c.translate(left + total / 2, top + total / 2)
                val t = Math.tan(Math.toRadians(12.0)).toFloat()
                c.concat(Matrix().apply { setValues(floatArrayOf(1f, t, 0f, t, 1f, 0f, 0f, 0f, 1f)); postRotate(45f) })
                p.style = Paint.Style.FILL; p.color = fill; c.drawRect(-total / 2, -total / 2, total / 2, total / 2, p)
                p.color = ink
                c.drawRect(total / 2 - b, -total / 2, total / 2, total / 2, p)          // border-right
                c.drawRect(-total / 2, total / 2 - b, total / 2, total / 2, p)          // border-bottom
                c.restore()
            }
            if (think && tail != "none") {
                fun dot(fromSide: Float, bottom: Float, size: Float) {
                    val total = size + 2 * b
                    val left = if (tail == "right") padR - fromSide - total else padL + fromSide
                    val top = padB + bottom - total
                    val rr = android.graphics.RectF(left + b / 2, top + b / 2, left + total - b / 2, top + total - b / 2)
                    p.style = Paint.Style.FILL; p.color = fill; c.drawOval(rr, p)
                    p.style = Paint.Style.STROKE; p.strokeWidth = b; p.color = ink; c.drawOval(rr, p)
                }
                dot(1.1f * S, 0.62f * S, 0.55f * S); dot(0.6f * S, 1f * S, 0.3f * S)
            }
            // the words: dark, upright, left-aligned inside
            paint.color = ink
            c.save(); c.translate(padL + 0.85f * S, b + 0.4f * S)
            val fm = paint.fontMetrics
            for (i in 0 until l.lineCount) {
                val line = text.substring(l.getLineStart(i), l.getLineEnd(i)).trimEnd()
                c.drawText(line, 0f, i * lineHeight * S + PaneLook.halfLeading(lineHeight * S, -fm.ascent, fm.descent) - fm.ascent, paint)
            }
            c.restore()
        }
    }

    class Bubble(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, BubbleView(ctx), host) {
        private val v = view as BubbleView
        override fun isEmpty() = v.text.isEmpty()
        override fun render(now: Long, zone: String?) {
            val t = PaneText.collapse(PaneText.messageLine(now, opts, host.stateText(id, "entity")))
            redrawIf(listOf(t, style).toString()) {
                v.text = t; v.think = opts.str("look") == "thought"; v.tail = opts.str("tail") ?: "left"
                v.fill = PaneLook.parse(opts.str("bubble_color")) ?: 0xFFFFFFFF.toInt(); v.align = align
                v.paint.textSize = S; v.paint.typeface = host.typefaceFor(style - "italic").first
                v.paint.letterSpacing = (style.num("letter_spacing")?.toFloat() ?: 0f) / S
                v.lineHeight = lh
                v.requestLayout(); v.invalidate()
            }
        }
    }
}
