package com.nimrod.mirrorkiosk.pane

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * radarmap.js drawn natively: the radar widget's live map (source live_map). NOAA's MRMS radar over Esri's Canvas street map, centred
 * on Home Assistant's home (zone.home), the place names above the rain, a home dot, the radar colour scale and the newest scan's own
 * time; the last hour as a loop while Animate allows (presence by default). The sums are the player's (checked in
 * pane/radarmap.cases.json); the sources, timing and fetching rules too (see radarmap.js).
 *
 * Credit: radar data NOAA/NWS (MRMS); street map Esri, HERE, Garmin, (c) OpenStreetMap contributors.
 */
object PaneRadarMap {
    const val TILE = 256
    private const val R = 6378137.0
    private const val ESRI = "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/"
    private const val OPENGEO = "https://opengeo.ncep.noaa.gov/geoserver/"
    /** radarmap.js CREDIT / creditSize: the street map's credit and its tiny text size (px). */
    const val CREDIT = "Esri, HERE, Garmin, © OpenStreetMap contributors"
    fun creditSize(w: Double, h: Double): Long = maxOf(7L, Math.round(minOf(w, h) * 0.013))
    val BASEMAPS = mapOf("dark" to ("World_Dark_Gray_Base" to "World_Dark_Gray_Reference"), "light" to ("World_Light_Gray_Base" to "World_Light_Gray_Reference"))
    private val REGIONS = listOf(
        "alaska" to doubleArrayOf(51.0, -180.0, 72.0, -129.0), "hawaii" to doubleArrayOf(18.0, -161.0, 23.0, -154.0),
        "carib" to doubleArrayOf(17.0, -68.0, 19.5, -64.0), "guam" to doubleArrayOf(13.0, 144.0, 14.0, 146.0), "conus" to doubleArrayOf(20.0, -130.0, 55.0, -60.0))
    // radarmap.js SCALE: the radar.weather.gov reflectivity colours, light rain to hail
    private val SCALE_COLORS = intArrayOf(0xFF8D817F.toInt(), 0xFF9E9B61.toInt(), 0xFFC2C39C.toInt(), 0xFFB9BEB4.toInt(), 0xFF939BB5.toInt(), 0xFF5C71A6.toInt(),
        0xFF5186B7.toInt(), 0xFF55CDAC.toInt(), 0xFF0ED514.toInt(), 0xFF0B7F0E.toInt(), 0xFF84A005.toInt(), 0xFFEFBD24.toInt(), 0xFFFFB101.toInt(),
        0xFFA60C0D.toInt(), 0xFFF1BAFE.toInt(), 0xFFF775FE.toInt(), 0xFF5B00D3.toInt())
    private val SCALE_STOPS = floatArrayOf(0f, .06f, .12f, .19f, .25f, .31f, .38f, .44f, .5f, .56f, .62f, .69f, .75f, .81f, .88f, .94f, 1f)
    const val LOOP_MINUTES = 60; const val LOOP_STEP = 10

    fun regionFor(lat: Double, lon: Double): String? = REGIONS.firstOrNull { (_, b) -> lat >= b[0] && lat <= b[2] && lon >= b[1] && lon <= b[3] }?.first

    data class Px(val x: Double, val y: Double)
    fun worldPx(lat: Double, lon: Double, z: Int): Px {
        val size = TILE * Math.pow(2.0, z.toDouble()); val s = Math.sin(maxOf(-85.05, minOf(85.05, lat)) * Math.PI / 180)
        return Px((lon + 180) / 360 * size, (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * size)
    }

    data class Tile(val z: Int, val x: Int, val y: Int, val left: Double, val top: Double)
    data class View(val left: Double, val top: Double, val tiles: List<Tile>, val home: Px, val bbox: DoubleArray)
    /** radarmap.js view: the tiles that cover a w x h view centred on lat/lon at zoom z, where home lands, and the view in EPSG:3857 metres. */
    fun view(lat: Double, lon: Double, z: Int, w: Double, h: Double): View {
        val c = worldPx(lat, lon, z); val left = c.x - w / 2; val top = c.y - h / 2; val n = 1 shl z; val size = TILE.toDouble() * n
        val tiles = ArrayList<Tile>()
        for (ty in Math.floor(top / TILE).toInt()..Math.floor((top + h - 1) / TILE).toInt()) {
            if (ty < 0 || ty >= n) continue
            for (tx in Math.floor(left / TILE).toInt()..Math.floor((left + w - 1) / TILE).toInt()) tiles.add(Tile(z, ((tx % n) + n) % n, ty, tx * TILE - left, ty * TILE - top))
        }
        fun m(px: Double) = px / size * 2 * Math.PI * R - Math.PI * R
        return View(left, top, tiles, Px(c.x - left, c.y - top), doubleArrayOf(m(left), -m(top + h), m(left + w), -m(top)))
    }

    fun tileUrl(layer: String, t: Tile) = ESRI + layer + "/MapServer/tile/" + t.z + "/" + t.y + "/" + t.x
    fun radarUrl(region: String, bbox: DoubleArray, w: Int, h: Int) = OPENGEO + "ows?service=WMS&version=1.1.1&request=GetMap&layers=" + region + ":" + region +
        "_bref_qcd&styles=&srs=EPSG:3857&bbox=" + bbox.joinToString(",") { String.format(java.util.Locale.ROOT, "%.1f", it) } + "&width=$w&height=$h&format=image/png&transparent=true"
    fun capabilitiesUrl(region: String) = OPENGEO + region + "/" + region + "_bref_qcd/ows?service=WMS&version=1.3.0&request=GetCapabilities"

    /**
     * A scan time as NOAA's WMS takes it (`time=`): ISO 8601 in UTC, whole seconds, as the listing gives it (2026-11-29T16:16:09Z).
     * Not java.time: the mirror runs Android 6, which doesn't have it (it is only on API 26 and up), so the radar used to get no rain
     * on the mirror at all while the tests, on a desktop Java, passed (Nov 29).
     */
    fun scanTime(ms: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
        .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))

    /** radarmap.js scanTimes: every scan time the listing gives, oldest first (epoch ms). */
    fun scanTimes(xml: String?): List<Long> {
        val m = Regex("<Dimension[^>]*name=\"time\"[^>]*>([^<]*)<").find(xml ?: "") ?: return emptyList()
        return m.groupValues[1].split(",").mapNotNull { PaneFormat.parseIso(it.trim()) }.sorted()
    }

    /** radarmap.js loopScans: the real scan nearest each step back from the newest, oldest first, none twice. */
    fun loopScans(times: List<Long>, minutes: Int = LOOP_MINUTES, step: Int = LOOP_STEP): List<Long> {
        if (times.isEmpty()) return emptyList()
        val newest = times.last(); val out = ArrayList<Long>()
        var back = minutes
        while (back >= 0) {
            val want = newest - back * 60_000L
            var best: Long? = null
            for (t in times) if (t >= want - step * 30_000L && (best == null || Math.abs(t - want) < Math.abs(best - want))) best = t
            if (best != null && best !in out) out.add(best)
            back -= step
        }
        return out
    }

    /** radarmap.js shouldPlay. */
    fun shouldPlay(animate: String?, someoneThere: Boolean?) = animate == "on" || (animate != "off" && someoneThere == true)

    /**
     * The map's pictures kept in the app's cache folder, so showing the pane again is instant: the street map and the place names
     * (put together once from their tiles; they never change for the same place, zoom, size and style) and each radar scan of the
     * last two hours (older ones are deleted, so the folder stays at a few MB). Nothing is fetched in the background: a pane shows
     * what it has kept at once, then fetches only the scans it lacks, as before.
     */
    object Disk {
        private const val KEEP_MS = 2 * 3600_000L
        fun dir(ctx: Context): java.io.File = java.io.File(ctx.cacheDir, "radarmap").apply { mkdirs() }

        /** A short file-name-safe name for a setting key. */
        fun id(key: String): String = java.security.MessageDigest.getInstance("SHA-1").digest(key.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }

        fun load(f: java.io.File): Bitmap? = try { if (f.isFile) android.graphics.BitmapFactory.decodeFile(f.path) else null } catch (e: Throwable) { null }

        /** Save through a temporary file, so a cut write never looks like a picture. */
        fun save(b: Bitmap, f: java.io.File) {
            try {
                val part = java.io.File(f.path + ".part")
                part.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                if (!part.renameTo(f)) part.delete()
            } catch (e: Throwable) { }
        }

        fun scanFile(dir: java.io.File, radarId: String, t: Long) = java.io.File(dir, "scan_" + radarId + "_" + t + ".png")

        /** The kept scans for this view, newest two hours only (older files go). */
        fun scans(dir: java.io.File, radarId: String, now: Long): java.util.TreeMap<Long, Bitmap> {
            val out = java.util.TreeMap<Long, Bitmap>()
            dir.listFiles()?.forEach { f ->
                val n = f.name
                if (!n.startsWith("scan_") || !n.endsWith(".png")) return@forEach
                val t = n.substringAfterLast('_').removeSuffix(".png").toLongOrNull() ?: return@forEach
                if (now - t > KEEP_MS) { f.delete(); return@forEach }
                if (n == "scan_" + radarId + "_" + t + ".png") load(f)?.let { out[t] = it }
            }
            return out
        }
    }

    @Volatile private var listingSaid = false
    private fun text(url: String): String? = try {
        (URL(url).openConnection() as HttpURLConnection).run {
            connectTimeout = 10_000; readTimeout = 15_000; useCaches = false
            if (responseCode !in 200..299) throw java.io.IOException("HTTP $responseCode")
            inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        }
    } catch (e: Exception) {
        // once per run: why NOAA's scan list didn't come (it used to fail with no word at all: a 403 for Android's own client name)
        if (!listingSaid) { listingSaid = true; com.nimrod.mirrorkiosk.Kiosk.log("native", "radar map: NOAA's scan list would not load (" + e.javaClass.simpleName + ": " + (e.message ?: "").take(80) + "); showing the newest scan only") }
        null
    }

    /** The map, the radar and the names, drawn in the widget's frame (rounded, square, circle or none) with its thin edge. */
    class MapView(ctx: Context) : FrameLayout(ctx) {
        var base: Bitmap? = null; var names: Bitmap? = null; var radar: Bitmap? = null
        var home: Px? = null; var dot = 10f; var scale = 0f
        var filter: ColorMatrixColorFilter? = null
        var edge: Int? = null; var radius = 24f; var circle = false
        var credit = true; var creditLight = false
        private val t = Paint(Paint.ANTI_ALIAS_FLAG)
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val e = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f }
        init {
            setWillNotDraw(false)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: android.view.View, o: Outline) {
                    if (circle) o.setOval(0, 0, v.width, v.height) else o.setRoundRect(0, 0, v.width, v.height, minOf(radius, v.width / 2f, v.height / 2f))
                }
            }
            clipToOutline = true
        }
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            p.colorFilter = filter
            base?.let { c.drawBitmap(it, 0f, 0f, p) }
            radar?.let { c.drawBitmap(it, null, RectF(0f, 0f, w, h), p) }
            p.colorFilter = null
            names?.let { c.drawBitmap(it, 0f, 0f, p) }
            home?.let { hp ->
                p.style = Paint.Style.FILL
                p.color = 0x8C000000.toInt(); c.drawCircle(hp.x.toFloat(), hp.y.toFloat(), dot / 2 + maxOf(2f, Math.round(dot / 4).toFloat()), p)
                p.color = 0xFFFFFFFF.toInt(); c.drawCircle(hp.x.toFloat(), hp.y.toFloat(), dot / 2, p)
            }
            if (scale > 0) {
                p.shader = LinearGradient(0f, 0f, w, 0f, SCALE_COLORS, SCALE_STOPS, Shader.TileMode.CLAMP); p.alpha = Math.round(0.85f * 255)
                c.drawRect(0f, 0f, w, scale, p); p.shader = null; p.alpha = 255
            }
            if (credit && base != null) {   // radarmap.js: the street map's tiny credit, bottom left (circle: centred low)
                val fs = creditSize(w.toDouble(), h.toDouble()).toFloat()
                t.textSize = fs; t.color = if (creditLight) 0x73000000 else 0x66FFFFFF
                val tw = t.measureText(CREDIT)
                val x = if (circle) (w - tw) / 2 else Math.round(fs * 0.8f).toFloat()
                val bottom = if (circle) h * 0.84f else h - Math.round(fs * 0.6f)
                c.drawText(CREDIT, x, bottom - t.descent(), t)
            }
            edge?.let { col ->
                e.color = col
                val r = RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f)
                if (circle) c.drawOval(r, e) else if (radius > 0) { val rr = minOf(radius, w / 2, h / 2); c.drawRoundRect(r, rr, rr, e) } else c.drawRect(r, e)
            }
        }
    }

    class LiveMap(spec: Map<String, Any?>, private val ctx: Context, host: PaneView) : PaneWidgets.Base(spec, MapView(ctx), host) {
        private val f = view as MapView
        private var setUp: String? = null
        private var region: String? = null
        private var bbox: DoubleArray? = null
        private var pw = 0; private var ph = 0
        private var radarId = ""                                              // this view's name for its kept scans (Disk)
        private val frames = java.util.TreeMap<Long, Bitmap>()                // scan time -> its picture, kept while it stays in the loop
        private var loop: List<Long> = emptyList()
        private var nextAt = 0L
        private var busy = false
        private var at = 0
        private var shown: Pair<Long, Boolean>? = null                       // the frame's time, and whether it is an older one
        private var built: String? = null
        private var playing = false
        private val step = object : Runnable { override fun run() { advance() } }

        private fun someoneThere(): Boolean? = if (host.io.someoneHere) true else host.io.presenceEntity?.let { id -> host.io.state(id)?.get("state")?.let { it == "on" } }
        private val animate get() = opts.str("animate") ?: "presence"

        override fun render(now: Long, zone: String?) {
            val o = opts
            val frame = o.str("frame") ?: "rounded"
            f.circle = frame == "circle"
            f.radius = if (frame == "rounded") (o.num("radius") ?: 24.0).toFloat() else 0f
            f.edge = if (frame != "none" && o["border"] != false) PaneLook.extra(host.theme).getValue("line") else null
            f.invalidateOutline()
            f.filter = filterOf(o.bool("grayscale"), maxOf(0.0, minOf(80.0, o.num("dim") ?: 20.0)))
            host.io.track(listOfNotNull("zone.home", host.io.presenceEntity))
            val w = width.toDouble().takeIf { it > 0 } ?: return
            val h = spec.num("h")?.takeIf { it > 0 } ?: 600.0
            val homeSt = host.io.state("zone.home")?.get("attributes").obj()
            val lat = homeSt.num("latitude"); val lon = homeSt.num("longitude")
            if (lat == null || lon == null || (lat == 0.0 && lon == 0.0)) { note(if (host.io.hasState("zone.home")) "Radar: Home Assistant has no home location set" else null, frame, zone); return }
            val z = maxOf(3, minOf(10, Math.round(o.num("zoom") ?: 7.0).toInt()))
            val key = listOf(lat, lon, z, w, h, o.str("map")).toString()
            if (key != setUp) {
                setUp = key
                pw = PaneFormat.jsRound(w).toInt(); ph = PaneFormat.jsRound(h).toInt()
                val v = view(lat, lon, z, pw.toDouble(), ph.toDouble())
                region = regionFor(lat, lon); bbox = v.bbox
                f.home = if (o["show_home"] != false) v.home else null
                f.dot = maxOf(10f, Math.round(minOf(pw, ph) * 0.022f).toFloat())
                f.scale = if (o["show_scale"] != false && region != null) maxOf(4f, Math.round(ph * 0.012f).toFloat()) else 0f
                frames.clear(); loop = emptyList(); nextAt = 0L
                val style = BASEMAPS[o.str("map")] ?: BASEMAPS.getValue("dark")
                f.base = null; f.names = null; f.creditLight = o.str("map") == "light"
                val reg0 = region; val box0 = bbox
                radarId = Disk.id(listOf(reg0, box0?.toList(), pw, ph).toString())
                val rid = radarId
                val mapId = Disk.id(key + "|" + style?.first + "|" + style?.second)
                thread(name = "pane-radarmap-tiles", isDaemon = true) {
                    val dir = Disk.dir(ctx)
                    // what this pane kept last time: the map and names, and the scans of the last two hours, shown straight away
                    val keptMap = if (style != null) Disk.load(java.io.File(dir, "map_$mapId.png")) else null
                    val keptNames = if (style != null) Disk.load(java.io.File(dir, "names_$mapId.png")) else null
                    val keptScans = if (reg0 != null) Disk.scans(dir, rid, com.nimrod.mirrorkiosk.ClockFix.now()) else java.util.TreeMap()
                    view.post {
                        if (setUp != key) { keptScans.values.forEach { it.recycle() }; return@post }
                        if (keptMap != null && keptNames != null) { f.base = keptMap; f.names = keptNames }
                        if (frames.isEmpty() && keptScans.isNotEmpty()) { frames.putAll(keptScans); loop = keptScans.keys.toList(); advance() }
                        f.invalidate()
                    }
                    if (style == null || (keptMap != null && keptNames != null)) return@thread
                    // the map and the names, each put together once from its tiles (they never change), then kept
                    fun layer(name: String, file: String): Bitmap? = try {
                        val b = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888); val c = Canvas(b)
                        var all = true
                        for (t in v.tiles) PaneMedia.loadBitmap(tileUrl(name, t), TILE, TILE)?.let { c.drawBitmap(it, t.left.toFloat(), t.top.toFloat(), null); it.recycle() } ?: run { all = false }
                        if (all) Disk.save(b, java.io.File(dir, file))
                        b
                    } catch (e: OutOfMemoryError) { null }
                    val b = layer(style.first, "map_$mapId.png"); val n = layer(style.second, "names_$mapId.png")
                    view.post { if (setUp == key) { f.base = b; f.names = n; f.invalidate() } }
                }
            }
            if (region == null) { note("NOAA radar covers the United States only", frame, zone); return }
            labels(frame, zone)
            if (!playing) { playing = true; view.postDelayed(step, 500) }
            if (busy || now < nextAt) return
            busy = true; nextAt = now + (PaneRadar.radarEvery(null, o["refresh_s"]) * 1000).toLong()
            val reg = region!!; val box = bbox!!; val play = PaneRadarMap.shouldPlay(animate, someoneThere()) && !host.resting; val anim = animate
            val rid = radarId; val have = HashSet(frames.keys)
            thread(name = "pane-radarmap", isDaemon = true) {
                val got = HashMap<Long, Bitmap>()
                var want: List<Long> = emptyList()
                try {
                    val times = scanTimes(text(capabilitiesUrl(reg)))
                    val dir = Disk.dir(ctx)
                    if (times.isEmpty()) {
                        // no scan list: NOAA's newest picture still comes without a time (no loop, and the time shown is when it came)
                        val t = com.nimrod.mirrorkiosk.ClockFix.now() / 60_000L * 60_000L
                        PaneMedia.loadBitmap(radarUrl(reg, box, pw, ph), pw, ph)?.let { got[t] = it; want = listOf(t) }
                    } else {
                        want = if (anim == "off") times.takeLast(1) else loopScans(times)
                        // what the loop lacks: all of it while it plays, else only the newest (nobody there, or animate off: no extra calls)
                        for (t in (if (play) want else want.takeLast(1)).reversed()) if (t !in have)
                            PaneMedia.loadBitmap(radarUrl(reg, box, pw, ph) + "&time=" + scanTime(t), pw, ph)?.let { got[t] = it; Disk.save(it, Disk.scanFile(dir, rid, t)) }
                    }
                } catch (e: Throwable) {
                    // never leave the radar stuck "busy": say why in the diary, and ask again at the next turn
                    if (e is OutOfMemoryError) want = emptyList()
                    com.nimrod.mirrorkiosk.Kiosk.log("native", "radar map: getting the rain failed (" + e.javaClass.simpleName + ")")
                }
                view.post {
                    busy = false
                    if (want.isEmpty()) { if (frames.isEmpty()) nextAt = minOf(nextAt, com.nimrod.mirrorkiosk.ClockFix.now() + 30_000L); return@post }
                    frames.keys.filter { it !in want }.forEach { t -> frames.remove(t)?.recycle(); Disk.scanFile(Disk.dir(ctx), rid, t).delete() }
                    frames.putAll(got); loop = want
                    advance()
                }
            }
        }

        /** One step of the loop: the next frame while it plays (the newest held 2 s), else the newest scan, still. */
        private fun advance() {
            view.removeCallbacks(step)
            if (!view.isAttachedToWindow) { playing = false; return }
            if (!view.isShown) { view.postDelayed(step, 3000); return }      // hidden in the keep-alive cache: wait, frames and all
            val have = loop.filter { frames.containsKey(it) }
            if (have.isEmpty()) { view.postDelayed(step, 3000); return }
            val play = shouldPlay(animate, someoneThere()) && !host.resting         // dark: the newest scan, still
            if (play && have.size < loop.size && !busy) nextAt = 0L                // someone walked up: the next tick fetches the rest
            if (!play || have.size < 2) { at = have.size - 1; showFrame(have[at], true); view.postDelayed(step, 3000); return }
            at = (at + 1) % have.size
            showFrame(have[at], at == have.size - 1)
            view.postDelayed(step, if (at == have.size - 1) 2000L else 500L)
        }

        private fun showFrame(t: Long, newest: Boolean) {
            f.radar = frames[t]; f.invalidate()
            if (shown != (t to !newest)) { shown = t to !newest; labels(opts.str("frame") ?: "rounded", host.io.zone) }
        }

        private fun note(text: String?, frame: String, zone: String?) {
            val key = "note:" + text
            if (key == built) return
            built = key
            f.removeAllViews()
            if (text == null) return
            val size = style.num("size")?.takeIf { it != 0.0 } ?: 22.0
            val tv = PaneWidgets.text(ctx, host, style, Math.max(12, PaneFormat.jsRound(size * 0.8).toInt()).toFloat(), color("dim"), lh, "center")
            tv.text = text; tv.gravity = Gravity.CENTER
            val pad = Math.round(tv.textSize); tv.setPadding(pad, pad, pad, pad)
            f.addView(tv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        /** The label and time corners, as the radar widget draws them (fun.js radar: an older loop frame shows just its time). */
        private fun labels(frame: String, zone: String?) {
            val o = opts
            val size = style.num("size")?.takeIf { it != 0.0 } ?: 22.0
            val s = shown
            val updated = if (o["show_updated"] == false || s == null) null else (if (s.second) "" else (o.str("updated_text") ?: "Updated") + " ") + PaneFormat.ampm(s.first, zone)
            val key = listOf(frame, o.str("label"), updated, style, fg).toString()
            if (key == built) return
            built = key
            f.removeAllViews()
            val fs = Math.max(12, PaneFormat.jsRound(size * 0.75).toInt()).toFloat()
            val h = spec.num("h") ?: 600.0
            fun label(text: String, top: Boolean) {
                val tv = android.widget.TextView(ctx)
                tv.includeFontPadding = false
                tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, fs)
                tv.typeface = host.typefaceFor(style).first
                tv.setTextColor(color("dim")); tv.letterSpacing = 0.1f
                tv.setSingleLine(true); tv.setAllCaps(true); tv.text = text
                val fm = tv.paint.fontMetrics
                val half = (lh * fs - (fm.descent - fm.ascent)) / 2
                val v = Math.round(fs * 0.15f + half); val hp = Math.round(fs * 0.55f)
                tv.setPadding(hp, v, hp, v)
                tv.background = GradientDrawable().apply { setColor(0x8C000000.toInt()); cornerRadius = fs }
                val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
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

        /** grayscale(1) contrast(1.25) brightness(1 - dim%), as the radar widget. */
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
    }
}
