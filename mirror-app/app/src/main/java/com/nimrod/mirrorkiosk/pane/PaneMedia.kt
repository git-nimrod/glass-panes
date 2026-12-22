package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Pictures in the native pane: a shared loader (decoded no bigger than shown), team logos and badges for sports, the now playing
 * card (cover art with its glow, title, artist, source and the little equaliser) and an image widget showing a camera or image
 * entity (Home Assistant shrinks the picture first: /api/glass_panes/picture_url gives a signed address for it).
 */
object PaneMedia {
    private const val LP_WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private const val LP_FILL = ViewGroup.LayoutParams.MATCH_PARENT

    /** A picture from [url], decoded at most about [w] x [h] (never far bigger than shown), or null. Network: call off the main thread. */
    fun loadBitmap(url: String, w: Int, h: Int): Bitmap? = try {
        val bytes = fetch(url)
        decode(bytes, w, h) ?: null.also { failed(url, "not a picture Android can read (" + bytes.size + " bytes)") }
    } catch (e: Exception) { failed(url, e.javaClass.simpleName + ": " + (e.message ?: "")); null } catch (e: OutOfMemoryError) { failed(url, "not enough memory"); null }

    /** The bytes at [url]. Network: call off the main thread; throws when it can't be read. */
    fun fetch(url: String): ByteArray =
        (URL(url).openConnection() as HttpURLConnection).run { connectTimeout = 10_000; readTimeout = 20_000; instanceFollowRedirects = true; inputStream.use { it.readBytes() } }

    /** The picture's own width and height (nothing decoded), or null when Android can't read it. */
    fun size(bytes: ByteArray): Pair<Int, Int>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        return if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
    }

    /** [bytes] decoded at most about [w] x [h] (Shrink.sample), or null when Android can't read them. May throw OutOfMemoryError. */
    fun decode(bytes: ByteArray, w: Int, h: Int): Bitmap? {
        val (sw, sh) = size(bytes) ?: return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = Shrink.sample(sw, sh, w, h) })
    }

    private val failedHosts = java.util.Collections.synchronizedSet(HashSet<String>())
    /** Says once per site and run why a picture would not load (a picture that fails keeps failing quietly after that). */
    private fun failed(url: String, why: String) {
        val site = try { URL(url).host } catch (e: Exception) { "?" }
        if (failedHosts.add(site)) try { com.nimrod.mirrorkiosk.Kiosk.log("native", "a picture from $site would not load: " + why.take(160)) } catch (e: Throwable) { }
    }

    /** A signed address for an image or camera entity's picture, shrunk by Home Assistant to [w] x [h] (data.js picture). */
    fun pictureUrl(host: PaneView, entity: String, w: Int, h: Int): String? = try {
        host.io.get("/api/glass_panes/picture_url?entity=" + java.net.URLEncoder.encode(entity, "UTF-8") + "&w=$w&h=$h").obj().str("url")?.let { host.io.absolute(it) }
    } catch (e: Exception) { null }

    /**
     * [src] shrunk to [w] x [h] with smoothing, halving first while it is more than twice that (#28). One bilinear step from 250 px
     * to 46 px reads only a few of the source pixels per output pixel, so curves and thin lines come out stair-stepped; halving
     * averages every pixel on the way down. [src] itself is never recycled (it is shared); the steps between are.
     */
    fun smoothScale(src: Bitmap, w: Int, h: Int): Bitmap {
        var b = src
        for ((sw, sh) in Shrink.steps(src.width, src.height, w, h)) {
            val n = Bitmap.createScaledBitmap(b, sw, sh, true)
            if (b !== src && n !== b) b.recycle()
            b = n
        }
        return b
    }

    /** A sports logo: the picture (contained), or a disc in the team colour with its letters; [gray] like the box layout's filter. */
    class Logo(ctx: Context, private val bmp: Bitmap?, private val abbr: String, private val fill: Int, private val gray: Boolean) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (bmp != null) {
                val k = minOf(w / bmp.width, h / bmp.height)
                val dw = bmp.width * k; val dh = bmp.height * k
                if (gray) p.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply {
                    setSaturation(0f)
                    postConcat(ColorMatrix(floatArrayOf(1.375f, 0f, 0f, 0f, -12.75f, 0f, 1.375f, 0f, 0f, -12.75f, 0f, 0f, 1.375f, 0f, -12.75f, 0f, 0f, 0f, 1f, 0f)))
                })
                // whole pixels: a picture already shrunk to its drawn size (smoothScale) is copied 1:1, not blurred by a half-pixel offset
                val l = Math.round((w - dw) / 2).toFloat(); val t = Math.round((h - dh) / 2).toFloat()
                c.drawBitmap(bmp, null, RectF(l, t, l + Math.round(dw), t + Math.round(dh)), p)
                return
            }
            p.color = fill
            c.drawCircle(w / 2, h / 2, minOf(w, h) * 48 / 99, p)
            p.color = 0xFFFFFFFF.toInt(); p.textAlign = Paint.Align.CENTER; p.isFakeBoldText = true; p.textSize = minOf(w, h) * 30 / 99
            c.drawText(abbr.filter { it.isLetterOrDigit() }.take(4).ifEmpty { "?" }, w / 2, h * 62 / 99, p)
        }
    }

    /** A row with a coloured bar down its left side (.gp-game's border-left). */
    class LeftBar(ctx: Context, private val color: Int, private val bar: Int) : LinearLayout(ctx) {
        private val p = Paint().apply { this.color = this@LeftBar.color }
        init { setWillNotDraw(false) }
        override fun onDraw(c: Canvas) { super.onDraw(c); c.drawRect(0f, 0f, bar.toFloat(), height.toFloat(), p) }
    }

    /** A picture cut to cover its box with rounded corners (now playing's cover and glow). */
    class Cover(ctx: Context, private val bmp: Bitmap, private val radius: Float) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val k = maxOf(w / bmp.width, h / bmp.height)
            p.shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply { setScale(k, k); postTranslate((w - bmp.width * k) / 2, (h - bmp.height * k) / 2) })
            }
            c.drawRoundRect(RectF(0f, 0f, w, h), radius, radius, p)
        }
    }

    /**
     * The player's .gp-eq: four 4 px bars rising and falling (1 s each, offset), or resting low while paused. They move 10 times a
     * second (EqBars), not with every screen frame: these few pixels kept the whole pane drawing at 59 frames a second for as long as
     * anything played, about a third of a processor core on the tested mirror (Dec 21, 2026). The next step is asked for from inside
     * onDraw, so a hidden pane, a screen that is off and the Still update style cost nothing.
     */
    class Eq(ctx: Context, private val host: PaneView, private val color: Int, private val paused: Boolean) : View(ctx) {
        private val p = Paint().apply { this.color = this@Eq.color }
        private var step = 0L
        override fun onDraw(c: Canvas) {
            val moving = !paused && !host.isStill
            val now = android.os.SystemClock.uptimeMillis()
            if (moving) step = now / EqBars.STEP_MS
            for (i in 0 until 4) {
                val bh = height * (if (paused) EqBars.REST else EqBars.level(step, i))
                c.drawRect(i * 7f, height - bh, i * 7f + 4f, height.toFloat(), p)
            }
            if (moving) postInvalidateDelayed(EqBars.STEP_MS - now % EqBars.STEP_MS)
        }
    }

    // ------------------------------------------------------------------------------------------------ now playing (card look)

    class NowPlaying(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, FrameLayout(ctx), host) {
        private val box = view as FrameLayout
        private val ctx = ctx
        private var shownKey: String? = null
        private var coverSrc: String? = null
        private var cover: Bitmap? = null
        private var glow: Bitmap? = null
        private var discView: DiscView? = null

        override fun isEmpty() = box.childCount == 0

        private fun pick(now: Long): Map<String, Any?>? {
            val ids = (host.slotValue(id, "players") as? List<*>)?.mapNotNull { it as? String } ?: listOfNotNull(host.slotValue(id, "players") as? String)
            val list = ids.mapNotNull { host.io.state(it)?.let { s -> s + ("entity_id" to it) } }
            val minutes = (opts.num("paused_timeout_minutes") ?: 10.0).let { if (it == 0.0) 10.0 else it }
            return list.firstOrNull { jsString(it["state"]) == "playing" } ?: list.firstOrNull {
                jsString(it["state"]) == "paused" && (it["last_changed"] as? Double)?.let { lc -> now - lc * 1000 < minutes * 60_000 } == true
            }
        }

        override fun render(now: Long, zone: String?) {
            val ids = (host.slotValue(id, "players") as? List<*>)?.mapNotNull { it as? String } ?: listOfNotNull(host.slotValue(id, "players") as? String)
            if (ids.any { !host.io.hasState(it) }) return
            val o = opts
            val p = pick(now)
            val a = p?.get("attributes").obj()
            val src = if (p != null && o["show_art"] != false) (a.str("entity_picture_local") ?: a.str("entity_picture")) else null
            if (src != coverSrc) {
                coverSrc = src; cover = null; glow = null
                if (src != null && p != null) {
                    val eid = p.str("entity_id")!!
                    val size = maxOf(128, (spec.num("h") ?: 480.0).toInt())
                    thread(name = "pane-cover", isDaemon = true) {
                        val big = pictureUrl(host, eid, size, size)?.let { loadBitmap(it, size, size) }
                        val small = (pictureUrl(host, eid, 128, 128)?.let { loadBitmap(it, 128, 128) } ?: big)?.let { PaneGlow.halo(it) }
                        view.post { if (coverSrc == src) { cover = big; glow = small; shownKey = null; render(com.nimrod.mirrorkiosk.ClockFix.now(), host.io.zone) } }
                    }
                }
            }
            // vinyl / CD: the same record stays when only play and pause change, so the tonearm swings instead of jumping
            val discLook = o.str("style") in setOf("vinyl", "cd")
            if (discLook) discView?.let { it.playing = p != null && jsString(p["state"]) == "playing" }
            val key = listOf(if (discLook) (p != null).toString() + (p?.get("state") == "paused") else p?.get("state"), a.str("media_title"), a.str("media_artist"), a.str("media_album_name"), a.str("app_name"), a.str("friendly_name"),
                cover?.hashCode(), style.hashCode()).joinToString("|")
            if (key == shownKey) return
            shownKey = key
            box.removeAllViews()
            if (p == null) {
                o.str("idle_text")?.let { box.addView(PaneWidgets.text(ctx, host, style, S, color("dim"), lh, align).apply { text = it }, FrameLayout.LayoutParams(LP_FILL, LP_WRAP)) }
                return
            }
            val h = (spec.num("h") ?: 0.0).toInt()
            val boxW = (spec.num("w") ?: 1e4).toFloat()
            // layout "stacked" (#17, widgets.js nowPlaying): the art on top, as big as fits above about 4.6 lines of words, all centred
            val stack = o.str("layout") == "stacked"
            fun fit(wide: Float) = maxOf(40, Math.round(minOf(boxW / wide, h - S * 4.6f)))
            val gap = Math.round(S * (if (stack) 0.6f else 1.1f))
            val textAlign = if (stack) "center" else "left"
            val row = LinearLayout(ctx).apply {
                orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = if (stack) Gravity.CENTER else Gravity.CENTER_VERTICAL
            }
            fun spaced(lp: LinearLayout.LayoutParams) = lp.apply { if (stack) bottomMargin = gap else rightMargin = gap }
            val big = cover
            val look = o.str("style")
            val disc = look == "vinyl" || look == "cd"
            if (disc) {
                val withCase = look == "cd" && big != null && o["cd_case"] != false
                val dv = DiscView(ctx, host, look == "cd", big, withCase, color("accent"))
                dv.playing = jsString(p["state"]) == "playing"
                discView = dv
                // as tall as the box, but smaller in a narrow one so the words keep 40% of the width (widgets.js buildDisc)
                val wide = if (look == "vinyl") 1.3f else if (withCase) 1.4f else 1f
                val d = if (stack) fit(wide) else maxOf(40, minOf(h, Math.round((boxW * 0.6f - S * 1.1f) / wide)))
                row.addView(dv, spaced(LinearLayout.LayoutParams(Math.round(d * wide), d)))
            } else if (big != null) {
                val art = FrameLayout(ctx)
                PaneGlow.open(box, row, art)
                val r = S * 0.45f
                val side = if (stack) Math.round(fit(1f) / 1.08f) else h        // stacked: room under it for the glow
                glow?.let { g ->
                    val wide = Math.round(side * PaneGlow.HALO)
                    val out = (side - wide) / 2
                    art.addView(Cover(ctx, g, 0f).apply { alpha = 0.6f }, FrameLayout.LayoutParams(wide, wide).apply { setMargins(out, out, out, out) })
                }
                art.addView(Cover(ctx, big, r), FrameLayout.LayoutParams(side, side))
                row.addView(art, spaced(LinearLayout.LayoutParams(side, side)).apply { if (stack) bottomMargin = gap + Math.round(side * 0.08f) })
            }
            val info = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            info.addView(PaneWidgets.text(ctx, host, style, S, fg, 1.2f, textAlign).apply { text = a.str("media_title") ?: a.str("app_name") ?: "Playing" })
            val by = listOfNotNull(a.str("media_artist"), a.str("media_album_name")).filter { it.isNotEmpty() }
            // stacked: the artist and the album on lines of their own; side by side: one line
            for (line in if (stack) by else listOf(by.joinToString(" · ")))
                info.addView(PaneWidgets.text(ctx, host, style, Math.round(S * 0.76f).toFloat(), color("dim"), 1.2f, textAlign).apply { text = line })
            val srcSize = maxOf(11f, Math.round(S * 0.55f).toFloat())
            val extra = PaneLook.extra(host.theme)
            val srcRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = if (stack) Gravity.CENTER else Gravity.CENTER_VERTICAL }
            if (!disc) srcRow.addView(Eq(ctx, host, color("accent"), jsString(p["state"]) == "paused"), LinearLayout.LayoutParams(25, Math.round(srcSize * 0.9f)).apply { rightMargin = Math.round(srcSize * 0.8f) })
            val words = listOfNotNull(a.str("friendly_name"), a.str("app_name"), if (jsString(p["state"]) == "paused") "paused" else null).filter { it.isNotEmpty() }.joinToString(" · ")
            srcRow.addView(PaneWidgets.text(ctx, host, style, srcSize, extra.getValue("src"), 1.2f, textAlign, spacingEm = 0.14f, upper = true).apply { text = words })
            info.addView(srcRow, LinearLayout.LayoutParams(if (stack) LP_FILL else LP_WRAP, LP_WRAP).apply { topMargin = Math.round(srcSize * 0.5f) })
            row.addView(info, if (stack) LinearLayout.LayoutParams(LP_FILL, LP_WRAP) else LinearLayout.LayoutParams(0, LP_WRAP, 1f))
            box.addView(row, FrameLayout.LayoutParams(LP_FILL, if (h > 0) h else LP_WRAP))
        }
    }


    // ------------------------------------------------------------------------------------------------ now playing: vinyl record and CD

    /**
     * player.css .gp-np-vinyl / .gp-np-cd, drawn on a canvas: the record (grooves, sheen, the album art or an accent label, the hole)
     * spinning once every 8 s while a song plays, the tonearm swinging onto it (1.4 s); or the CD (silver, a rainbow sheen, a printed
     * face when there is art, sliding out of its case) spinning every 6 s. Paused: the disc stands at its start, the arm lifts off.
     * The disc is drawn once into a picture ([disc]) and only that picture turns, about 30 times a second: its grooves, sheen and
     * round cut-outs were all drawn again for every screen frame before.
     */
    class DiscView(ctx: Context, private val host: PaneView, private val cd: Boolean, private val art: Bitmap?, private val withCase: Boolean, private val accent: Int) : View(ctx) {
        var playing = false
            set(v) { if (field != v) { armFrom = armAngle(); field = v; armT0 = android.os.SystemClock.uptimeMillis(); invalidate() } }
        private var armFrom = 0f; private var armT0 = 0L
        private var spin = 0.0; private var last = -1L
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private fun armTarget() = if (playing) 30f else 0f
        private fun armAngle(): Float {
            if (armT0 == 0L) return 0f
            val x = ((android.os.SystemClock.uptimeMillis() - armT0) / 1400f).coerceIn(0f, 1f)
            return armFrom + (armTarget() - armFrom) * PaneFun.ease(x)
        }
        private fun sweep(cx: Float, cy: Float, colors: IntArray, stops: FloatArray?): android.graphics.SweepGradient =
            android.graphics.SweepGradient(cx, cy, colors, stops).apply { setLocalMatrix(android.graphics.Matrix().apply { setRotate(-90f, cx, cy) }) }   // conic: from 12 o'clock

        override fun onDraw(c: Canvas) {
            val d = height.toFloat()
            val moving = playing && !host.isStill
            if (moving) { val now = android.os.SystemClock.uptimeMillis(); if (last >= 0) spin += (now - last) / 1000.0 * 360 / (if (cd) 6 else 8); last = now } else last = -1L
            if (!playing) spin = 0.0                                      // the animation is taken off: the disc is back at its start
            val size = if (withCase) d * 0.9f else d
            val ox = if (withCase) d * 0.5f else 0f; val oy = if (withCase) d * 0.05f else 0f
            val cx = ox + size / 2; val cy = oy + size / 2; val R = size / 2
            c.save(); c.rotate((spin % 360).toFloat(), cx, cy)
            val pic = disc(size)
            if (pic != null) { p.shader = null; p.alpha = 255; c.drawBitmap(pic, cx - pic.width / 2f, cy - pic.height / 2f, p) } else drawDisc(c, cx, cy, R, size)
            c.restore()
            if (withCase && art != null) {
                val box = RectF(0f, 0f, d, d)
                c.save(); c.clipRect(box)
                p.color = 0xFF1A1A1A.toInt(); c.drawRect(box, p)
                val sc = maxOf(d / art.width, d / art.height)
                c.save(); c.translate((d - art.width * sc) / 2, (d - art.height * sc) / 2); c.scale(sc, sc); c.drawBitmap(art, 0f, 0f, p); c.restore()
                p.shader = android.graphics.LinearGradient(0f, 0f, d * 0.05f, 0f, intArrayOf(0x8C000000.toInt(), 0x1F000000, 0x38FFFFFF), floatArrayOf(0f, 0.7f, 1f), android.graphics.Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, d * 0.05f, d, p)
                val a = Math.toRadians(115.0 - 90); val gx = (Math.cos(a) * d).toFloat(); val gy = (Math.sin(a) * d).toFloat()
                p.shader = android.graphics.LinearGradient(d / 2 - gx / 2, d / 2 - gy / 2, d / 2 + gx / 2, d / 2 + gy / 2, intArrayOf(0x33FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x1AFFFFFF),
                    floatArrayOf(0f, 0.32f, 0.7f, 1f), android.graphics.Shader.TileMode.CLAMP)
                c.drawRect(box, p); p.shader = null
                p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = 0x47FFFFFF; c.drawRoundRect(RectF(0.5f, 0.5f, d - 0.5f, d - 0.5f), 2f, 2f, p); p.style = Paint.Style.FILL
                c.restore()
            }
            if (!cd) {
                val px = 1.15f * d; val py = 0.1f * d
                p.color = 0xFF5B5B5B.toInt(); c.drawCircle(px, py, 0.07f * d, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = 0xFF8A8A8A.toInt(); c.drawCircle(px, py, 0.07f * d - 1f, p); p.style = Paint.Style.FILL
                val ang = armAngle()
                c.save(); c.rotate(ang, px, py)
                val aw = 0.05f * d; val ah = 0.64f * d; val l = px - aw / 2
                p.shader = android.graphics.LinearGradient(l, 0f, l + aw, 0f, intArrayOf(0xFF8D8D8D.toInt(), 0xFFD6D6D6.toInt(), 0xFF7A7A7A.toInt()), floatArrayOf(0f, 0.45f, 1f), android.graphics.Shader.TileMode.CLAMP)
                c.drawRoundRect(RectF(l, py, l + aw, py + ah), 0.03f * d, 0.03f * d, p); p.shader = null
                val hl = l - 0.025f * d; val hb = py + ah + 0.05f * d
                val head = RectF(hl, hb - 0.13f * d, hl + 0.1f * d, hb)
                p.color = 0xFF2C2C2C.toInt(); c.drawRoundRect(head, 0.02f * d, 0.02f * d, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = 0xFF8A8A8A.toInt()
                c.drawRoundRect(RectF(head.left + 1, head.top + 1, head.right - 1, head.bottom - 1), 0.02f * d, 0.02f * d, p); p.style = Paint.Style.FILL
                c.restore()
                if (ang != armTarget()) postInvalidateOnAnimation()
            }
            if (moving) postInvalidateDelayed(25)                          // lands on about 30 a second (PaneFun.Animated)
        }

        private var pic: Bitmap? = null
        private var picSize = -1f

        /** The disc standing at its start, drawn once for this [size] (2 px of room around it for its soft edge); null: no memory for it. */
        private fun disc(size: Float): Bitmap? {
            if (size == picSize) return pic
            picSize = size; pic = null
            val side = Math.ceil(size.toDouble()).toInt() + 4
            if (size <= 0f) return null
            pic = try { Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also { drawDisc(Canvas(it), side / 2f, side / 2f, size / 2, size) } } catch (e: OutOfMemoryError) { null }
            return pic
        }

        private fun drawDisc(c: Canvas, cx: Float, cy: Float, R: Float, size: Float) {
            c.save(); c.clipPath(Path().apply { addCircle(cx, cy, R, Path.Direction.CW) })
            p.shader = null; p.style = Paint.Style.FILL
            if (!cd) {
                p.color = 0xFF101010.toInt(); c.drawCircle(cx, cy, R, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = 0xFF1D1D1D.toInt()
                var r = 2.5f; while (r < R) { c.drawCircle(cx, cy, r, p); r += 3f }
                p.style = Paint.Style.FILL
                val w = 0x00FFFFFF; val s = 0x29FFFFFF
                p.shader = sweep(cx, cy, intArrayOf(w, s, w, w, s, w, w), floatArrayOf(0f, 0.08f, 0.18f, 0.5f, 0.58f, 0.68f, 1f)); c.drawCircle(cx, cy, R, p); p.shader = null
                p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = 0xFF2A2A2A.toInt(); c.drawCircle(cx, cy, R - 1f, p); p.style = Paint.Style.FILL
                label(c, cx, cy, size * 0.38f / 2, null)
                p.color = 0xFF000000.toInt(); c.drawCircle(cx, cy, size * 0.02f, p)
            } else if (art == null) {
                p.shader = sweep(cx, cy, intArrayOf(0xFFD5D9DE.toInt(), 0xFFF7F8FA.toInt(), 0xFF9EA7B1.toInt(), 0xFFECEFF2.toInt(), 0xFFB3BBC4.toInt(), 0xFFFAFBFC.toInt(),
                    0xFFA6AEB8.toInt(), 0xFFDADEE2.toInt(), 0xFFD5D9DE.toInt()), null); c.drawCircle(cx, cy, R, p)
                p.shader = sweep(cx, cy, intArrayOf(0x24FF78A0, 0x2478C8FF, 0x2496FFB4, 0x24FFDC78, 0x24FF78A0), floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)); c.drawCircle(cx, cy, R, p); p.shader = null
                p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = 0xFFC4CAD1.toInt(); c.drawCircle(cx, cy, R - 1f, p); p.style = Paint.Style.FILL
                val lr = size * 0.56f / 2
                p.shader = android.graphics.LinearGradient(0f, cy - lr, 0f, cy + lr, 0xFFE4E7EB.toInt(), 0xFFB8BEC6.toInt(), android.graphics.Shader.TileMode.CLAMP); c.drawCircle(cx, cy, lr, p); p.shader = null
                p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = 0xD9FFFFFF.toInt(); c.drawCircle(cx, cy, lr - 1.5f, p); p.style = Paint.Style.FILL
                val hr = size * 0.15f / 2
                p.color = 0xFF000000.toInt(); c.drawCircle(cx, cy, hr, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = 0xFFECEFF2.toInt(); c.drawCircle(cx, cy, hr - 1.5f, p); p.style = Paint.Style.FILL
            } else {
                label(c, cx, cy, R, 0xFF1A1A1A.toInt())
                val w = 0x00FFFFFF
                p.shader = sweep(cx, cy, intArrayOf(0x38FFFFFF, w, w, 0x33FFFFFF, w, w, 0x38FFFFFF), floatArrayOf(0f, 0.12f, 0.38f, 0.5f, 0.62f, 0.88f, 1f)); c.drawCircle(cx, cy, R, p); p.shader = null
                p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = 0x47FFFFFF; c.drawCircle(cx, cy, R - 1f, p); p.style = Paint.Style.FILL
                val hr = size * 0.27f / 2
                p.shader = android.graphics.RadialGradient(cx, cy, hr, intArrayOf(0xFF000000.toInt(), 0xFF000000.toInt(), 0x8CFFFFFF.toInt(), 0x8CFFFFFF.toInt(), 0x33FFFFFF, 0x33FFFFFF),
                    floatArrayOf(0f, 0.27f, 0.28f, 0.33f, 0.34f, 1f), android.graphics.Shader.TileMode.CLAMP)
                c.drawCircle(cx, cy, hr, p); p.shader = null
            }
            c.restore()
        }

        /** The label (or the printed face): the art cut to a circle, else a plain colour. */
        private fun label(c: Canvas, cx: Float, cy: Float, r: Float, under: Int?) {
            p.style = Paint.Style.FILL
            if (art != null) {
                if (under != null) { p.color = under; c.drawCircle(cx, cy, r, p) }
                c.save(); c.clipPath(Path().apply { addCircle(cx, cy, r, Path.Direction.CW) })
                val sc = maxOf(2 * r / art.width, 2 * r / art.height)
                c.translate(cx - art.width * sc / 2, cy - art.height * sc / 2); c.scale(sc, sc); c.drawBitmap(art, 0f, 0f, p)
                c.restore()
            } else { p.color = under ?: accent; c.drawCircle(cx, cy, r, p) }
        }
    }

    // ------------------------------------------------------------------------------------------------ a camera's or image entity's picture

    class EntityPicture(spec: Map<String, Any?>, ctx: Context, host: PaneView) : PaneWidgets.Base(spec, android.widget.ImageView(ctx), host) {
        private val iv = view as android.widget.ImageView
        private var lastState: Any? = null
        private var lastRev: Any? = null
        private var nextAt = 0L
        private var busy = false

        init { iv.scaleType = if (opts.str("fit") == "cover") android.widget.ImageView.ScaleType.CENTER_CROP else android.widget.ImageView.ScaleType.FIT_CENTER }

        override fun render(now: Long, zone: String?) {
            val entity = host.entityOf(id, "entity") ?: return
            val st = host.io.state(entity)?.get("state")
            val camera = entity.startsWith("camera.")
            val seconds = opts.num("refresh_s") ?: 0.0
            val every = (if (seconds > 0) maxOf(2.0, seconds) else if (camera) 10.0 else 300.0) * 1000
            if (st != lastState) { lastState = st; nextAt = 0L }
            val rev = host.io.pictureRevision(entity)                 // glass_panes.refresh_picture asked for it again
            if (rev != lastRev) { lastRev = rev; nextAt = 0L }
            if (busy || now < nextAt) return
            busy = true; nextAt = now + every.toLong()
            val w = width; val h = (spec.num("h") ?: 1080.0).toInt()
            thread(name = "pane-picture", isDaemon = true) {
                val bmp = pictureUrl(host, entity, w, h)?.let { loadBitmap(it, w, h) }
                view.post { busy = false; if (bmp != null) iv.setImageBitmap(bmp) }
            }
        }
    }
}

/** The heights of the four playing bars (player.css gp-eq has the same ten steps; plain numbers, so it is unit tested). */
object EqBars {
    /** One step of the bars: ten a second. */
    const val STEP_MS = 100L
    const val REST = 0.25f
    // a quarter to full height and back over ten steps, eased (3u^2 - 2u^3) at both ends
    private val RISE = FloatArray(10) { val u = (if (it <= 5) it else 10 - it) / 5f; REST + (1 - REST) * (u * u * (3 - 2 * u)) }
    private val AHEAD = intArrayOf(0, 3, 6, 2)

    /** The height (0 to 1) of [bar] (0 to 3) at [step]. */
    fun level(step: Long, bar: Int): Float = RISE[((step + AHEAD[bar]) % 10).toInt()]
}

/** The sizes a picture is shrunk through on its way to a goal size (PaneMedia.smoothScale; plain numbers, so it is unit tested). */
object Shrink {
    /** Halve while both sides stay at least twice the goal, then one last step to [tw] x [th]; empty when nothing shrinks. */
    fun steps(w: Int, h: Int, tw: Int, th: Int): List<Pair<Int, Int>> {
        if (w <= 0 || h <= 0 || tw <= 0 || th <= 0 || (tw >= w && th >= h)) return emptyList()
        val out = ArrayList<Pair<Int, Int>>()
        var cw = w; var ch = h
        while (cw / 2 >= tw && ch / 2 >= th) { cw /= 2; ch /= 2; out.add(cw to ch) }
        if (cw != tw || ch != th) out.add(tw to th)
        return out
    }

    /**
     * The power-of-two step BitmapFactory decodes a [w] x [h] picture at so that it stays at least [tw] x [th]: a 4000 x 3000 photo
     * shown 600 px wide is decoded at 1000 x 750 (3 MB) instead of in full (48 MB). A goal of 0 or less leaves that side free (only
     * the other one limits); 1 when the picture is already small or neither side has a goal.
     */
    fun sample(w: Int, h: Int, tw: Int, th: Int): Int {
        if (tw <= 0 && th <= 0) return 1
        val gw = maxOf(1, tw); val gh = maxOf(1, th)
        var s = 1
        while (s < (1 shl 20) && w / (s * 2) >= gw && h / (s * 2) >= gh) s *= 2
        return s
    }

    /** [w] x [h] fitted inside a [box] x [box] square, keeping its shape (object-fit: contain), at least 1 x 1. */
    fun contain(w: Int, h: Int, box: Int): Pair<Int, Int> {
        if (w <= 0 || h <= 0) return box to box
        val k = minOf(box.toFloat() / w, box.toFloat() / h)
        return maxOf(1, Math.round(w * k)) to maxOf(1, Math.round(h * k))
    }
}
