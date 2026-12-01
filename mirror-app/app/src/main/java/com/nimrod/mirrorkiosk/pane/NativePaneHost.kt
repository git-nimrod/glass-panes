package com.nimrod.mirrorkiosk.pane

import android.view.View
import android.widget.FrameLayout
import com.nimrod.mirrorkiosk.BootTimeline
import com.nimrod.mirrorkiosk.Kiosk
import java.net.URI

/**
 * The native renderer in the Mirror Kiosk app (switch "renderer"; the default from app 1.0.0). It shows the display's pane with
 * PaneView, without the browser engine; a widget the native code can't draw exactly goes in a small browser box over its spot
 * (PaneIsland), so only that widget costs the browser. A pane that can't be shown this way at all (a pane setting, or a widget that
 * can't go in a box) is handed to the web player ([toWeb]) for that pane only: the native side keeps following the display's pane and
 * takes the screen back ([toNative], which closes the browser page and frees its memory) as soon as a pane it can draw comes. Before
 * app 1.0 one such pane sent the whole run to the browser, and on a busy swipe list memory ran out (Nov 29 stress test).
 * It reports the same signals as the web page (loaded, alive), so the app's watchdog treats it like a page that is working.
 */
class NativePaneHost(
    private val root: FrameLayout,
    private val pageUrl: String,
    token: String,
    private val onShown: () -> Unit,
    private val toWeb: (why: String) -> Unit,
    private val toNative: () -> Unit,
) : PaneClient.Callbacks {
    private val ctx = root.context
    private val displayId: String = displayOf(pageUrl) ?: throw IllegalArgumentException("the page address names no display")
    private val haBase = originOf(pageUrl)
    private val token = token
    private val client = PaneClient(haBase, token, displayId, this)
    @Volatile var active = true; private set
    /** True while the web player shows the current pane (one this renderer can't draw); the client still follows the display. */
    @Volatile var parked = false; private set
    /** Drawing the screen now: running and not handed to the web player. */
    val drawing: Boolean get() = active && !parked
    @Volatile var status = "starting"; private set
    private val io = object : PaneView.Io {
        override fun mediaUrl(id: String) = client.mediaUrl(id)
        override fun absolute(path: String) = client.absolute(path)
        override val zone: String? get() = client.display.str("timezone")?.takeIf { it.isNotBlank() } ?: client.display.str("ha_timezone")
        override fun state(entityId: String) = client.state(entityId)
        override fun hasState(entityId: String) = client.has(entityId)
        override val presenceEntity: String? get() = client.display["entities"].obj().str("someone_there")
        override val someoneHere: Boolean get() =
            com.nimrod.mirrorkiosk.Presence.present || com.nimrod.mirrorkiosk.Gestures.lastMs.let { it != 0L && Kiosk.mono() - it < 5 * 60_000L }
        override val fonts: PaneFonts? get() = client.fonts
        override fun track(ids: Collection<String>) = client.track(ids)
        override fun calendar(id: String, startMs: Long, endMs: Long) = client.calendar(id, startMs, endMs)
        override fun service(domain: String, name: String, data: Map<String, Any?>) = client.service(domain, name, data)
        override fun get(path: String) = client.get(path)
        override fun fontFile(name: String): java.io.File? = fontDir()?.let { java.io.File(it, name) }?.takeIf { it.isFile }
        override fun cameraLogin(): Pair<String, String>? = haBase to token
        override fun islandUrl(paneId: String, widgetId: String): String? = PaneIsland.url(pageUrl, paneId, widgetId, token)
    }

    /**
     * Keep-alive view cache (as Glassworks' Vitro keeps the views it built and only shows or hides them): the pane on screen and up
     * to [KEEP] - 1 recent ones stay built and hidden, so swiping back shows them at once, a dashboard already fitted and a radar
     * with its pictures. The key is the pane's id with its JSON and bindings, so an edited pane is built again. Panes with a video,
     * a camera or a browser box are never kept (they hold a decoder, a stream or a browser). Dropped when memory runs low ([trim]).
     */
    private val kept = LinkedHashMap<String, PaneView>()
    private var view: PaneView = makeView()
    private var still = false

    private fun makeView(): PaneView = PaneView(ctx, io).also { v ->
        // posted: it can come in the middle of drawing the pane, which park() takes apart
        v.onUnsupported = { why -> Kiosk.main.post { if (v === view) park("pane '" + Kiosk.shownPane + "' needs the web player: " + why) } }
        v.visibility = View.INVISIBLE
        root.addView(v, 1, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun dispose(v: PaneView) { try { v.clear() } catch (e: Exception) { }; root.removeView(v) }

    /** Off the screen: kept views pause (their views and pictures stay), any other is taken apart. */
    private fun retire(v: PaneView) {
        v.visibility = View.INVISIBLE
        if (kept.containsValue(v)) v.pause() else dispose(v)
    }

    /** Memory is low (or the browser needs it): take apart every hidden kept pane. Main thread. */
    fun trim(why: String) {
        val hidden = kept.entries.filter { it.value !== view }
        if (hidden.isEmpty()) return
        hidden.forEach { kept.remove(it.key); dispose(it.value) }
        Kiosk.log("native", "let go of " + hidden.size + " kept pane(s): " + why)
    }

    /** Where the fonts of the current font list are kept (one folder per list; older folders are removed). */
    private fun fontDir(): java.io.File? {
        val f = client.fonts ?: return null
        return java.io.File(ctx.filesDir, "pane-fonts/" + f.version)
    }

    /** Fetch the font files [pane] draws with that are not here yet (on the client's thread). null = ready, else the reason not. */
    private fun fetchFonts(pane: Map<String, Any?>): String? {
        val fonts = client.fonts ?: return null
        val dir = fontDir() ?: return null
        // the style's own weight must be here; the font's other common weights are fetched too, best effort, because a widget may draw a
        // line lighter or bolder than its style (a countdown's label, a person's status). Only a missing needed file stops the pane.
        val styles = pane["widgets"].list().map { it.obj() }.flatMap { NativeSupport.fontsOf(it) }
        val needed = styles.mapNotNull { st ->
            val weight = (st["weight"] as? Double)?.toInt() ?: (st["weight"] as? String)?.toIntOrNull() ?: 400
            fonts.resolve(st.str("font"), weight, st.bool("italic")).file
        }.toSet()
        val extra = styles.flatMap { st -> COMMON_WEIGHTS.mapNotNull { fonts.resolve(st.str("font"), it, st.bool("italic")).file } }.toSet() - needed
        val wanted = needed + extra
        if (wanted.isEmpty()) return null
        if (!dir.isDirectory) {
            dir.parentFile?.listFiles()?.forEach { old -> if (old != dir) old.deleteRecursively() }
            dir.mkdirs()
        }
        for (file in wanted) {
            val dest = java.io.File(dir, file)
            if (dest.isFile) continue
            Kiosk.log("native", "fetching font $file")
            try { client.download("/glass_panes/player/fonts/native/" + file, dest) } catch (e: Exception) {
                if (file in needed) return "could not fetch the font $file (" + e.javaClass.simpleName + ")"
                Kiosk.log("native", "font $file not fetched (" + e.javaClass.simpleName + "): next time")
            }
        }
        return null
    }
    private val alive = object : Runnable {
        override fun run() { if (!drawing) return; Kiosk.lastAliveMs = Kiosk.mono(); Kiosk.main.postDelayed(this, 10_000) }
    }

    init {
        Kiosk.log("native", "starting for display " + displayId)
        Kiosk.loadStartedMs = Kiosk.mono()
        client.start()
    }

    override fun onPane(pane: Map<String, Any?>, bindings: Map<String, Any?>, display: Map<String, Any?>) {
        val why = NativeSupport.paneProblem(pane, client.fonts) ?: fetchFonts(pane)
        val boxes = if (why == null) NativeSupport.islands(pane, client.fonts) else emptyMap()
        Kiosk.main.post {
            if (!active) return@post
            if (why != null) { Kiosk.shownPane = pane.str("id") ?: ""; park("pane '" + Kiosk.shownPane + "' needs the web player: " + why); return@post }
            if (parked) {                          // back from the web player: close its page first, so its memory is free before we draw
                parked = false
                Kiosk.log("native", "native again for " + (pane.str("id") ?: "?"))
                toNative()
            }
            val key = (pane.str("id") ?: "") + "|" + pane.hashCode() + "|" + bindings.hashCode()
            val keep = boxes.isEmpty() && pane["widgets"].list().none { it.obj().str("type") in UNKEPT }
            var built: PaneView? = null
            try {
                // an edited pane: its older builds go (the one on screen is retired below, as it is no longer kept)
                kept.keys.filter { it != key && it.startsWith((pane.str("id") ?: "") + "|") }.forEach { k -> kept.remove(k)?.let { if (it !== view) dispose(it) } }
                val hit = kept.remove(key)                       // taken out and put back last: the most recently shown
                val next = if (hit != null) hit.also { built = it; Kiosk.log("native", "showing kept " + (pane.str("id") ?: "?")); it.resume() }
                    else makeView().also { built = it; Kiosk.log("native", "drawing " + (pane.str("id") ?: "?")); it.show(pane, bindings) }
                if (keep) kept[key] = next
                if (next !== view) retire(view)
                view = next
                view.setStill(still)
                while (kept.count { it.value !== view } > KEEP - 1) kept.entries.first { it.value !== view }.let { kept.remove(it.key); dispose(it.value) }
                // pictures live in the app's own heap on Android 6: a hidden radar or photo pane can hold tens of MB whatever the count says
                Runtime.getRuntime().let { if (it.totalMemory() - it.freeMemory() > it.maxMemory() / 2) trim("the app's heap is over half full") }
            } catch (e: Throwable) {
                built?.let { if (it !== view) dispose(it) }
                if (e is OutOfMemoryError) { trim("out of memory while drawing"); throw e }
                // a native drawing bug (or a call this Android version lacks) must never take the app down: hand the pane to the web player and say what happened
                val at = e.stackTrace.take(3).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }
                park("drawing failed: " + e.javaClass.simpleName + ": " + (e.message ?: "") + " at " + at)
                return@post
            }
            view.visibility = View.VISIBLE
            // the pane's own brightness, as the web player sets it (player.js: /brightness/<pane.brightness> inside the kiosk app)
            (pane["brightness"] as? Double)?.let { b ->
                val pct = Math.round(b).toInt()
                if (pct in 0..100) {
                    Kiosk.brightnessPct = pct
                    Kiosk.prefs(Kiosk.activity ?: return@let).edit().putInt("brightness", pct).apply()
                    Kiosk.activity?.applyBrightness()
                }
            }
            Kiosk.shownPane = pane.str("id") ?: ""
            val now = Kiosk.mono()
            Kiosk.pageOk = true; Kiosk.lastLoadMs = now; Kiosk.lastFinishedMs = now; Kiosk.lastAliveMs = now
            if (Kiosk.boot.reach(BootTimeline.Step.PAGE)) Kiosk.log("page_loaded", "native, " + Kiosk.boot.secondsTo(BootTimeline.Step.PAGE) + " s after the app started")
            status = "showing " + Kiosk.shownPane + (if (boxes.isEmpty()) "" else " (in browser boxes: " + boxes.entries.joinToString("; ") { it.key + " - " + it.value } + ")")
            Kiosk.log("native", status)
            Kiosk.main.removeCallbacks(alive); Kiosk.main.post(alive)
            com.nimrod.mirrorkiosk.FrameWatch.watch("pane " + Kiosk.shownPane + (if (boxes.isEmpty()) "" else " (+" + boxes.size + " browser box)"))
            onShown()
        }
    }

    override fun onEntities(changed: List<String>) {
        val style = client.display["entities"].obj().str("update_style")
        Kiosk.main.post {
            if (!drawing) return@post
            if (style != null && style in changed) { still = client.state(style)?.get("state") == "still"; view.setStill(still) }
            view.entitiesChanged()
        }
    }

    override fun onProblem(why: String) {
        status = "reconnecting: $why"
        Kiosk.log("native", status)
    }

    /** A swipe on the mirror itself: show [id] at once (Gestures.switchPane reports it to Home Assistant). */
    fun showLocal(id: String) = client.showLocal(id)
    fun selectState(): Map<String, Any?>? = client.selectState()

    /** Ask again (the app's reload): the client is live, so only make sure the shown pane is drawn fresh. */
    fun reload() { Kiosk.main.post { view.entitiesChanged() } }

    /** Hand the current pane to the web player; the client keeps following the display, so the next pane it can draw comes back. */
    fun park(why: String) {
        if (!active) return
        status = "web player for this pane: $why"
        Kiosk.log("native", status)
        if (parked) return
        parked = true
        Kiosk.main.removeCallbacks(alive)
        kept.values.filter { it !== view }.forEach { dispose(it) }   // the browser needs the memory more than the cache does
        kept.clear()
        retire(view)
        toWeb(why)
    }

    companion object {
        /** Panes kept built: the one on screen plus two hidden (each pane is a few MB of views and pictures; the mirror has ~950 MB). */
        const val KEEP = 3
        private val COMMON_WEIGHTS = listOf(300, 400, 500, 600, 700)
        // video and camera hold a decoder or a stream; a dashboard keeps its own live HA connection while hidden (its zoom is remembered)
        private val UNKEPT = setOf("video", "camera", "ha_dashboard")

        fun displayOf(url: String): String? = try {
            URI(url).rawQuery?.split("&")?.map { it.split("=", limit = 2) }?.firstOrNull { it[0] == "display" }?.getOrNull(1)
                ?.let { java.net.URLDecoder.decode(it, "UTF-8") }?.takeIf { it.isNotBlank() }
        } catch (e: Exception) { null }

        fun originOf(url: String): String {
            val u = URI(url)
            return u.scheme + "://" + u.rawAuthority
        }
    }
}
