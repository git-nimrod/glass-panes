package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.MdiIcons
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * The native pane's Home Assistant widgets, phase 1b: warnings (status_summary), a value (entity_value, plain look), people,
 * lights and the progress ring. Each follows the player's widgets.js and the sizes in player.css (all in px of the widget's text
 * size S, as the CSS does in em). They redraw when an entity changes (applyStyle runs then) and, for time windows, on the clock tick.
 */
object PaneWidgets {
    private const val LP_WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private const val LP_FILL = ViewGroup.LayoutParams.MATCH_PARENT

    private fun weightOf(style: Map<String, Any?>): Int =
        (style["weight"] as? Double)?.toInt() ?: (style["weight"] as? String)?.toIntOrNull() ?: 400

    /** A text line styled like a player element: [size] px, [color], the widget's font at [weight], CSS [lineHeight], [align]. */
    internal fun text(ctx: Context, host: PaneView, style: Map<String, Any?>, size: Float, color: Int, lineHeight: Float,
                      align: String?, weight: Int? = null, spacingEm: Float = 0f, upper: Boolean = false): PaneView.CssTextView {
        val tv = PaneView.CssTextView(ctx)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        tv.typeface = host.typefaceFor(if (weight != null) style + ("weight" to weight.toDouble()) else style).first
        tv.setTextColor(color)
        tv.letterSpacing = spacingEm
        tv.setAllCaps(upper)
        tv.cssLines(lineHeight)
        tv.gravity = gravityOf(align) or Gravity.TOP
        return tv
    }

    internal fun gravityOf(align: String?) = when (align) { "center" -> Gravity.CENTER_HORIZONTAL; "right" -> Gravity.END; else -> Gravity.START }

    /** CSS `vertical-align: middle` inside a line: the middle of an inline box sits half an x-height above the baseline. */
    private fun middleOffset(paint: Paint, y: Int): Float {
        val b = android.graphics.Rect()
        paint.getTextBounds("x", 0, 1, b)
        return y - b.height() / 2f
    }

    /** The player's .gp-dot: a .55em disc with a soft glow of its own colour, then .5em of space, in the middle of the line. */
    class DotSpan(private val em: Float) : ReplacementSpan() {
        companion object { fun glow(em: Float) = em * 0.55f / 2f }
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?) = Math.round(em * (0.55f + 0.5f))
        override fun draw(c: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = paint.color; setShadowLayer(glow(em), 0f, 0f, paint.color) }
            val r = em * 0.55f / 2f
            c.drawCircle(x + r, middleOffset(paint, y), r, p)
        }
    }

    /** A Material icon inline before a value (entity_value's icon): [size] px, then [gap] px, in the middle of the line. */
    class IconSpan(private val name: String, private val size: Float, private val gap: Float) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?) = Math.round(size + gap)
        override fun draw(c: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val p = android.graphics.Path(MdiIcons.pathFor(name.removePrefix("mdi:")))
            p.transform(Matrix().apply { setScale(size / 24f, size / 24f); postTranslate(x, middleOffset(paint, y) - size / 2f) })
            c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = paint.color })
        }
    }

    /** The player's .gp-unit: smaller text in the dim colour and light weight, .3em (of its own size) after the value, on the baseline. */
    class UnitSpan(private val size: Float, private val color: Int, private val face: android.graphics.Typeface) : ReplacementSpan() {
        private fun own(paint: Paint) = Paint(paint).apply { textSize = size; typeface = face; this.color = this@UnitSpan.color; letterSpacing = 0f }
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?) =
            Math.round(size * 0.3f + own(paint).measureText(text, start, end))
        override fun draw(c: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            c.drawText(text, start, end, x + size * 0.3f, y.toFloat(), own(paint))
        }
    }

    private fun SpannableStringBuilder.span(text: String, what: Any): SpannableStringBuilder {
        val start = length; append(text); setSpan(what, start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); return this
    }

    /** The widget's text size S (the player's default 32) and the base pieces every widget here needs. */
    abstract class Base(spec: Map<String, Any?>, view: View, protected val host: PaneView) : PaneView.Native(spec, view) {
        protected var style: Map<String, Any?> = emptyMap()
        protected var tokens: Map<String, String> = emptyMap()
        protected val S: Float get() = (style.num("size") ?: 32.0).toFloat()
        protected val align: String? get() = style.str("align")
        protected fun color(name: Any?) = PaneLook.color(name, tokens)
        protected val fg: Int get() = PaneLook.color(style["color"], tokens)
        protected val lh: Float get() = PaneLook.lineHeight(spec.str("type"), style)
        private var shownKey: String? = null

        /** Builds the view again only when what it shows changed ([key]). */
        protected fun redrawIf(key: String, draw: () -> Unit) { if (key != shownKey) { shownKey = key; draw() } }

        override fun applyStyle(style: Map<String, Any?>, tokens: Map<String, String>) {
            super.applyStyle(style, tokens)
            this.style = style; this.tokens = tokens
            render(com.nimrod.mirrorkiosk.ClockFix.now(), host.io.zone)
        }

        override fun tick(now: Long, zone: String?) = render(now, zone)
        abstract fun render(now: Long, zone: String?)
    }

    // ------------------------------------------------------------------------------------------------ warnings

    /** status_summary: "only tell me when something is wrong". One line per problem (warn colour), or an "All good" line. */
    class Status(spec: Map<String, Any?>, ctx: Context, host: PaneView) : Base(spec, LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }, host) {
        private val box = view as LinearLayout
        private val ctx = ctx
        private var lines: List<String>? = null

        override fun isEmpty() = box.childCount == 0

        override fun render(now: Long, zone: String?) {
            val o = opts
            val checks = PaneRules.asChecks(host.slotValue(id, "checks"))
            if (checks.isEmpty()) { redrawIf("none") { box.removeAllViews() }; return }     // nothing bound: never "All good" about nothing
            if (checks.any { !host.io.hasState(it.str("entity")!!) }) { redrawIf("loading") { box.removeAllViews() }; return }     // not known yet
            val staleDays = o.num("stale_days") ?: 30.0
            val staleMs = (staleDays * 86_400_000).let { if (it == 0.0) Double.POSITIVE_INFINITY else it }
            val p = PaneText.parts(now, zone)
            val issues = ArrayList<String>()
            for (k in checks) {
                if (!PaneRules.checkInWindow(k, p.h * 60 + p.mi)) continue
                val st = host.io.state(k.str("entity")!!)
                var why = PaneRules.checkProblem(k, st)
                val lc = (st?.get("last_changed") as? Double)?.let { (it * 1000).toLong() }
                if (why == "offline" && lc != null && now - lc > staleMs) why = null
                if (why != null) issues.add((k.str("name") ?: k.str("entity")) + " " + (k.str("text") ?: why))
            }
            val shown = if (issues.isEmpty()) (if (o.bool("hide_when_ok")) emptyList() else listOf("\u0000" + (o.str("ok_text") ?: "All good")))
                        else issues.take((o.num("max_items") ?: 6.0).toInt().let { if (it == 0) 6 else it })
            redrawIf(shown.joinToString("\n") + "|" + style.hashCode()) {
                box.removeAllViews()
                for (line in shown) {
                    val ok = line.startsWith("\u0000")
                    val tv = text(ctx, host, style, S, if (ok) fg else color("warn"), if (ok) lh else 1.35f, align)
                    tv.setLayerType(View.LAYER_TYPE_SOFTWARE, null)          // the dot's glow is a shadow, which needs software drawing
                    tv.text = SpannableStringBuilder().span(" ", DotSpan(S)).append(line.removePrefix("\u0000"))
                    // the dot is the first thing on the line: without room its glow was cut off at the left edge. A TextView also cuts at its
                    // padding, except for the reach of its own shadow, so it gets one that can't be seen.
                    val room = PaneGlow.room(DotSpan.glow(S))
                    tv.glowRoom = room
                    tv.setShadowLayer(room.toFloat(), 0f, 0f, 0)
                    PaneGlow.open(box)
                    box.addView(tv, PaneGlow.around(LinearLayout.LayoutParams(LP_FILL, LP_WRAP), room))
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ a value

    /** entity_value, plain look: [icon] value unit, and the name below in small capitals. */
    class Value(spec: Map<String, Any?>, ctx: Context, host: PaneView) : Base(spec, LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }, host) {
        private val box = view as LinearLayout
        private val ctx = ctx

        override fun render(now: Long, zone: String?) {
            val o = opts
            val entity = host.entityOf(id, "entity")
            if (entity == null) { redrawIf("none") { box.removeAllViews() }; return }
            if (entity.startsWith("camera.") || entity.startsWith("image.")) { host.onUnsupported("$id: a picture entity"); return }
            if (!host.io.hasState(entity)) return
            val s = host.io.state(entity)
            val a = s?.get("attributes").obj()
            var v = "-"; var unit = ""
            val state = s?.get("state")?.let { jsString(it) }
            if (state != null && state !in setOf("unknown", "unavailable", "")) {
                val raw = o.str("attribute")?.let { a[it] } ?: if (o.str("attribute") != null) null else s["state"]
                val shown = host.format.describe(raw, PaneFormat.Options(entity.substringBefore('.'), if (o.str("attribute") != null) null else a.str("device_class"),
                    o.str("format"), o.num("decimals")?.toInt(), o["thousands_separator"] as? Boolean, o.bool("raw_state"), o.str("duration_unit"), zone), now)
                v = if (o["keep_line_breaks"] == true) PaneFormat.preLineText(shown.text) else PaneFormat.cssText(shown.text)   // #31 opt-in, #29 default
                unit = if (!shown.n.isNaN()) (o.str("unit") ?: if (o.str("attribute") != null) "" else (a.str("unit_of_measurement") ?: "")) else (o.str("unit") ?: "")
            }
            val name = PaneFormat.cssText(if (o["show_label"] == false) "" else (o.str("label") ?: a.str("friendly_name") ?: ""))
            // an icon beside the value: a name, or "auto" for the entity's own (nothing when there is no such icon, like the player)
            val icon = (style.str("icon")?.let { PaneLooks.cleanIconName(it) }?.takeIf { it.isNotEmpty() } ?: PaneLooks.chosenIcon(o.str("icon"), s)).takeIf { it.isNotEmpty() && MdiIcons.pathDataOrNull(it) != null }
            redrawIf(listOf(v, unit, name, icon, style.hashCode()).joinToString("|")) {
                box.removeAllViews()
                val line = text(ctx, host, style, S, fg, 1.05f, align)
                val sb = SpannableStringBuilder()
                icon?.let { sb.span(" ", IconSpan(it, Math.round(S * 0.8f).toFloat(), Math.round(S * 0.15f).toFloat())) }
                sb.append(v)
                if (unit.isNotEmpty()) sb.span(unit, UnitSpan(Math.round(S * 0.36f).toFloat(), color("dim"), host.typefaceFor(style + ("weight" to 300.0)).first))
                line.text = sb
                box.addView(line, LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
                if (name.isNotEmpty()) {
                    val size = maxOf(11f, Math.round(S * 0.3f).toFloat())
                    box.addView(text(ctx, host, style, size, color("dim"), lh, align, spacingEm = 0.1f, upper = true).apply { text = name },
                        LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ people

    /** A round avatar: a picture (cover) or the first letter, a 3 px ring (green with a glow when the person is home). */
    class Avatar(ctx: Context) : View(ctx) {
        var letter = ""; var home = false; var picture: Bitmap? = null
        var ring = 0; var ringHome = 0; var letterColor = 0
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        companion object { const val GLOW = 8f; val ROOM = PaneGlow.room(GLOW) }          // the view is ROOM px bigger than the circle on every side
        init { setLayerType(LAYER_TYPE_SOFTWARE, null) }
        override fun onDraw(c: Canvas) {
            c.translate(ROOM.toFloat(), ROOM.toFloat())
            val d = width - ROOM * 2f; val r = d / 2f
            picture?.let { bmp ->
                val shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                val scale = maxOf(d / bmp.width, d / bmp.height)
                shader.setLocalMatrix(Matrix().apply { setScale(scale, scale); postTranslate((d - bmp.width * scale) / 2f, (d - bmp.height * scale) / 2f) })
                p.reset(); p.isAntiAlias = true; p.shader = shader
                c.drawCircle(r, r, r - 1.5f, p)
            }
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = if (home) ringHome else ring
            if (home) p.setShadowLayer(GLOW, 0f, 0f, 0x735FD38D)
            c.drawCircle(r, r, r - 1.5f, p)
            if (picture == null && letter.isNotEmpty()) {
                p.reset(); p.isAntiAlias = true; p.color = letterColor; p.textSize = d * 0.5f; p.textAlign = Paint.Align.CENTER
                val fm = p.fontMetrics
                c.drawText(letter, r, r - (fm.ascent + fm.descent) / 2f, p)
            }
        }
    }

    class People(spec: Map<String, Any?>, ctx: Context, host: PaneView) : Base(spec, LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }, host) {
        private val box = view as LinearLayout
        private val ctx = ctx
        private val pictures = HashMap<String, Bitmap?>()

        override fun render(now: Long, zone: String?) {
            val ids = (host.slotValue(id, "people") as? List<*>)?.mapNotNull { it as? String } ?: listOfNotNull(host.slotValue(id, "people") as? String)
            if (ids.any { !host.io.hasState(it) }) return
            val rows = ids.mapNotNull { host.io.state(it) }.map { s ->
                val a = s["attributes"].obj()
                val state = jsString(s["state"])
                val place = when (state) { "unknown", "unavailable", "" -> "-"; "home" -> "Home"; "not_home" -> "Away"; else -> state.replaceFirstChar { it.uppercase() } }
                val pic = (a.str("entity_picture_local") ?: a.str("entity_picture"))?.let { if (it.startsWith("/")) host.io.absolute(it) else it }
                listOf(jsString(a["friendly_name"]).split(" ")[0], place, state, pic ?: "")
            }
            redrawIf(rows.toString() + style.hashCode() + pictures.keys) {
                box.removeAllViews()
                val A = (opts.num("avatar_size") ?: 65.0).toFloat()
                val extra = PaneLook.extra(host.theme)
                for ((first, place, state, pic) in rows) {
                    val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    if (opts["show_avatar"] != false) {
                        val av = Avatar(ctx).apply {
                            letter = first.take(1); home = state == "home"; ring = extra.getValue("line2"); ringHome = color("good")
                            letterColor = extra.getValue("avatar"); picture = if (pic.isNotEmpty()) pictures[pic] else null
                        }
                        if (pic.isNotEmpty() && !pictures.containsKey(pic)) load(pic, A.toInt())
                        PaneGlow.open(box, row)
                        val side = A.toInt() + Avatar.ROOM * 2
                        row.addView(av, PaneGlow.around(LinearLayout.LayoutParams(side, side).apply { rightMargin = Math.round(A * 0.4f) }, Avatar.ROOM))
                    }
                    val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                    col.addView(text(ctx, host, style, S, fg, lh, "left").apply { text = first }, LinearLayout.LayoutParams(LP_WRAP, LP_WRAP))
                    col.addView(text(ctx, host, style, Math.round(S * 0.78f).toFloat(), color("dim"), lh, "left").apply { text = place },
                        LinearLayout.LayoutParams(LP_WRAP, LP_WRAP))
                    row.addView(col, LinearLayout.LayoutParams(LP_WRAP, LP_WRAP))
                    box.addView(row, LinearLayout.LayoutParams(LP_WRAP, LP_WRAP).apply { bottomMargin = Math.round(S * 0.45f); gravity = gravityOf(align) })
                }
            }
        }

        /** A person's picture, fetched once and decoded at most at the avatar's size; the row is drawn again when it arrives. */
        private fun load(url: String, size: Int) {
            pictures[url] = null
            thread(name = "pane-avatar", isDaemon = true) {
                val bmp = try {
                    val bytes = (URL(url).openConnection() as HttpURLConnection).run { connectTimeout = 10_000; readTimeout = 20_000; inputStream.use { it.readBytes() } }
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                    var sample = 1
                    while (o.outWidth / (sample * 2) >= size && o.outHeight / (sample * 2) >= size) sample *= 2
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                } catch (e: Exception) { null }
                if (bmp != null) view.post { pictures[url] = bmp; render(com.nimrod.mirrorkiosk.ClockFix.now(), host.io.zone) }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ lights

    /** The player's .gp-dots: 19 px discs 12 px apart, wrapping; "on" ones in the warn colour with a glow. */
    class Dots(ctx: Context) : View(ctx) {
        var states: List<Boolean> = emptyList(); var on = 0; var off = 0; var align: String? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        companion object { const val GLOW = 7f; val ROOM = PaneGlow.room(GLOW) }          // the view is ROOM px bigger than the dots on every side
        init { setLayerType(LAYER_TYPE_SOFTWARE, null) }
        private fun perRow(w: Int) = maxOf(1, (w - ROOM * 2 + 12) / (19 + 12))
        override fun onMeasure(w: Int, h: Int) {
            val width = MeasureSpec.getSize(w)
            val rows = if (states.isEmpty()) 0 else (states.size + perRow(width) - 1) / perRow(width)
            setMeasuredDimension(width, ROOM * 2 + if (rows == 0) 0 else rows * 19 + (rows - 1) * 12)
        }
        override fun onDraw(c: Canvas) {
            val n = perRow(width)
            val wide = width - ROOM * 2
            c.translate(ROOM.toFloat(), ROOM.toFloat())
            states.chunked(n).forEachIndexed { row, list ->
                val used = list.size * 19 + (list.size - 1) * 12
                val x0 = when (align) { "right" -> wide - used; "center" -> (wide - used) / 2; else -> 0 }.toFloat()
                list.forEachIndexed { i, lit ->
                    p.reset(); p.isAntiAlias = true; p.color = if (lit) on else off
                    if (lit) p.setShadowLayer(GLOW, 0f, 0f, 0xCCFFB347.toInt())
                    c.drawCircle(x0 + i * 31 + 9.5f, row * 31 + 9.5f, 9.5f, p)
                }
            }
        }
    }

    class Lights(spec: Map<String, Any?>, ctx: Context, host: PaneView) : Base(spec, LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }, host) {
        private val box = view as LinearLayout
        private val ctx = ctx

        override fun render(now: Long, zone: String?) {
            val ids = (host.slotValue(id, "lights") as? List<*>)?.mapNotNull { it as? String } ?: listOfNotNull(host.slotValue(id, "lights") as? String)
            if (ids.any { !host.io.hasState(it) }) return
            // a light group lists its members in attributes.entity_id: count those (and follow them live)
            val members = ids.flatMap { gid -> (host.io.state(gid)?.get("attributes").obj()["entity_id"] as? List<*>)?.mapNotNull { it as? String } ?: listOf(gid) }
            val missing = members.filter { !host.io.hasState(it) }
            if (missing.isNotEmpty()) { host.io.track(missing); return }
            val real = members.mapNotNull { host.io.state(it) }.filter { jsString(it["state"]) != "unavailable" }
            val lit = real.map { jsString(it["state"]) == "on" }
            redrawIf(lit.toString() + style.hashCode()) {
                box.removeAllViews()
                val top = text(ctx, host, style, S, fg, 1f, align)
                top.text = SpannableStringBuilder().append(lit.count { it }.toString())
                    .span("of " + real.size + " on", UnitSpan(Math.round(S * 0.36f).toFloat(), color("dim"), host.typefaceFor(style + ("weight" to 300.0)).first))
                box.addView(top, LinearLayout.LayoutParams(LP_FILL, LP_WRAP))
                if (opts["show_dots"] != false) {
                    val dots = Dots(ctx).apply { states = lit; on = color("warn"); off = PaneLook.extra(host.theme).getValue("track"); align = this@Lights.align }
                    PaneGlow.open(box)
                    box.addView(dots, PaneGlow.around(LinearLayout.LayoutParams(LP_FILL, LP_WRAP).apply { topMargin = Math.round(S * 0.35f) }, Dots.ROOM))
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ video

    /**
     * video: an uploaded video, looping and silent, played by the app's own video layer (MediaPlayer, above everything), exactly as
     * the web player has the app do it. A video that stops or fails is tried again after 30 s, then less often (up to 10 min).
     */
    class Video(spec: Map<String, Any?>, ctx: Context, host: PaneView) : Base(spec, View(ctx), host) {
        private var started = 0L
        private var wait = 30_000L

        override fun render(now: Long, zone: String?) {
            if (started == 0L) { start(now); return }
            val state = com.nimrod.mirrorkiosk.Kiosk.videoState
            if (state == "playing") wait = 30_000L
            else if ((state == "stopped" || state.startsWith("error")) && now - started > wait) { wait = minOf(wait * 2, 600_000L); start(now) }
        }

        private fun start(now: Long) {
            started = now
            val media = opts.str("media") ?: return
            thread(name = "pane-video", isDaemon = true) {
                val url = host.io.mediaUrl(media) ?: return@thread
                view.post { com.nimrod.mirrorkiosk.Kiosk.activity?.playVideo(url) }
            }
        }

        override fun destroy() { com.nimrod.mirrorkiosk.Kiosk.activity?.stopVideo() }
    }

    // ------------------------------------------------------------------------------------------------ the ring

    /** The ring itself: a 100-unit circle of radius 44 and stroke 7, scaled into the box, the arc from the top, round ends. */
    class RingView(ctx: Context) : View(ctx) {
        var pct = 0f; var color = 0; var track = 0
        var room = 0                                    // px around the ring for its glow (PaneGlow)
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        companion object { const val GLOW = 3f }          // in the ring's 100 units
        init { setLayerType(LAYER_TYPE_SOFTWARE, null) }
        override fun onDraw(c: Canvas) {
            val k = (minOf(width, height) - room * 2) / 100f
            val cx = width / 2f; val cy = height / 2f; val r = 44 * k
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = 7 * k; p.color = track
            c.drawCircle(cx, cy, r, p)
            if (pct > 0f) {
                p.color = color; p.strokeCap = Paint.Cap.ROUND; p.setShadowLayer(GLOW * k, 0f, 0f, color)
                c.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, 360f * pct / 100f, false, p)
            }
        }
    }

    class Ring(spec: Map<String, Any?>, ctx: Context, host: PaneView) : Base(spec, FrameLayout(ctx), host) {
        private val box = view as FrameLayout
        private val ctx = ctx

        override fun render(now: Long, zone: String?) {
            val o = opts
            val entity = host.entityOf(id, "entity")
            if (entity != null && !host.io.hasState(entity)) return
            val s = entity?.let { host.io.state(it) }
            val state = s?.get("state")?.let { jsString(it) }
            val v = if (state == null || state in setOf("unknown", "unavailable", "")) Double.NaN else PaneFormat.strictNumber(state)
            val a = s?.get("attributes").obj()
            val unit = a.str("unit_of_measurement") ?: ""
            val ownMin = PaneFormat.strictNumber(a["min"]); val ownMax = PaneFormat.strictNumber(a["max"])
            val min = o.num("min") ?: if (!ownMin.isNaN()) ownMin else 0.0
            val max = o.num("max") ?: if (!ownMax.isNaN()) ownMax else 100.0
            val pct = if (v.isNaN()) 0.0 else maxOf(0.0, minOf(100.0, (v - min) / (max - min) * 100))
            var col = "accent"
            if (!v.isNaN()) {
                fun lt(k: String) = o.num(k)?.let { v < it } == true
                fun gt(k: String) = o.num(k)?.let { v > it } == true
                col = when {
                    lt("crit_below") || gt("crit_above") -> "bad"
                    lt("warn_below") || gt("warn_above") -> "warn"
                    o["warn_above"] != null || o["warn_below"] != null -> "good"
                    else -> "accent"
                }
            }
            val pctLike = unit == "%" || (unit.isEmpty() && min == 0.0 && max == 100.0)
            val shown = if (v.isNaN()) "-" else PaneFormat.jsRound(v).toString() + if (pctLike) "%" else if (unit.isNotEmpty()) " $unit" else ""
            redrawIf(listOf(shown, pct, col, style.hashCode()).joinToString("|")) {
                box.removeAllViews()
                val mid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
                // the words scale with the ring (widgets.js progressRing): in a short box the value and label still fit inside it
                val d = minOf(spec.num("w") ?: 1e4, spec.num("h") ?: 1e4).toFloat()
                val room = if (d < 1e4f) PaneGlow.room(RingView.GLOW * d / 100) else 0
                PaneGlow.open(box)
                box.addView(RingView(ctx).apply { this.pct = pct.toFloat(); this.room = room; color = color(col); track = PaneLook.extra(host.theme).getValue("ring_track") },
                    PaneGlow.around(FrameLayout.LayoutParams(LP_FILL, LP_FILL), room))
                mid.addView(text(ctx, host, style, minOf(S, Math.round(d * 0.26f).toFloat()), fg, lh, "center", weight = 300).apply { text = shown }, LinearLayout.LayoutParams(LP_WRAP, LP_WRAP))
                o.str("label")?.let { label ->
                    val size = minOf(maxOf(9f, Math.round(S * 0.5f).toFloat()), maxOf(9f, Math.round(d * 0.12f).toFloat()))
                    mid.addView(text(ctx, host, style, size, color("dim"), lh, "center", spacingEm = 0.12f, upper = true).apply { text = label },
                        LinearLayout.LayoutParams(LP_WRAP, LP_WRAP).apply { topMargin = Math.round(size * 0.2f) })
                }
                box.addView(mid, FrameLayout.LayoutParams(LP_FILL, LP_FILL))
            }
        }
    }
}
