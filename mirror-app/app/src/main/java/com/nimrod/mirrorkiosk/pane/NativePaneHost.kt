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
    /** A pane has been drawn natively at least once since this renderer started. Until then the screen still shows the loading
     *  screen, even though [drawing] is already true (app 1.3.2: that hid every failed connect from Home Assistant's address fix). */
    @Volatile private var shownOnce = false
    @Volatile var status = "starting"; private set
    private val reads = PaneReads()                 // what the pane on screen looks at (onEntities)
    private val io = object : PaneView.Io {
        override fun mediaUrl(id: String) = client.mediaUrl(id)
        override fun absolute(path: String) = client.absolute(path)
        override val zone: String? get() = client.display.str("timezone")?.takeIf { it.isNotBlank() } ?: client.display.str("ha_timezone")
        override fun state(entityId: String): Map<String, Any?>? { reads.note(entityId); return client.state(entityId) }
        override fun hasState(entityId: String): Boolean { reads.note(entityId); return client.has(entityId) }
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
        override val cornerCamera: Boolean get() = corner != null
        override fun pictureRevision(entityId: String): Any? = client.selectState()?.get("attributes").obj()["picture_revisions"].obj()[entityId]
    }

    // ---- a camera in a corner over the pane (glass_panes.show_camera; CornerCamera). Main thread.
    private var corner: PaneView? = null
    private var cornerKey: Map<String, Any?>? = null

    /** Follow the select's camera_overlay. While the web player has the screen it draws the corner camera itself, so none here. */
    private fun updateCorner() {
        val want = if (drawing) client.selectState()?.get("attributes").obj().let { CornerCamera.from(it) } else null
        if (want == cornerKey) return
        corner?.let { try { it.clear() } catch (e: Exception) { }; root.removeView(it) }
        corner = null; cornerKey = want
        if (want == null) { Kiosk.log("native", "corner camera off"); view.look(); return }
        val v = PaneView(ctx, io)
        root.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))   // on top of the panes
        corner = v
        try { v.showCorner(want) } catch (e: Exception) { Kiosk.log("native", "corner camera failed: " + e.javaClass.simpleName); root.removeView(v); corner = null; return }
        Kiosk.log("native", "corner camera " + want.str("entity") + " " + (want.str("corner") ?: "") + " " + (want.str("size") ?: ""))
        view.look()                                  // the pane's own camera (if any) stops now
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

    /** The screen went dark or came back (MainActivity.applyBrightness): PaneView.setResting. Main thread. */
    fun setResting(on: Boolean) { view.setResting(on) }

    private fun makeView(): PaneView = PaneView(ctx, io).also { v ->
        // posted: it can come in the middle of drawing the pane, which park() takes apart
        v.onUnsupported = { why -> Kiosk.main.post { if (v === view) park("pane '" + Kiosk.shownPane + "' needs the web player: " + why) } }
        v.visibility = View.INVISIBLE
        root.addView(v, 1, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    // ---- the pane change (setting "pane_transition": none, fade or slide; Gestures.transition)
    private var leaving: PaneView? = null          // the pane going off the screen while the change is drawn
    private var viewLight = false                  // the pane on screen may be moved: no video, camera, dashboard or browser box

    private fun atRest(v: View) { v.animate().cancel(); v.alpha = 1f; v.translationX = 0f; v.translationY = 0f }

    /** End a pane change that is still being drawn: the new pane in place, the old one off the screen. Main thread. */
    private fun settle() {
        val old = leaving ?: return
        leaving = null
        atRest(old); atRest(view)
        retire(old)
    }

    /**
     * [old] gives way to [view]. "slide": after a swipe the new pane comes in from the side the hand came from and the old one
     * leaves the way the hand went (up and down too); any other change fades. "fade": always a cross-fade. "none", the Still
     * update style, or either pane holding a video, a camera, a dashboard or a browser box (one decoder, a live stream, a browser:
     * they must stop before the next starts): at once, as before.
     */
    private fun change(old: PaneView, light: Boolean) {
        val mode = if (!light || !viewLight || still || root.width == 0 || old.visibility != View.VISIBLE) "none" else com.nimrod.mirrorkiosk.Gestures.transition(ctx)
        if (mode == "none") { retire(old); return }
        val dir = if (mode == "slide") com.nimrod.mirrorkiosk.Gestures.recentDir() else null
        leaving = old
        val done = Runnable { if (leaving === old) settle() }
        val ease = android.view.animation.DecelerateInterpolator(1.6f)
        if (dir == null) {
            view.alpha = 0f
            old.animate().alpha(0f).setDuration(FADE_MS).withLayer().start()
            view.animate().alpha(1f).setDuration(FADE_MS).withLayer().withEndAction(done).start()
            return
        }
        val w = root.width.toFloat(); val h = root.height.toFloat()
        val dx = when (dir) { "left" -> -w; "right" -> w; else -> 0f }
        val dy = when (dir) { "up" -> -h; "down" -> h; else -> 0f }
        view.translationX = -dx; view.translationY = -dy
        old.animate().translationX(dx).translationY(dy).setDuration(SLIDE_MS).setInterpolator(ease).withLayer().start()
        view.animate().translationX(0f).translationY(0f).setDuration(SLIDE_MS).setInterpolator(ease).withLayer().withEndAction(done).start()
    }

    private fun dispose(v: PaneView) { try { v.clear() } catch (e: Exception) { }; root.removeView(v) }

    /** Off the screen: kept views pause (their views and pictures stay), any other is taken apart. */
    private fun retire(v: PaneView) {
        v.visibility = View.INVISIBLE
        if (kept.containsValue(v)) v.pause() else dispose(v)
    }

    /**
     * Memory recovered: if the pane on screen shows a widget paused to save memory, draw that pane again so the widget gets its
     * browser box (a pane with a box is never kept, so this builds it fresh). Main thread.
     */
    fun redrawIfPaused(why: String) {
        if (!active || parked || !PaneIsland.hasPaused(view)) return
        val p = lastPane ?: return
        if ((p.first.str("id") ?: "") != Kiosk.shownPane) return
        kept.entries.removeAll { it.value === view }            // so onPane builds it again instead of showing the same view
        Kiosk.log("native", "drawing " + Kiosk.shownPane + " again: " + why)
        kotlin.concurrent.thread(name = "pane-redraw", isDaemon = true) { onPane(p.first, p.second, p.third, again = true) }
    }

    /** Memory is low (or the browser needs it): take apart every hidden kept pane. Main thread. */
    fun trim(why: String) {
        settle()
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

    /** A pane handed to the web player for a reason that can pass (a font not fetched, a drawing failure): asked again a little later,
     *  so a pane saved at the wrong moment does not stay in the web player until something else is pushed. */
    @Volatile private var lastPane: Triple<Map<String, Any?>, Map<String, Any?>, Map<String, Any?>>? = null
    private var retries = 0
    private var shownKey = ""             // the pane on screen, as onPane drew it (its id, JSON and bindings)
    private var shownStatus = ""
    private val retry = Runnable {
        val p = lastPane ?: return@Runnable
        if (!active || !parked || (p.first.str("id") ?: "") != Kiosk.shownPane) return@Runnable
        Kiosk.log("native", "trying " + Kiosk.shownPane + " natively again")
        kotlin.concurrent.thread(name = "pane-retry", isDaemon = true) { onPane(p.first, p.second, p.third, again = true) }
    }
    private fun retryLater() {
        if (retries >= RETRIES) return
        retries++
        Kiosk.main.removeCallbacks(retry)
        Kiosk.main.postDelayed(retry, RETRY_MS * retries)
    }

    override fun onPane(pane: Map<String, Any?>, bindings: Map<String, Any?>, display: Map<String, Any?>) = onPane(pane, bindings, display, again = false)

    private fun onPane(pane: Map<String, Any?>, bindings: Map<String, Any?>, display: Map<String, Any?>, again: Boolean) {
        lastPane = Triple(pane, bindings, display)
        val fixed = NativeSupport.paneProblem(pane, client.fonts)          // the pane itself: the same answer every time
        val why = fixed ?: fetchFonts(pane)
        val boxes = if (why == null) NativeSupport.islands(pane, client.fonts) else emptyMap()
        Kiosk.main.post {
            if (!active) return@post
            if (!again) { retries = 0; Kiosk.main.removeCallbacks(retry) }   // a new pane or a new save: a fresh set of tries
            settle()
            if (why != null) {
                Kiosk.shownPane = pane.str("id") ?: ""; park("pane '" + Kiosk.shownPane + "' needs the web player: " + why)
                if (fixed == null) retryLater()
                return@post
            }
            val key = (pane.str("id") ?: "") + "|" + pane.hashCode() + "|" + bindings.hashCode()
            // Every reconnect to Home Assistant hands over the pane again, and Wi-Fi naps while the screen is off, so a pane with a
            // browser box got a new browser about every 15 minutes all night (#66). Nothing changed and nobody sees it: keep the one there is.
            if (!again && !parked && boxes.isNotEmpty() && key == shownKey && (!com.nimrod.mirrorkiosk.Screen.isOn(ctx) || Kiosk.shownBrightness(ctx) == 0) && !PaneIsland.hasPaused(view)) {
                status = shownStatus
                view.entitiesChanged(); updateCorner()
                return@post
            }
            if (parked) {                          // back from the web player: close its page first, so its memory is free before we draw
                parked = false
                Kiosk.log("native", "native again for " + (pane.str("id") ?: "?"))
                toNative()
            }
            val keep = boxes.isEmpty() && pane["widgets"].list().none { it.obj().str("type") in UNKEPT }
            reads.clear()
            var built: PaneView? = null
            var outgoing: PaneView? = null
            try {
                // an edited pane: its older builds go (the one on screen is retired below, as it is no longer kept)
                kept.keys.filter { it != key && it.startsWith((pane.str("id") ?: "") + "|") }.forEach { k -> kept.remove(k)?.let { if (it !== view) dispose(it) } }
                val hit = kept.remove(key)                       // taken out and put back last: the most recently shown
                val next = if (hit != null) hit.also { built = it; Kiosk.log("native", "showing kept " + (pane.str("id") ?: "?")); it.resume() }
                    else makeView().also { built = it; Kiosk.log("native", "drawing " + (pane.str("id") ?: "?")); it.show(pane, bindings) }
                if (keep) kept[key] = next
                if (next !== view) outgoing = view          // it leaves once the new pane is up (change, below)
                view = next
                view.setStill(still)
                view.setResting(Kiosk.shownBrightness(ctx) == 0)
                while (kept.count { it.value !== view } > KEEP - 1) kept.entries.first { it.value !== view }.let { kept.remove(it.key); dispose(it.value) }
                // pictures live in the app's own heap on Android 6: a hidden radar or photo pane can hold tens of MB whatever the count says
                Runtime.getRuntime().let { if (it.totalMemory() - it.freeMemory() > it.maxMemory() / 2) trim("the app's heap is over half full") }
            } catch (e: Throwable) {
                built?.let { if (it !== view) dispose(it) }
                outgoing?.let { if (it !== view) retire(it) }
                if (e is OutOfMemoryError) { trim("out of memory while drawing"); throw e }
                // a native drawing bug (or a call this Android version lacks) must never take the app down: hand the pane to the web player and say what happened
                val at = e.stackTrace.take(3).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }
                park("drawing failed: " + e.javaClass.simpleName + ": " + (e.message ?: "") + " at " + at)
                retryLater()                                        // the data that tripped it may have changed by then
                return@post
            }
            view.visibility = View.VISIBLE
            outgoing?.let { change(it, keep) }
            viewLight = keep
            // the pane's own brightness, as the web player sets it (player.js): only when a different pane or a new brightness comes
            // up, so a redraw, a restart or a re-save of the same pane never undoes the Brightness slider (Discord, Dec 14)
            Kiosk.activity?.let { act ->
                val b = pane["brightness"] as? Double
                val lit = (pane.str("id") ?: "") + ":" + (b?.let { Math.round(it).toString() } ?: "")
                val prefs = Kiosk.prefs(act)
                if (prefs.getString("lit_pane", null) != lit) {
                    val pct = b?.let { Math.round(it).toInt() }?.takeIf { it in 0..100 }
                    val edit = prefs.edit().putString("lit_pane", lit)
                    if (pct != null) edit.putInt("brightness", pct)
                    edit.apply()
                    if (pct != null) { Kiosk.brightnessPct = pct; act.applyBrightness() }
                }
            }
            Kiosk.shownPane = pane.str("id") ?: ""
            val paused = if (Kiosk.skipBoxes) boxes.size else 0       // PaneIsland.Island: no browser while memory stays critical
            Kiosk.browserBoxes = boxes.size - paused; Kiosk.boxesPaused = paused
            val now = Kiosk.mono()
            Kiosk.pageOk = true; Kiosk.lastLoadMs = now; Kiosk.lastFinishedMs = now; Kiosk.lastAliveMs = now
            shownOnce = true
            if (Kiosk.boot.reach(BootTimeline.Step.PAGE)) Kiosk.log("page_loaded", "native, " + Kiosk.boot.secondsTo(BootTimeline.Step.PAGE) + " s after the app started")
            status = "showing " + Kiosk.shownPane + (if (boxes.isEmpty()) "" else if (paused > 0) " (paused to save memory: " else " (in browser boxes: " + boxes.entries.joinToString("; ") { it.key + " - " + it.value } + ")")
            shownKey = key; shownStatus = status
            Kiosk.log("native", status)
            Kiosk.main.removeCallbacks(alive); Kiosk.main.post(alive)
            updateCorner()
            corner?.bringToFront()                         // a new pane view goes under the corner camera
            com.nimrod.mirrorkiosk.FrameWatch.watch("pane " + Kiosk.shownPane + (if (boxes.isEmpty()) "" else " (+" + boxes.size + " browser box)"))
            onShown()
        }
    }

    // Entity changes come in bursts (a light group, a media player's attributes, Home Assistant starting). Each one used to redraw
    // and lay out the whole pane; now the changes of REDRAW_WAIT_MS share one redraw. Only touched on the main thread.
    private var redrawWaiting = false
    private val redraw = Runnable {
        redrawWaiting = false
        if (drawing) {
            view.entitiesChanged()
            updateCorner()
            corner?.entitiesChanged()
        }
    }

    override fun onEntities(changed: List<String>) {
        val style = client.display["entities"].obj().str("update_style")
        Kiosk.main.post {
            if (!drawing) return@post
            if (style != null && style in changed) { still = client.state(style)?.get("state") == "still"; view.setStill(still) }
            if (!reads.touches(changed, client.display.str("entity_id"), style)) return@post
            if (!redrawWaiting) { redrawWaiting = true; Kiosk.main.postDelayed(redraw, REDRAW_WAIT_MS) }
        }
    }

    override fun onProblem(why: String) {
        status = "reconnecting: $why"
        Kiosk.log("native", status)
        // nothing of ours on screen yet (or the web player has it): count it as "can't reach Home Assistant", so the loading screen
        // names the address and Home Assistant can send its new one (cant_reach_s in /status)
        if (cantReach(drawing, shownOnce)) Kiosk.noteCantReach()
    }

    /** A swipe on the mirror itself: show [id] at once (Gestures.switchPane reports it to Home Assistant). */
    fun showLocal(id: String) = client.showLocal(id)
    /** The network came up (first time after boot, or back after a drop): reconnect now. */
    fun networkUp() = client.networkUp()
    fun selectState(): Map<String, Any?>? = client.selectState()

    /** Ask again (the app's reload): the client is live, so only make sure the shown pane is drawn fresh. A browser box is a page of its
     *  own, so that one is loaded again (#66: Reload page did nothing for a box that stayed black). */
    fun reload() { Kiosk.main.post { view.entitiesChanged(); PaneIsland.boxesIn(view).forEach { (it as? PaneIsland.Box)?.restart() } } }

    /** Hand the current pane to the web player; the client keeps following the display, so the next pane it can draw comes back. */
    fun park(why: String) {
        Kiosk.browserBoxes = 0; Kiosk.boxesPaused = 0   // the web player takes over: no browser boxes of ours on screen
        if (!active) return
        status = "web player for this pane: $why"
        Kiosk.log("native", status)
        if (parked) return
        settle()
        parked = true
        Kiosk.main.removeCallbacks(alive)
        kept.values.filter { it !== view }.forEach { dispose(it) }   // the browser needs the memory more than the cache does
        kept.clear()
        retire(view)
        updateCorner()                     // parked: the web player draws the corner camera itself
        toWeb(why)
    }

    companion object {
        /** Panes kept built: the one on screen plus two hidden (each pane is a few MB of views and pictures; the mirror has ~950 MB). */
        const val KEEP = 3
        const val RETRIES = 3            // a pane parked for a reason that can pass is tried again after 30, 60 and 90 s
        const val RETRY_MS = 30_000L
        const val FADE_MS = 320L
        const val SLIDE_MS = 360L
        const val REDRAW_WAIT_MS = 250L  // entity changes this close together share one redraw
        // every weight: a widget can draw a line in any of them (a pane on the tested mirror drew one at 200, the file was not here, and
        // the whole pane went to the web player, whose engine then stays in memory); the files are small and fetched once
        private val COMMON_WEIGHTS = listOf(100, 200, 300, 400, 500, 600, 700, 800, 900)
        // video and camera hold a decoder or a stream; a dashboard keeps its own live HA connection while hidden (its zoom is remembered)
        private val UNKEPT = setOf("video", "camera", "ha_dashboard")

        /** Does a lost connection count as "can't reach Home Assistant"? Yes unless a pane we drew is on screen. */
        fun cantReach(drawing: Boolean, shownOnce: Boolean): Boolean = !drawing || !shownOnce

        fun displayOf(url: String): String? = try {
            URI(url).rawQuery?.split("&")?.map { it.split("=", limit = 2) }?.firstOrNull { it[0] == "display" }?.getOrNull(1)
                ?.let { java.net.URLDecoder.decode(it, "UTF-8") }?.takeIf { it.isNotBlank() }
        } catch (e: Exception) { null }

        fun originOf(url: String): String {
            val u = URI(com.nimrod.mirrorkiosk.Origins.withoutHostDot(url))
            return u.scheme + "://" + u.rawAuthority
        }
    }
}
