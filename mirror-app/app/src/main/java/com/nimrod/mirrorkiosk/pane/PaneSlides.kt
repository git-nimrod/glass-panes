package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Bitmap
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.concurrent.thread

/**
 * widgets.js slideshow drawn natively: the photos of a Home Assistant media folder (copies the integration has shrunk to the widget's
 * size), one at a time, every interval_s seconds, fading over 1.2 s (or not), each photo once before any repeats (slideOrder).
 * Only the photo showing and the one coming are kept, however big the folder.
 */
object PaneSlides {
    /** widgets.js slideOrder: every photo once (shuffled or in order), and a new round never starts with the one just shown. */
    fun slideOrder(count: Int, shuffle: Boolean, last: Int, random: () -> Double = Math::random): IntArray {
        val order = IntArray(count) { it }
        if (shuffle) for (i in count - 1 downTo 1) { val j = Math.floor(random() * (i + 1)).toInt(); val t = order[i]; order[i] = order[j]; order[j] = t }
        if (count > 1 && order[0] == last) { val t = order[0]; order[0] = order[1]; order[1] = t }
        return order
    }

    class Slideshow(spec: Map<String, Any?>, private val ctx: Context, host: PaneView) : PaneWidgets.Base(spec, FrameLayout(ctx), host) {
        private val box = view as FrameLayout
        private val layers = List(2) { ImageView(ctx).apply { alpha = 0f } }
        private val note = PaneView.CssTextView(ctx)
        private var items: List<String> = emptyList()
        private var order = IntArray(0); private var pos = 0; private var front = -1; private var last = -1
        private var busy = false; private var errors = 0
        private var nextAt = 0L; private var relistAt = 0L; private var listing = false

        init {
            box.clipChildren = true
            layers.forEach { box.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
        }

        private val W get() = width.takeIf { it > 0 } ?: 1080
        private val H get() = (spec.num("h") ?: 1920.0).toInt()

        override fun render(now: Long, zone: String?) {
            val o = opts
            val folder = o.str("folder") ?: return
            val fit = if (o.str("fit") == "cover") ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
            layers.forEach { it.scaleType = fit }
            if (!listing && now >= relistAt) relist(folder, o.str("photo"))
            val seconds = minOf(maxOf((o["interval_s"] as? Double) ?: 60.0, 5.0), 86400.0)
            if (items.isNotEmpty() && now >= nextAt) { nextAt = now + (seconds * 1000).toLong(); next(false) }
        }

        private fun relist(folder: String, photo: String?) {
            listing = true; relistAt = com.nimrod.mirrorkiosk.ClockFix.now() + 30 * 60_000L
            thread(name = "pane-slides", isDaemon = true) {
                val r = try {
                    host.io.get("/api/glass_panes/slideshow?folder=" + java.net.URLEncoder.encode(folder, "UTF-8") + "&w=$W&h=$H" +
                        (if (photo != null) "&name=" + java.net.URLEncoder.encode(photo, "UTF-8") else "")).obj()
                } catch (e: Exception) { mapOf("problem" to "unavailable") }
                val got = r["items"].list().mapNotNull { (it as? String)?.let { u -> host.io.absolute(u) } }
                view.post {
                    listing = false
                    val changed = got.size != items.size
                    items = got
                    if (changed || order.isEmpty()) { order = slideOrder(items.size, opts["shuffle"] != false, last); pos = 0 }
                    say(when (r.str("problem")) { "folder_not_found" -> "Folder not found"; "photo_not_found" -> "Photo not found"; null -> if (items.isEmpty()) "No photos in this folder" else ""; else -> "Photos unavailable" })
                    if (front < 0) { nextAt = 0L; render(com.nimrod.mirrorkiosk.ClockFix.now(), host.io.zone) }
                }
            }
        }

        private fun say(t: String) {
            if (t.isEmpty()) { box.removeView(note); return }
            note.text = t; note.setTextColor(color("dim")); note.textSize = 0f
            note.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, S); note.typeface = host.typefaceFor(style).first; note.cssLines(lh)
            if (note.parent == null) box.addView(note, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        private fun next(again: Boolean) {
            if (busy || items.isEmpty()) return
            if (items.size == 1 && front >= 0 && !again) return
            if (pos >= order.size) { order = slideOrder(items.size, opts["shuffle"] != false, last); pos = 0 }
            val idx = order[pos++]; val target = if (front < 0) 0 else 1 - front; val layer = layers[target]
            busy = true
            val url = items[idx]
            thread(name = "pane-slide", isDaemon = true) {
                val bmp: Bitmap? = PaneMedia.loadBitmap(url, W, H)
                view.post {
                    busy = false
                    if (bmp == null) {
                        // three bad pictures in a row: the addresses may have expired, so ask for new ones a minute later
                        if (++errors < 3) next(true) else { errors = 0; relistAt = com.nimrod.mirrorkiosk.ClockFix.now() + 60_000L }
                        return@post
                    }
                    val old = if (front < 0) null else layers[front]
                    layer.setImageBitmap(bmp); layer.bringToFront()
                    val fade = opts["fade"] != false
                    if (fade) layer.animate().alpha(1f).setDuration(1200).start() else layer.alpha = 1f
                    old?.let { o -> if (fade) o.animate().alpha(0f).setDuration(1200).withEndAction { if (o !== layers[front]) o.setImageDrawable(null) }.start() else { o.alpha = 0f; o.setImageDrawable(null) } }
                    front = target; last = idx; errors = 0
                    if (note.parent != null) note.bringToFront()
                }
            }
        }
    }
}
