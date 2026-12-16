package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.concurrent.thread

/**
 * fun.js's radar drawn natively: a radar camera's or image entity's picture (shrunk by Home Assistant) or any https
 * radar picture, in the same frame (rounded, square, circle or none, a thin edge), dimmed and optionally black and white, with the
 * label and "Updated 7:42 pm" corners. The address and timing rules are the player's (checked in pane/fun.cases.json).
 */
object PaneRadar {
    /** How often (seconds) to ask for the picture again: the option (at least 30 s), else 2 minutes for a camera, 10 for an image, 5 for the web. */
    fun radarEvery(entity: String?, refresh: Any?): Double {
        val s = when (refresh) { is Double -> refresh; is String -> refresh.trim().let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() ?: Double.NaN }; is Boolean -> if (refresh) 1.0 else 0.0; else -> Double.NaN }
        if (s > 0) return maxOf(30.0, s)
        return if (entity.isNullOrEmpty()) 300.0 else if (entity.startsWith("camera.")) 120.0 else 600.0
    }

    /** JavaScript's encodeURIComponent. */
    fun encodeURIComponent(s: String): String {
        val keep = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.!~*'()"
        val sb = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val ch = (b.toInt() and 0xFF).toChar()
            if (b >= 0 && keep.indexOf(ch) >= 0) sb.append(ch) else sb.append('%').append("%02X".format(b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    /** A web address with a value that changes each time, so the display never shows a stale cached copy. */
    fun freshUrl(url: String, now: Long) = url + (if (url.indexOf('?') >= 0) "&" else "?") + "_gp=" + Math.floorDiv(now, 1000L)

    /** The time a radar picture is from: an image entity's state is the moment its picture changed; a camera has none, so the time we got it. */
    fun radarTime(state: Map<String, Any?>?, fetchedAt: Long): Long {
        val id = state?.get("entity_id") as? String ?: ""
        val t = if (id.startsWith("image.")) (state?.get("state") as? String)?.let { PaneFormat.parseIso(it) } else null
        return t ?: fetchedAt
    }

    /** The picture with object-fit and object-position, the CSS filters as a colour matrix, clipped to the frame's shape with smooth edges. */
    class Frame(ctx: Context) : FrameLayout(ctx) {
        var picture: Bitmap? = null
        var cover = true; var anchor: String? = null
        var radius = 24f; var circle = false
        var edge: Int? = null
        var filter: ColorMatrixColorFilter? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val e = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f }
        init { setWillNotDraw(false); clipChildren = false }

        private fun shape(c: Canvas, r: RectF, paint: Paint) {
            if (circle) c.drawOval(r, paint) else if (radius > 0) {
                val rr = minOf(radius, r.width() / 2, r.height() / 2); c.drawRoundRect(r, rr, rr, paint)
            } else c.drawRect(r, paint)
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            picture?.let { b ->
                val s = if (cover) maxOf(w / b.width, h / b.height) else minOf(w / b.width, h / b.height)
                val dw = b.width * s; val dh = b.height * s
                val dy = when (anchor) { "top" -> 0f; "bottom" -> h - dh; else -> (h - dh) / 2 }
                p.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setLocalMatrix(Matrix().apply { setScale(s, s); postTranslate((w - dw) / 2, dy) })
                }
                p.colorFilter = filter
                // contain: only the picture's own area is painted, the rest of the frame stays clear (the shader clamps its edge otherwise)
                c.save()
                c.clipRect((w - dw) / 2, dy, (w + dw) / 2, dy + dh)
                shape(c, RectF(0f, 0f, w, h), p)
                c.restore()
            }
            // box-shadow: inset 0 0 0 1px: a 1 px line just inside the edge, following the rounding
            edge?.let { e.color = it; shape(c, RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f), e) }
        }
    }

    class Radar(spec: Map<String, Any?>, private val ctx: Context, host: PaneView) : PaneWidgets.Base(spec, Frame(ctx), host) {
        private val f = view as Frame
        private var nextAt = 0L
        private var lastState: Any? = null
        private var busy = false
        private var shownAt: Long? = null
        private var built: String? = null

        override fun render(now: Long, zone: String?) {
            val o = opts
            val entity = host.entityOf(id, "entity")
            val w = width.toDouble().takeIf { it > 0 } ?: 600.0; val h = spec.num("h")?.takeIf { it > 0 } ?: 600.0
            val address = o.str("url")
            val web = entity == null && address != null && address.startsWith("https://")
            val frame = o.str("frame") ?: "rounded"
            f.circle = frame == "circle"
            f.radius = if (frame == "rounded") (o.num("radius") ?: 24.0).toFloat() else 0f
            f.edge = if (frame != "none" && o["border"] != false) PaneLook.extra(host.theme).getValue("line") else null
            f.cover = (o.str("fit") ?: "cover") == "cover"
            f.anchor = o.str("anchor")
            val dim = maxOf(0.0, minOf(80.0, o.num("dim") ?: 20.0))
            f.filter = filterOf(o.bool("grayscale"), dim)
            buildLabels(entity == null && !web, frame, zone)
            if (entity == null && !web) { f.invalidate(); return }
            if (entity != null) {
                val st = host.io.state(entity)?.get("state")
                if (st != lastState) { lastState = st; nextAt = 0L }
            }
            if (busy || now < nextAt) return
            busy = true; nextAt = now + (radarEvery(entity, o["refresh_s"]) * 1000).toLong()
            val pw = PaneFormat.jsRound(w).toInt(); val ph = PaneFormat.jsRound(h).toInt()
            thread(name = "pane-radar", isDaemon = true) {
                val url = if (entity != null) PaneMedia.pictureUrl(host, entity, pw, ph) else freshUrl(address!!, now)
                val bmp = url?.let { PaneMedia.loadBitmap(it, pw, ph) }
                val fetched = com.nimrod.mirrorkiosk.ClockFix.now()
                view.post {
                    busy = false
                    // the old picture stays up when a fetch fails; with none yet (Wi-Fi still coming up after a start), try again in 30 s, not minutes
                    if (bmp == null) { if (f.picture == null) nextAt = minOf(nextAt, now + 30_000L); return@post }
                    f.picture = bmp
                    shownAt = if (entity != null) radarTime(host.io.state(entity)?.plus("entity_id" to entity), fetched) else fetched
                    built = null; buildLabels(false, frame, host.io.zone)
                    f.invalidate()
                }
            }
        }

        /** grayscale(1) contrast(1.25) brightness(1 - dim%), in that order. */
        private fun filterOf(gray: Boolean, dim: Double): ColorMatrixColorFilter? {
            if (!gray && dim == 0.0) return null
            val m = ColorMatrix()
            if (gray) {
                m.postConcat(ColorMatrix(floatArrayOf(0.2126f, 0.7152f, 0.0722f, 0f, 0f, 0.2126f, 0.7152f, 0.0722f, 0f, 0f, 0.2126f, 0.7152f, 0.0722f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
                val c = 1.25f; val off = (0.5f - 0.5f * c) * 255
                m.postConcat(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, off, 0f, c, 0f, 0f, off, 0f, 0f, c, 0f, off, 0f, 0f, 0f, 1f, 0f)))
            }
            if (dim > 0) { val b = (Math.round((1 - dim / 100) * 100) / 100.0).toFloat(); m.postConcat(ColorMatrix().apply { setScale(b, b, b, 1f) }) }
            return ColorMatrixColorFilter(m)
        }

        /** The corner labels (or, with nothing set, the word that says what to bind), rebuilt only when they change. */
        private fun buildLabels(empty: Boolean, frame: String, zone: String?) {
            val o = opts
            val size = (style.num("size")?.takeIf { it != 0.0 } ?: 22.0)
            val updated = if (o["show_updated"] == false || shownAt == null) null else (o.str("updated_text") ?: "Updated") + " " + PaneFormat.ampm(shownAt!!, zone)
            val key = listOf(empty, frame, o.str("label"), updated, style, fg).toString()
            if (key == built) return
            built = key
            f.removeAllViews()
            if (empty) {
                val tv = PaneWidgets.text(ctx, host, style, Math.max(12, PaneFormat.jsRound(size * 0.8).toInt()).toFloat(), color("dim"), lh, "center")
                tv.text = "Radar: bind a radar camera or image, or give a radar picture address"
                tv.gravity = Gravity.CENTER
                val pad = Math.round(tv.textSize)
                tv.setPadding(pad, pad, pad, pad)
                f.addView(tv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                return
            }
            val fs = Math.max(12, PaneFormat.jsRound(size * 0.75).toInt()).toFloat()
            fun label(text: String, top: Boolean) {
                // .gp-label: the dim colour, letter-spacing .1em, upper case; a dark pill (padding .15em .55em, radius 1em)
                val tv = android.widget.TextView(ctx)
                tv.includeFontPadding = false
                tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, fs)
                tv.typeface = host.typefaceFor(style).first
                tv.setTextColor(color("dim"))
                tv.letterSpacing = 0.1f
                tv.setSingleLine(true)
                tv.setAllCaps(true)                 // after setSingleLine, which would otherwise replace the upper case with its own transformation
                tv.text = text
                // the line box (line-height) centred in the pill: half the leading above the text and half below, on top of the padding
                val fm = tv.paint.fontMetrics
                val half = (lh * fs - (fm.descent - fm.ascent)) / 2
                val v = Math.round(fs * 0.15f + half); val hp = Math.round(fs * 0.55f)
                tv.setPadding(hp, v, hp, v)
                tv.background = GradientDrawable().apply { setColor(0x8C000000.toInt()); cornerRadius = fs }
                val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                val h = spec.num("h") ?: 600.0
                if (frame == "circle") {
                    lp.gravity = Gravity.CENTER_HORIZONTAL or if (top) Gravity.TOP else Gravity.BOTTOM
                    if (top) lp.topMargin = Math.round(h * 0.07).toInt() else lp.bottomMargin = Math.round(h * 0.07).toInt()
                } else {
                    val m = Math.round(fs * 0.6f)
                    lp.gravity = if (top) Gravity.TOP or Gravity.START else Gravity.BOTTOM or Gravity.END
                    if (top) { lp.topMargin = m; lp.leftMargin = m } else { lp.bottomMargin = m; lp.rightMargin = m }
                }
                f.addView(tv, lp)
            }
            o.str("label")?.takeIf { it.isNotEmpty() }?.let { label(it, true) }
            updated?.let { label(it, false) }
        }
    }
}
