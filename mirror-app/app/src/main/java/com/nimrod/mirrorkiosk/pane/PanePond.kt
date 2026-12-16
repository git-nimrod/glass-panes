package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.concurrent.thread

/**
 * fun.js's art pond drawn natively: cut-outs (the built-in Monet water lilies, or the person's own uploads) arranged in floating groups,
 * flowers on top and grass along the bottom, a new arrangement each day. The arrangement is the player's own pondLayout, ported exactly
 * and checked against it in pane/fun.cases.json; one view draws every picture in the player's stacking order.
 */
object PanePond {
    data class Piece(val id: String, val role: String, val w: Double, val h: Double, val url: String? = null)
    data class Placed(val id: String, val x: Int, val bottom: Int, val w: Int, val h: Int, val z: Int, val opacity: Double)

    /** The widest the pond draws a piece: a base is at most 0.48 of a group (groups are at most ~1236 px at size 600), an edge ~325. */
    const val PIECE_PX = 640

    private fun round(v: Double) = Math.floor(v + 0.5).toInt()
    private fun fixed2(v: Double) = Math.round(v * 100) / 100.0

    private class Item(val id: String, val w: Double, val h: Double, var x: Double, var y: Double, val top: Boolean = false)
    private class Box(val l: Int, val t: Double, val w: Double, val h: Double)

    /** fun.js pondLayout: where every piece goes in a W x H box (x from the left, bottom up from the bottom edge). */
    fun pondLayout(pieces: List<Piece?>, o: Map<String, Any?>, W: Double, H: Double, seed: String): List<Placed> {
        val R = PaneFun.rng(seed); val out = ArrayList<Placed>()
        fun ok(p: Piece?) = p != null && p.id.isNotEmpty() && p.w > 0 && p.h > 0
        fun role(r: String) = pieces.filter { ok(it) && it!!.role == r }.map { it!! }
        fun <T> shuffle(a: MutableList<T>): MutableList<T> { for (i in a.size - 1 downTo 1) { val j = Math.floor(R() * (i + 1)).toInt(); val t = a[i]; a[i] = a[j]; a[j] = t }; return a }
        fun <T> pick(a: List<T>) = a[Math.floor(R() * a.size).toInt()]
        fun lim(v: Any?, d: Double, lo: Double, hi: Double) = maxOf(lo, minOf(hi, (v as? Double) ?: d))
        var bases = role("base"); var accents = role("accent")
        if (bases.isEmpty()) { bases = accents; accents = emptyList() }
        val edges = shuffle(role("edge").toMutableList())
        val nc = lim(o["clusters"], 5.0, 0.0, 12.0); val per = lim(o["per_cluster"], 5.0, 1.0, 8.0)
        val nAcc = lim(o["accents"], 2.0, 0.0, 4.0); val nEdge = lim(o["edge"], 3.0, 0.0, 12.0)
        val scale = lim(o["size"], 240.0, 60.0, 600.0) / 240; val depth = o["depth"] != false
        val taken = ArrayList<Box>(); val GAP = 10
        fun free(b: Box) = taken.none { q -> b.l < q.l + q.w + GAP && b.l + b.w + GAP > q.l && b.t < q.t + q.h + GAP && b.t + b.h + GAP > q.t }
        class Group(val list: List<Item>, val w: Double, val h: Double)
        fun group(cw: Double, np: Int, nf: Int): Group {
            val rx = cw * 0.5; val ry = cw * 0.13; val items = ArrayList<Item>()
            for (i in 0 until np) {
                val a = (i.toDouble() / np) * 6.283 + R() * 0.9; val r = 0.35 + R() * 0.65
                val b = pick(bases); val pw = cw * (0.28 + R() * 0.2); val ph = pw * b.h / b.w
                items.add(Item(b.id, pw, ph, rx + Math.cos(a) * r * (rx - pw * 0.45) - pw / 2, ry + Math.sin(a) * r * ry - ph / 2))
            }
            val sorted = items.sortedBy { it.y }                     // lower = nearer = drawn later (on top); stable like Array.sort
            val list = ArrayList(sorted)
            if (accents.isNotEmpty()) {
                val tops = shuffle(ArrayList(sorted))
                for (i in 0 until minOf(nf, tops.size)) {
                    val p = tops[i]; val f = pick(accents); val fw = minOf(p.w * (0.34 + R() * 0.16), 70 + cw * 0.1); val fh = fw * f.h / f.w
                    val x = p.x + maxOf(0.0, minOf(p.w - fw, (p.w - fw) / 2 + (R() - 0.5) * p.w * 0.5))
                    val y = p.y + p.h * (0.3 + R() * 0.12)
                    list.add(Item(f.id, fw, fh, x, y, top = true))
                }
            }
            val minX = list.minOf { it.x }; val minY = list.minOf { it.y }
            list.forEach { it.x -= minX; it.y -= minY }
            return Group(list, list.maxOf { it.x + it.w }, list.maxOf { it.y + it.h })
        }
        if (bases.isNotEmpty() && nc > 0) {
            val depths = ArrayList<Double>()
            for (i in 0 until Math.ceil(nc).toInt()) depths.add(if (depth) (i + R() * 0.9) / nc else 0.6)
            for (d in shuffle(depths)) {
                for (k in 0 until 150) {
                    val cw = round((240 + 190 * d) * scale * (0.9 + R() * 0.25) * (if (k > 80) 0.8 else 1.0)).toDouble()
                    val np = maxOf(minOf(2.0, per), PaneFormat.jsRound(per * (0.55 + R() * 0.45)).toDouble()).toInt()
                    val nf = maxOf(if (nAcc != 0.0) 1.0 else 0.0, PaneFormat.jsRound(nAcc * (0.5 + R() * 0.7)).toDouble()).toInt()
                    val g = group(cw, np, nf)
                    if (g.h > H - 6 || g.w > W) continue
                    val bottom = round((1 - d) * (H - g.h - 12) + R() * 10 + 6)
                    val b = Box(round(R() * (W - g.w)), H - bottom - g.h, g.w, g.h)
                    if (!free(b)) continue
                    taken.add(b)
                    val op = if (depth) fixed2(0.6 + 0.4 * d) else 1.0; val z0 = 2 + round(d * 10) * 12
                    g.list.forEachIndexed { i, p -> out.add(Placed(p.id, round(b.l + p.x), round(bottom + p.y), round(p.w), round(p.h), z0 + i + (if (p.top) 40 else 0), op)) }
                    break
                }
            }
        }
        // edge pieces go into whatever gaps the groups left, standing on the bottom edge
        var i = 0
        while (i < minOf(nEdge, edges.size * 3.0)) {
            val e = edges[i % edges.size]; val w = round((80 + R() * 50) * scale); val h = round(w * e.h / e.w)
            i++
            if (h > H) continue
            for (k in 0 until 40) {
                val b = Box(round(R() * maxOf(0.0, W - w)), H - h, w.toDouble(), h.toDouble())
                if (free(b)) { taken.add(b); out.add(Placed(e.id, b.l, 0, w, h, 1, 1.0)); break }
            }
        }
        return out
    }

    private val KIND_ROLE = mapOf("pad" to "base", "flower" to "accent", "grass" to "edge")

    /** The built-in set's pieces from its sizes.json ({ name: [width, height, kind] }). */
    fun setPieces(sizes: Map<String, Any?>, base: String): List<Piece> = sizes.entries.mapNotNull { (name, v) ->
        val l = v.list(); val role = KIND_ROLE[l.getOrNull(2) as? String] ?: return@mapNotNull null
        Piece(name, role, l[0] as Double, l[1] as Double, "$base$name.png")
    }

    /** Every placed picture, lowest z first (ties in the order they were placed, like the browser), each at its own opacity. */
    class PondView(ctx: Context) : View(ctx) {
        var placed: List<Placed> = emptyList()
        var pictures: Map<String, Bitmap> = emptyMap()
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val r = RectF()
        override fun onDraw(c: Canvas) {
            c.save(); c.clipRect(0, 0, width, height)                       // overflow: hidden
            for (q in placed.withIndex().sortedWith(compareBy({ it.value.z }, { it.index })).map { it.value }) {
                val b = pictures[q.id] ?: continue
                p.alpha = Math.round(q.opacity * 255).toInt()
                r.set(q.x.toFloat(), (height - q.bottom - q.h).toFloat(), (q.x + q.w).toFloat(), (height - q.bottom).toFloat())
                c.drawBitmap(b, null, r, p)
            }
            c.restore()
        }
    }

    class Pond(spec: Map<String, Any?>, private val ctx: Context, host: PaneView) : PaneWidgets.Base(spec, FrameLayout(ctx), host) {
        private val box = view as FrameLayout
        private val pond = PondView(ctx)
        private var pieces: List<Piece>? = null
        private var pictures: Map<String, Bitmap> = emptyMap()
        private var loading = false
        private var loadedAt = 0L
        private var day: String? = null
        private var empty = false

        init { box.addView(pond, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }

        private val own get() = opts.str("set") == "own"
        private val list: List<Map<String, Any?>> get() =
            if (own) opts["pieces"].list().mapNotNull { (it as? Map<*, *>)?.let { m -> @Suppress("UNCHECKED_CAST") (m as Map<String, Any?>) } }.filter { it.str("media") != null }.take(40) else emptyList()

        override fun render(now: Long, zone: String?) {
            if (own && list.isEmpty()) { showEmpty(); return }
            // your own pictures' signed links expire after some days: fresh ones every 6 hours (used at the next redraw)
            if (own && pieces != null && now - loadedAt > 6 * 3600000L) pieces = null
            val p = pieces
            if (p == null) { load(now); return }
            val d = if (opts.str("change") == "never") "" else PaneFun.today(zone)
            if (d == day) return
            day = d
            val W = width.toDouble().takeIf { it > 0 } ?: 1000.0; val H = spec.num("h")?.takeIf { it > 0 } ?: 300.0
            pond.placed = pondLayout(p, opts, W, H, "pond" + host.paneId + id + d)
            pond.pictures = pictures
            pond.invalidate()
        }

        private fun showEmpty() {
            if (empty) return
            empty = true
            val size = style.num("size")?.takeIf { it != 0.0 } ?: 22.0
            val tv = PaneWidgets.text(ctx, host, style, Math.max(12, PaneFormat.jsRound(size * 0.8).toInt()).toFloat(), color("dim"), lh, "center")
            tv.text = "Art pond: add your own cut-out pictures in the builder"
            tv.gravity = Gravity.CENTER
            val pad = Math.round(tv.textSize); tv.setPadding(pad, pad, pad, pad)
            box.addView(tv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        private fun bytes(url: String): ByteArray? = try { PaneMedia.fetch(url) } catch (e: Exception) { null }

        /**
         * A piece's picture, decoded no wider than the pond ever draws it ([PIECE_PX]), with its own size for the layout (the player
         * arranges by the file's natural size). Your own uploads are often full camera photos: 40 of those decoded in full would not
         * fit in the mirror's memory at all.
         */
        private fun picture(bytes: ByteArray): Pair<Bitmap, Pair<Int, Int>>? {
            val size = PaneMedia.size(bytes) ?: return null
            val b = PaneMedia.decode(bytes, PIECE_PX, 0) ?: return null
            return b to size
        }

        /** The pieces and their pictures, fetched once (each is decoded once, at most [PIECE_PX] wide, and drawn at every size it is used). */
        private fun load(now: Long) {
            if (loading) return
            loading = true
            val mine = own; val wanted = list
            thread(name = "pane-pond", isDaemon = true) {
                val pics = HashMap<String, Bitmap>()
                val got = ArrayList<Piece>()
                try {
                    if (mine) {
                        for (m in wanted) {
                            val id = m.str("media")!!
                            val url = host.io.mediaUrl(id) ?: continue
                            val (b, size) = bytes(url)?.let { picture(it) } ?: continue
                            pics[id] = b; got.add(Piece(id, m.str("role") ?: "base", size.first.toDouble(), size.second.toDouble(), url))
                        }
                    } else {
                        val base = host.io.absolute("/glass_panes/player/art/monet-lilies/")
                        val sizes = bytes(base + "sizes.json")?.let { Json.parse(it.toString(Charsets.UTF_8)).obj() } ?: emptyMap()
                        // the arrangement uses every piece the set lists, like the player; a picture that fails to load just isn't drawn
                        for (p in setPieces(sizes, base)) { got.add(p); bytes(p.url!!)?.let { picture(it) }?.let { pics[p.id] = it.first } }
                    }
                } catch (e: OutOfMemoryError) { pics.clear(); got.clear() }
                view.post {
                    loading = false; loadedAt = now
                    pieces = got; pictures = pics; day = null
                    render(com.nimrod.mirrorkiosk.ClockFix.now(), host.io.zone)
                }
            }
        }
    }
}
